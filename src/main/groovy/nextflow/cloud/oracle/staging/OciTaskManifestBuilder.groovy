/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.staging

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

import groovy.transform.CompileStatic
import nextflow.cloud.oracle.nio.OciPath
import nextflow.processor.TaskRun
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream

/** Creates an immutable, attempt-specific contract consumed by nxf-oci-agent. */
@CompileStatic
class OciTaskManifestBuilder {

    static final List<String> BOOTSTRAP_FILES = Collections.unmodifiableList([
        TaskRun.CMD_RUN,
        TaskRun.CMD_SCRIPT,
        TaskRun.CMD_INFILE,
        TaskRun.CMD_STAGE,
    ] as List<String>)

    static final String CHECKSUM_PREFIX = 'sha256:'

    OciTaskManifest build(
        String runId,
        String taskHash,
        String attemptId,
        OciPath workDir,
        Map<String,Path> inputs,
        List<String> outputIncludes,
        Path remoteBinDir = null
    ) {
        requireIdentifier(runId, 'runId')
        requireIdentifier(taskHash, 'taskHash')
        requireIdentifier(attemptId, 'attemptId')

        final attemptDir = (OciPath)workDir.resolve("attempts/$attemptId")
        final bootstrapPath = (OciPath)attemptDir.resolve('bootstrap.tar.gz')
        final manifestPath = (OciPath)attemptDir.resolve('task.json')
        final completionPath = (OciPath)attemptDir.resolve('complete.json')

        final temp = Files.createTempFile('nxf-oci-bootstrap-', '.tar.gz')
        try {
            final staged = new ArrayList<OciTaskInput>()
            final inputTimes = new LinkedHashMap<String,Long>()
            for( Map.Entry<String,Path> entry : (inputs ?: Collections.<String,Path>emptyMap()).entrySet() )
                addInput(staged, inputTimes, attemptDir, entry.key, entry.value)
            if( remoteBinDir != null ) {
                final uploadRoot = remoteBinDir instanceof OciPath
                    ? null
                    : (OciPath)attemptDir.resolve('inputs/nextflow-bin')
                addDirectory(staged, inputTimes, 'nextflow-bin', remoteBinDir, uploadRoot)
            }
            writeBootstrap(temp, workDir, inputTimes)
            final bootstrap = new OciBootstrap(
                bootstrapPath.toUri().toString(),
                Files.size(temp),
                CHECKSUM_PREFIX + sha256(temp))
            Files.copy(temp, bootstrapPath, REPLACE_EXISTING)

            // Nextflow permits directory outputs such as `index/`. The agent
            // walks relative paths without a trailing slash, so send `index`
            // to match both its directory marker and descendants. Nextflow
            // still validates the original directory output after publication.
            final includes = new ArrayList<String>()
            for( String pattern : (outputIncludes ?: Collections.<String>emptyList()) ) {
                final normalized = pattern?.replaceFirst('/+$', '')
                includes.add(normalized ?: pattern)
            }

            final manifest = new OciTaskManifest(
                OciTaskManifest.SCHEMA_VERSION,
                runId,
                taskHash,
                attemptId,
                workDir.toUri().toString(),
                completionPath.toUri().toString(),
                bootstrap,
                Collections.unmodifiableList(staged),
                Collections.unmodifiableList(includes))
            manifest.validate()
            Files.writeString(manifestPath, manifest.toJson(), StandardCharsets.UTF_8)
            return manifest
        }
        finally {
            Files.deleteIfExists(temp)
        }
    }

    static OciPath manifestPath(OciPath workDir, String attemptId) {
        (OciPath)workDir.resolve("attempts/$attemptId/task.json")
    }

    private static void writeBootstrap(Path target, OciPath workDir, Map<String,Long> inputTimes) {
        try (final output = Files.newOutputStream(target);
             final gzip = new GzipCompressorOutputStream(output);
             final tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            boolean wrapperFound = false
            for( String name : BOOTSTRAP_FILES ) {
                final source = workDir.resolve(name)
                if( !Files.exists(source) )
                    continue
                if( name == TaskRun.CMD_RUN ) wrapperFound = true
                final byte[] wrapper = name == TaskRun.CMD_RUN
                    ? timestampedWrapper(Files.readString(source), inputTimes).getBytes(StandardCharsets.UTF_8)
                    : null
                final entry = new TarArchiveEntry(name)
                entry.setSize(wrapper != null ? wrapper.length : Files.size(source))
                entry.setMode(0700)
                tar.putArchiveEntry(entry)
                if( wrapper != null ) tar.write(wrapper)
                else Files.copy(source, tar)
                tar.closeArchiveEntry()
            }
            if( !wrapperFound )
                throw new IllegalStateException("Missing ${TaskRun.CMD_RUN} in OCI task work directory ${workDir.toUri()}")
            tar.finish()
        }
    }

