/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.config

import groovy.transform.CompileStatic
import nextflow.config.spec.ConfigOption
import nextflow.config.spec.ConfigScope
import nextflow.script.dsl.Description
import nextflow.util.Duration
import nextflow.util.MemoryUnit

@CompileStatic
class OciObjectStorageConfig implements ConfigScope {

    @ConfigOption
    @Description('Object Storage namespace. When omitted, it is discovered with GetNamespace.')
    final String namespace

    @ConfigOption
    @Description('Maximum number of concurrent Object Storage transfers (default: `16`).')
    final int maxConnections

    @ConfigOption
    @Description('Maximum attempts for retryable Object Storage operations (default: `5`).')
    final int maxTransferAttempts

    @ConfigOption
    @Description('Maximum duration of each agent Object Storage HTTP request, including transfer of the response body (default: `30 min`).')
    final Duration transferTimeout

    @ConfigOption
    @Description('Size at which multipart upload is used (default: `128 MB`).')
    final MemoryUnit multipartThreshold

    @ConfigOption
    @Description('Multipart upload part size (default: `64 MB`).')
    final MemoryUnit multipartPartSize

    OciObjectStorageConfig() {}

    OciObjectStorageConfig(Map opts) {
        namespace = opts.namespace?.toString()
        maxConnections = positive(opts.maxConnections, 16, 'oci.objectStorage.maxConnections')
        maxTransferAttempts = positive(opts.maxTransferAttempts, 5, 'oci.objectStorage.maxTransferAttempts')
        transferTimeout = opts.transferTimeout ? opts.transferTimeout as Duration : Duration.of('30 min')
        multipartThreshold = opts.multipartThreshold ? opts.multipartThreshold as MemoryUnit : MemoryUnit.of('128 MB')
        multipartPartSize = opts.multipartPartSize ? opts.multipartPartSize as MemoryUnit : MemoryUnit.of('64 MB')
        if( transferTimeout.toMillis() < 1_000 )
            throw new IllegalArgumentException("Config option 'oci.objectStorage.transferTimeout' must be at least 1 second")
        if( multipartPartSize.toMega() < 10 )
            throw new IllegalArgumentException("Config option 'oci.objectStorage.multipartPartSize' must be at least 10 MB")
    }

    private static int positive(Object value, int fallback, String name) {
        final result = value != null ? value as int : fallback
        if( result < 1 )
            throw new IllegalArgumentException("Config option '$name' must be greater than zero")
        return result
    }
}
