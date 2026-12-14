/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.nio

import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

import spock.lang.Specification

class OciFileSystemProviderTest extends Specification {

    def client = new FakeOciObjectStorageClient()
    def provider = new OciFileSystemProvider()
    def fs

    def setup() {
        OciFileSystemProvider.setClientFactoryForTests { uri, env -> client }
        fs = provider.newFileSystem(URI.create('oci://bucket/'), [:])
    }

    def cleanup() {
        fs?.close()
        OciFileSystemProvider.resetClientFactoryForTests()
    }

    def 'should parse and normalize OCI paths'() {
        given:
        def path = provider.getPath(URI.create('oci://bucket/a/b/../file%20name.txt')).normalize()

        expect:
        path.bucket == 'bucket'
        path.key == 'a/file name.txt'
        path.toUri().toString() == 'oci://bucket/a/file%20name.txt'
        path.parent.key == 'a'
        path.fileName.toString() == 'file name.txt'
        path.root.toUri().toString() == 'oci://bucket/'
    }

    def 'should write read overwrite and append without buffering in memory provider'() {
        given:
        def path = provider.getPath(URI.create('oci://bucket/data/file.txt'))

        when:
        Files.writeString(path, 'one')
        then:
        Files.exists(path)
        Files.size(path) == 3
        Files.readString(path) == 'one'

        when:
        Files.writeString(path, 'two', StandardOpenOption.TRUNCATE_EXISTING)
        Files.writeString(path, '-three', StandardOpenOption.APPEND)
        then:
        Files.readString(path) == 'two-three'
        client.putFileCalls == 3
    }

    def 'should support byte channels copy move and delete'() {
        given:
        def source = provider.getPath(URI.create('oci://bucket/source.bin'))
        def copy = provider.getPath(URI.create('oci://bucket/copy.bin'))
        def moved = provider.getPath(URI.create('oci://bucket/moved.bin'))

        when:
        def channel = Files.newByteChannel(source, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        channel.write(ByteBuffer.wrap(new byte[1024 * 1024 + 3]))
        channel.close()
        Files.copy(source, copy)
        Files.move(copy, moved)

        then:
        Files.size(source) == 1024 * 1024 + 3
        Files.exists(moved)
        !Files.exists(copy)

        when:
        Files.delete(source)
        then:
        !Files.exists(source)
    }

    def 'should infer prefix directories and list direct children'() {
        given:
        client.objects['work/a.txt'] = 'a'.bytes
        client.objects['work/nested/b.txt'] = 'b'.bytes
        def work = provider.getPath(URI.create('oci://bucket/work'))

        when:
        def children = Files.list(work).toList()*.fileName*.toString().sort()

        then:
        Files.isDirectory(work)
        children == ['a.txt', 'nested']
        Files.isDirectory(work.resolve('nested'))
    }

    def 'should create explicit empty directory and enforce non-empty deletion'() {
        given:
        def empty = provider.getPath(URI.create('oci://bucket/empty'))
        def full = provider.getPath(URI.create('oci://bucket/full'))

        when:
        Files.createDirectory(empty)
        then:
        Files.isDirectory(empty)
        client.objects.containsKey('empty/')

        when:
        Files.delete(empty)
        then:
        !Files.exists(empty)

        when:
        client.objects['full/item'] = 'x'.bytes
        Files.delete(full)
        then:
        thrown(java.nio.file.DirectoryNotEmptyException)
    }

    def 'should fail missing object reads'() {
        when:
        Files.readString(provider.getPath(URI.create('oci://bucket/missing')))
        then:
        thrown(NoSuchFileException)
    }
}
