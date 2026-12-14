/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.nio

import java.nio.file.Files
import java.nio.file.Path

import nextflow.cloud.oracle.storage.OciListResult
import nextflow.cloud.oracle.storage.OciObjectMetadata
import nextflow.cloud.oracle.storage.OciObjectStorageClient

class FakeOciObjectStorageClient implements OciObjectStorageClient {
    final Map<String,byte[]> objects = new TreeMap<>()
    int putFileCalls
    boolean closed

    String namespace() { 'test-namespace' }

    OciObjectMetadata headObject(String bucket, String key) {
        def value = objects[key]
        value != null ? metadata(key, value) : null
    }

    InputStream getObject(String bucket, String key) {
        def value = objects[key]
        if( value == null ) throw new FileNotFoundException(key)
        new ByteArrayInputStream(value)
    }

    void putObject(String bucket, String key, InputStream source, long size, String contentType) {
        def value = source.bytes
        assert value.length == size
        objects[key] = value
    }

    void putFile(String bucket, String key, Path source, String contentType) {
        putFileCalls++
        objects[key] = Files.readAllBytes(source)
    }

    void deleteObject(String bucket, String key) { objects.remove(key) }

    void copyObject(String sourceBucket, String sourceKey, String targetBucket, String targetKey) {
        def value = objects[sourceKey]
        if( value == null ) throw new FileNotFoundException(sourceKey)
        objects[targetKey] = value.clone()
    }

    OciListResult listObjects(String bucket, String prefix, String delimiter, String start, int limit) {
        def found = []
        def prefixes = new LinkedHashSet<String>()
        objects.each { String key, byte[] value ->
            if( !key.startsWith(prefix ?: '') || (start && key < start) ) return
            def suffix = key.substring((prefix ?: '').length())
            def slash = delimiter ? suffix.indexOf(delimiter) : -1
            if( slash >= 0 )
                prefixes.add((prefix ?: '') + suffix.substring(0, slash+1))
            else if( found.size() < limit )
                found.add(metadata(key, value))
        }
        new OciListResult(found, prefixes as List<String>, null)
    }

    void close() { closed = true }

    private static OciObjectMetadata metadata(String key, byte[] value) {
        new OciObjectMetadata(key, value.length, null, 'etag', 1234L, key.endsWith('/'))
    }
}
