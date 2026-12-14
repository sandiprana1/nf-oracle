/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.staging

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

import nextflow.cloud.oracle.nio.FakeOciObjectStorageClient
import nextflow.cloud.oracle.nio.OciFileSystemProvider
import nextflow.cloud.oracle.nio.OciPath
import nextflow.processor.TaskRun
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import spock.lang.Specification

class OciTaskManifestBuilderTest extends Specification {

    def storage = new FakeOciObjectStorageClient()
    def provider = new OciFileSystemProvider()
    def fs
    OciPath workDir

    def setup() {
        OciFileSystemProvider.setClientFactoryForTests { uri, env -> storage }
        fs = provider.newFileSystem(URI.create('oci://bucket/'), [:])
        workDir = (OciPath)provider.getPath(URI.create('oci://bucket/work/ab/cd'))
    }

    def cleanup() {
        fs?.close()
        OciFileSystemProvider.resetClientFactoryForTests()
    }

    def 'should create bootstrap and upload local inputs into attempt scope'() {
        given:
        Files.writeString(workDir.resolve(TaskRun.CMD_RUN), '#!/bin/bash\nbash .command.sh\n')
        Files.writeString(workDir.resolve(TaskRun.CMD_SCRIPT), '#!/bin/bash\necho hello\n')
        def local = Files.createTempDirectory('oci-manifest-inputs-')
        Files.writeString(local.resolve('one.txt'), 'one')
        Files.createDirectories(local.resolve('nested'))
        Files.writeString(local.resolve('nested/two.txt'), 'two')

        when:
        def manifest = new OciTaskManifestBuilder().build(
            'run-1', 'ab/cd', 'attempt-1', workDir,
            ['data':local], ['*.txt'])

        then:
        manifest.schemaVersion == 1
        manifest.bootstrap.uri == 'oci://bucket/work/ab/cd/attempts/attempt-1/bootstrap.tar.gz'
        manifest.bootstrap.checksum ==~ /sha256:[a-f0-9]{64}/
        manifest.inputs*.path.sort() == ['data/nested/two.txt', 'data/one.txt']
        manifest.inputs.every { it.uri.startsWith('oci://bucket/work/ab/cd/attempts/attempt-1/inputs/data/') }
        Files.exists(workDir.resolve('attempts/attempt-1/task.json'))
        Files.exists(workDir.resolve('attempts/attempt-1/bootstrap.tar.gz'))
        OciTaskManifest.fromJson(Files.readString(workDir.resolve('attempts/attempt-1/task.json'))) == manifest

        when:
        def names = bootstrapNames(workDir.resolve('attempts/attempt-1/bootstrap.tar.gz'))
        then:
        names == [TaskRun.CMD_RUN, TaskRun.CMD_SCRIPT]

        cleanup:
        local?.toFile()?.deleteDir()
    }

    def 'should publish directory output patterns in the agent walk format'() {
        given:
        Files.writeString(workDir.resolve(TaskRun.CMD_RUN), '#!/bin/bash\nexit 0\n')
        def patterns = ['G1000_alleles_hg38/', 'indexes/*/', '*.vcf.gz', 'nested/**/data.txt']

        when:
        new OciTaskManifestBuilder().build('run-1', 'ab/cd', 'attempt-1', workDir, [:], patterns)
        def wire = OciTaskManifest.fromJson(Files.readString(workDir.resolve('attempts/attempt-1/task.json')))

        then:
        wire.outputIncludes == ['G1000_alleles_hg38', 'indexes/*', '*.vcf.gz', 'nested/**/data.txt']
        patterns == ['G1000_alleles_hg38/', 'indexes/*/', '*.vcf.gz', 'nested/**/data.txt']
    }

    def 'bootstrap restores source mtime ordering after reversed download completion'() {
        given:
        def local = Files.createTempDirectory('oci-manifest-times-')
        def scratch = Files.createTempDirectory('oci-manifest-scratch-')
        def dataName = "variant'\$(touch injected).vcf.gz"
        def indexName = dataName + '.tbi'
        def data = local.resolve(dataName)
        def index = local.resolve(indexName)
        Files.writeString(data, 'vcf')
        Files.writeString(index, 'index')
        def dataTime = 1700000000000L
        def indexTime = dataTime + indexOffset
        Files.setLastModifiedTime(data, FileTime.fromMillis(dataTime))
        Files.setLastModifiedTime(index, FileTime.fromMillis(indexTime))
        Files.writeString(workDir.resolve(TaskRun.CMD_RUN), '#!/bin/bash\nexit 0\n')

        when:
        new OciTaskManifestBuilder().build('run-1', 'ab/cd', 'attempt-1', workDir,
            [(dataName):data, (indexName):index], [])
        def archive = new TarArchiveInputStream(new GzipCompressorInputStream(
            Files.newInputStream(workDir.resolve('attempts/attempt-1/bootstrap.tar.gz'))))
        assert archive.nextEntry.name == TaskRun.CMD_RUN
        def wrapper = archive.readAllBytes()
        archive.close()
        Files.write(scratch.resolve(TaskRun.CMD_RUN), wrapper)
        // Download order gives the small index an earlier local mtime.
        Files.writeString(scratch.resolve(indexName), 'index')
        Files.setLastModifiedTime(scratch.resolve(indexName), FileTime.fromMillis(1800000000000L))
        Files.writeString(scratch.resolve(dataName), 'vcf')
        Files.setLastModifiedTime(scratch.resolve(dataName), FileTime.fromMillis(1800000005000L))
        def process = new ProcessBuilder('bash', TaskRun.CMD_RUN).directory(scratch.toFile()).start()

        then:
        process.waitFor() == 0
        Files.getLastModifiedTime(scratch.resolve(dataName)).toMillis() == dataTime
        Files.getLastModifiedTime(scratch.resolve(indexName)).toMillis() == indexTime
        !Files.exists(scratch.resolve('injected'))

        cleanup:
        local?.toFile()?.deleteDir()
        scratch?.toFile()?.deleteDir()

        where:
        // A genuinely stale index must remain stale, rather than becoming 'now'.
        indexOffset << [1000L, 0L, -1000L]
    }

    def 'unknown mtimes are left unchanged and large input sets use bounded touch batches'() {
        expect:
        OciTaskManifestBuilder.timestampedWrapper('#!/bin/bash\nexit 0\n', ['unknown':0L]) == '#!/bin/bash\nexit 0\n'

        when:
        def times = (1..300).collectEntries { [("input/$it".toString()):1700000000000L] }
        def wrapper = OciTaskManifestBuilder.timestampedWrapper('#!/bin/bash\nexit 0\n', times)

        then:
        wrapper.startsWith('#!/bin/bash\n# Restore source')
        wrapper.count('TZ=UTC touch') == 3
    }

    private static List<String> bootstrapNames(Path path) {
        def result = []
        path.withInputStream { input ->
            def tar = new TarArchiveInputStream(new GzipCompressorInputStream(input))
            while( true ) {
                def entry = tar.nextEntry
                if( entry == null ) break
                result << entry.name
            }
            tar.close()
        }
        result
    }
}
