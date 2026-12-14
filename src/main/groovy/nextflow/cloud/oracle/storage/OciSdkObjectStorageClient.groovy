/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.storage

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import com.oracle.bmc.model.BmcException
import com.oracle.bmc.objectstorage.ObjectStorage
import com.oracle.bmc.objectstorage.model.ChecksumAlgorithm
import com.oracle.bmc.objectstorage.model.ObjectSummary
import com.oracle.bmc.objectstorage.requests.DeleteObjectRequest
import com.oracle.bmc.objectstorage.requests.GetNamespaceRequest
import com.oracle.bmc.objectstorage.requests.GetObjectRequest
import com.oracle.bmc.objectstorage.requests.HeadObjectRequest
import com.oracle.bmc.objectstorage.requests.ListObjectsRequest
import com.oracle.bmc.objectstorage.requests.PutObjectRequest
import com.oracle.bmc.objectstorage.responses.GetNamespaceResponse
import com.oracle.bmc.objectstorage.responses.GetObjectResponse
import com.oracle.bmc.objectstorage.responses.HeadObjectResponse
import com.oracle.bmc.objectstorage.responses.ListObjectsResponse
import com.oracle.bmc.objectstorage.transfer.UploadConfiguration
import com.oracle.bmc.objectstorage.transfer.UploadManager
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import nextflow.cloud.oracle.config.OciObjectStorageConfig
import nextflow.cloud.oracle.util.OciCallable
import nextflow.cloud.oracle.util.OciRetryPolicy

@Slf4j
@CompileStatic
class OciSdkObjectStorageClient implements OciObjectStorageClient {

    private final ObjectStorage client
    private final String region
    private final String configuredNamespace
    private final OciRetryPolicy retry
    private final ExecutorService transferExecutor
    private final UploadManager uploadManager
    private volatile String discoveredNamespace

    OciSdkObjectStorageClient(ObjectStorage client, String region, String configuredNamespace, OciObjectStorageConfig config, OciRetryPolicy retry) {
        this.client = Objects.requireNonNull(client, 'client')
        this.region = Objects.requireNonNull(region, 'region')
        this.configuredNamespace = configuredNamespace
        this.retry = Objects.requireNonNull(retry, 'retry')
        this.transferExecutor = Executors.newFixedThreadPool(config.maxConnections)
        final uploadConfig = UploadConfiguration.builder()
            .minimumLengthForMultipartUpload(toMiB(config.multipartThreshold.bytes))
            .lengthPerUploadPart(toMiB(config.multipartPartSize.bytes))
            .allowMultipartUploads(true)
            .allowParallelUploads(true)
            .disableAutoAbort(false)
            .additionalChecksumAlgorithm(ChecksumAlgorithm.Sha256)
            .build()
        this.uploadManager = new UploadManager(client, uploadConfig)
    }

    @Override
    String namespace() {
        if( configuredNamespace )
            return configuredNamespace
        if( discoveredNamespace )
            return discoveredNamespace
        synchronized( this ) {
            if( !discoveredNamespace ) {
                final GetNamespaceResponse response = retry.execute('GetNamespace', ({ client.getNamespace(GetNamespaceRequest.builder().build()) } as OciCallable<GetNamespaceResponse>))
                discoveredNamespace = response.value
                if( !discoveredNamespace )
                    throw new IllegalStateException('OCI Object Storage GetNamespace returned an empty namespace')
            }
        }
        return discoveredNamespace
    }

    @Override
    OciObjectMetadata headObject(String bucket, String key) {
        final request = HeadObjectRequest.builder()
            .namespaceName(namespace())
            .bucketName(bucket)
            .objectName(key)
            .build()
        try {
            final HeadObjectResponse response = retry.execute('HeadObject', ({ client.headObject(request) } as OciCallable<HeadObjectResponse>))
            return new OciObjectMetadata(key, response.getContentLength() ?: 0L, response.getContentMd5(), response.getETag(), response.getLastModified()?.time ?: 0L, key.endsWith('/'))
        }
        catch( BmcException e ) {
            if( e.statusCode == 404 )
                return null
            throw e
        }
    }