    /** Restore observed source mtimes after parallel agent downloads, before user code.
     * Keep genuine stale-index ordering; never simply touch indexes to 'now'.
     * UTC/whole seconds match Object Storage's Last-Modified precision.
     */
    static String timestampedWrapper(String wrapper, Map<String,Long> inputTimes) {
        final groups = new LinkedHashMap<Long,List<String>>()
        for( Map.Entry<String,Long> item : inputTimes.entrySet() ) {
            validateRelative(item.key)
            if( item.value == null || item.value <= 0L ) continue
            final long second = item.value.longValue().intdiv(1000L)
            if( !groups.containsKey(second) ) groups.put(second, new ArrayList<String>())
            groups.get(second).add(item.key)
        }
        if( groups.isEmpty() ) return wrapper
        final format = DateTimeFormatter.ofPattern('yyyyMMddHHmm.ss').withZone(ZoneOffset.UTC)
        final commands = new StringBuilder('# Restore source input modification times after agent stage-in.\n')
        for( Map.Entry<Long,List<String>> group : groups.entrySet() ) {
            final files = group.value
            for( int offset = 0; offset < files.size(); offset += 128 ) {
                commands.append('TZ=UTC touch -m -t ').append(format.format(Instant.ofEpochSecond(group.key)))
                    .append(' --')
                for( int index = offset; index < Math.min(offset + 128, files.size()); index++ )
                    commands.append(" './").append(files.get(index).replace("'", "'\"'\"'")).append("'")
                commands.append(' || exit 1\n')
            }
        }
        final int split = wrapper.startsWith('#!') ? wrapper.indexOf('\n') + 1 : 0
        return wrapper.substring(0, split) + commands.toString() + wrapper.substring(split)
    }

    private static void addInput(List<OciTaskInput> result, Map<String,Long> times, OciPath attemptDir, String targetName, Path source) {
        validateRelative(targetName)
        if( Files.isDirectory(source) ) {
            final uploadRoot = source instanceof OciPath
                ? null
                : (OciPath)attemptDir.resolve('inputs').resolve(targetName)
            addDirectory(result, times, targetName, source, uploadRoot)
            return
        }
        Path remote = source
        if( !(source instanceof OciPath) ) {
            remote = attemptDir.resolve('inputs').resolve(targetName)
            Files.copy(source, remote, REPLACE_EXISTING)
        }
        final attrs = Files.readAttributes(source, BasicFileAttributes)
        times.put(targetName, attrs.lastModifiedTime().toMillis())
        result.add(new OciTaskInput(remote.toUri().toString(), targetName, attrs.size(), null))
    }

    private static void addDirectory(List<OciTaskInput> result, Map<String,Long> times, String targetRoot, Path sourceRoot, OciPath uploadRoot) {
        validateRelative(targetRoot)
        try (final stream = Files.walk(sourceRoot)) {
            final iterator = stream.iterator()
            while( iterator.hasNext() ) {
                final source = iterator.next()
                if( Files.isDirectory(source) ) continue
                final relative = sourceRoot.relativize(source).toString().replace('\\','/')
                final String target = relative ? "$targetRoot/$relative".toString() : targetRoot
                validateRelative(target)
                Path remote = source
                if( uploadRoot != null ) {
                    remote = uploadRoot.resolve(relative)
                    Files.copy(source, remote, REPLACE_EXISTING)
                }
                final attrs = Files.readAttributes(source, BasicFileAttributes)
                times.put(target, attrs.lastModifiedTime().toMillis())
                result.add(new OciTaskInput(remote.toUri().toString(), target, attrs.size(), null))
            }
        }
    }

    private static String sha256(Path path) {
        final digest = MessageDigest.getInstance('SHA-256')
        try (final input = new DigestInputStream(Files.newInputStream(path), digest)) {
            final buffer = new byte[64 * 1024]
            while( input.read(buffer) != -1 ) { /* digest */ }
        }
        final result = new StringBuilder(64)
        for( byte value : digest.digest() ) result.append(String.format('%02x', value & 0xff))
        return result.toString()
    }

    private static void validateRelative(String value) {
        if( !value || value.startsWith('/') || value.tokenize('/').contains('..') )
            throw new IllegalArgumentException("OCI task path must be safe and relative: $value")
    }

    private static void requireIdentifier(String value, String name) {
        if( !value ) throw new IllegalArgumentException("OCI task manifest requires $name")
    }
}
