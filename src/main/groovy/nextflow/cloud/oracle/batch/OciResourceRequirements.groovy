/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic
import groovy.transform.Immutable
import nextflow.processor.TaskConfig
import nextflow.util.MemoryUnit

@Immutable
@CompileStatic
class OciResourceRequirements {
    int ocpus
    long memoryGiB
    long diskGiB
    String architecture
    int gpuCount = 0

    static OciResourceRequirements from(TaskConfig config) {
        final architecture = normalizeArchitecture(config.getArchitecture()?.dockerArch)
        final raw = config.get('accelerator')
        if( raw instanceof Map ) {
            for( final key : ['request', 'limit'] ) {
                final value = ((Map)raw).get(key)
                if( value != null && (!(value instanceof Number) || ((Number)value).doubleValue() != Math.rint(((Number)value).doubleValue())) )
                    throw new IllegalArgumentException('OCI Batch A10 GPU counts must be whole numbers')
            }
        }
        final accelerator = config.getAccelerator()
        int count = 0
        if( accelerator != null ) {
            count = accelerator.limit ?: accelerator.request ?: 0
            if( count < 1 || count > 2 || (accelerator.request != null && accelerator.request != count) )
                throw new IllegalArgumentException('OCI Batch A10 requires an integral, dedicated 1 or 2 GPU request; fractional sharing and unequal request/limit are unsupported')
            if( !accelerator.type || !(accelerator.type.toLowerCase() in ['a10','nvidia-a10','nvidia_a10']) )
                throw new IllegalArgumentException("OCI Batch GPU tasks must explicitly select accelerator type 'A10'")
            if( architecture != 'amd64' )
                throw new IllegalArgumentException('OCI Batch A10 requires an amd64 CUDA image; Ampere A4 ARM CPU fleets are not NVIDIA GPU fleets')
            if( accelerator.runtime && accelerator.runtime.toLowerCase() != 'nvidia' )
                throw new IllegalArgumentException('OCI Batch A10 supports the NVIDIA runtime only')
        }
        return new OciResourceRequirements(
            Math.max(1, config.getCpus()),
            ceilGiB(config.getMemory()),
            ceilGiB(config.getDisk()),
            architecture, count)
    }

    String cacheKey() {
        final cpu = "${architecture}-${ocpus}ocpu-${memoryGiB}gb-${diskGiB}gb"
        return gpuCount ? "${cpu}-${gpuCount}gpu-a10" : cpu
    }

    static long ceilGiB(MemoryUnit value) {
        if( value == null || value.bytes == 0L )
            return 0L
        final unit = 1L << 30
        return (value.bytes + unit - 1L).intdiv(unit)
    }

    static String normalizeArchitecture(Object value) {
        final arch = value?.toString()?.toLowerCase()
        if( !arch || arch in ['linux/amd64', 'amd64', 'x86_64', 'x86-64'] )
            return 'amd64'
        if( arch in ['linux/arm64', 'arm64', 'aarch64'] )
            return 'arm64'
        throw new IllegalArgumentException("Unsupported OCI Batch architecture '$value' -- expected amd64 or arm64")
    }
}
