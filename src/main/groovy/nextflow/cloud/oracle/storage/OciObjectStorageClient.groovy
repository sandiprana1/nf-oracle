/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.storage

import java.nio.file.Path

interface OciObjectStorageClient extends AutoCloseable {
    String namespace()
    OciObjectMetadata headObject(String bucket, String key)
    InputStream getObject(String bucket, String key)
    void putObject(String bucket, String key, InputStream source, long size, String contentType)
    void putFile(String bucket, String key, Path source, String contentType)
    void deleteObject(String bucket, String key)
    void copyObject(String sourceBucket, String sourceKey, String targetBucket, String targetKey)
    OciListResult listObjects(String bucket, String prefix, String delimiter, String start, int limit)
    void close()
}