    @Override
    InputStream getObject(String bucket, String key) {
        final request = GetObjectRequest.builder()
            .namespaceName(namespace())
            .bucketName(bucket)
            .objectName(key)
            .build()
        try {
            final GetObjectResponse response = retry.execute('GetObject', ({ client.getObject(request) } as OciCallable<GetObjectResponse>))
            return response.inputStream
        }
        catch( BmcException e ) {
            if( e.statusCode == 404 )
                throw new FileNotFoundException("OCI object not found: oci://$bucket/$key")
            throw e
        }
    }

    @Override
    void putObject(String bucket, String key, InputStream source, long size, String contentType) {
        final request = basePutRequest(bucket, key, contentType)
        final upload = UploadManager.UploadRequest.builder(source, size)
            .parallelUploadExecutorService(transferExecutor)
            .allowOverwrite(true)
            .build(request)
        uploadManager.upload(upload)
    }

    @Override
    void putFile(String bucket, String key, Path source, String contentType) {
        final request = basePutRequest(bucket, key, contentType)
        final upload = UploadManager.UploadRequest.builder(source.toFile())
            .parallelUploadExecutorService(transferExecutor)
            .allowOverwrite(true)
            .build(request)
        uploadManager.upload(upload)
    }

    @Override
    void deleteObject(String bucket, String key) {
        final request = DeleteObjectRequest.builder()
            .namespaceName(namespace())
            .bucketName(bucket)
            .objectName(key)
            .build()
        try {
            retry.execute('DeleteObject', ({ client.deleteObject(request); return Boolean.TRUE } as OciCallable<Boolean>))
        }
        catch( BmcException e ) {
            if( e.statusCode != 404 )
                throw e
        }
    }

    @Override
    void copyObject(String sourceBucket, String sourceKey, String targetBucket, String targetKey) {
        final metadata = headObject(sourceBucket, sourceKey)
        if( !metadata )
            throw new FileNotFoundException("OCI object not found: oci://$sourceBucket/$sourceKey")
        try (final stream = getObject(sourceBucket, sourceKey)) {
            putObject(targetBucket, targetKey, stream, metadata.size, null)
        }
    }

    @Override
    OciListResult listObjects(String bucket, String prefix, String delimiter, String start, int limit) {
        final builder = ListObjectsRequest.builder()
            .namespaceName(namespace())
            .bucketName(bucket)
            .prefix(prefix ?: '')
            .limit(limit)
            .fields('name,size,md5,timeCreated,etag,timeModified')
        if( delimiter ) builder.delimiter(delimiter)
        if( start ) builder.start(start)
        final ListObjectsResponse response = retry.execute('ListObjects', ({ client.listObjects(builder.build()) } as OciCallable<ListObjectsResponse>))
        final objects = new ArrayList<OciObjectMetadata>()
        for( ObjectSummary item : response.listObjects?.objects ?: Collections.<ObjectSummary>emptyList() ) {
            objects.add(new OciObjectMetadata(item.name, item.size ?: 0L, item.md5, item.etag, (item.timeModified ?: item.timeCreated)?.time ?: 0L, item.name?.endsWith('/')))
        }
        final prefixes = response.listObjects?.prefixes ?: Collections.<String>emptyList()
        return new OciListResult(objects, new ArrayList<String>(prefixes), response.listObjects?.nextStartWith)
    }

    @Override
    void close() {
        transferExecutor.shutdown()
        try {
            if( !transferExecutor.awaitTermination(30, TimeUnit.SECONDS) )
                transferExecutor.shutdownNow()
        }
        catch( InterruptedException e ) {
            Thread.currentThread().interrupt()
            transferExecutor.shutdownNow()
        }
        client.close()
    }

    private PutObjectRequest basePutRequest(String bucket, String key, String contentType) {
        final builder = PutObjectRequest.builder()
            .namespaceName(namespace())
            .bucketName(bucket)
            .objectName(key)
        if( contentType )
            builder.contentType(contentType)
        return builder.build()
    }

    private static int toMiB(long bytes) {
        final value = (long)Math.ceil(bytes / (double)(1L << 20))
        return Math.max(1L, Math.min(Integer.MAX_VALUE as long, value)) as int
    }
}
