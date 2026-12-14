/* Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0. */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic

/** Small bounded cache. API metadata cannot certify installed binaries or image architecture. */
@CompileStatic
class OciRuntimeValidator {
    private final OciRuntimeInspector inspector
    private final Map<String,Map> cache = new LinkedHashMap<>()
    OciRuntimeValidator(OciRuntimeInspector inspector) { this.inspector = inspector }
    void validatePool(String poolId) {
        final pool=read('pool',poolId)
        read('context',pool.get('contextId').toString())
    }


    private synchronized Map read(String kind, String id) {
        final key = "$kind:$id".toString()
        final old = cache.get(key)
        if( old && System.currentTimeMillis() - ((Number)old.get('at')).longValue() < 60000L )
            return (Map)old.get('value')
        final value = inspector.inspect(kind,id)
        if( !value || value.get('state')?.toString()?.toUpperCase() != 'ACTIVE' )
            throw new IllegalArgumentException("OCI $kind $id is missing or not ACTIVE; refresh the reviewed runtime mappings")
        if( cache.size() >= 1024 ) cache.clear()
        cache.put(key,[at:System.currentTimeMillis(),value:value])
        return value
    }

    void validate(String poolId, String profileId, String environmentId, String image,
                  OciResourceRequirements required, String scratchBackend) {
        validatePool(poolId)
        final profile = read('profile',profileId)
        for( Map.Entry<String,Number> demand : ([ocpus:required.ocpus,memory:required.memoryGiB,disk:required.diskGiB] as Map<String,Number>).entrySet() ) {
            final actual = profile.get(demand.key)
            if( !(actual instanceof Number) || ((Number)actual).doubleValue() < demand.value.doubleValue() )
                throw new IllegalArgumentException("OCI Task Profile $profileId does not satisfy requested ${demand.key}=${demand.value}; refresh profile mappings")
        }
        if( profile.get('architecture') != required.architecture || (profile.get('gpus') ?: 0) != required.gpuCount )
            throw new IllegalArgumentException("OCI Task Profile $profileId architecture/GPU contract does not match the task")
        final env = read('environment',environmentId)
        if( env.get('image') != image )
            throw new IllegalArgumentException("OCI Task Environment $environmentId image differs from the resolved container; requalify the image mapping")
        if( !(env.get('uid') instanceof Number) || ((Number)env.get('uid')).intValue() <= 0 )
            throw new IllegalArgumentException("OCI Task Environment $environmentId must explicitly run as a non-root user")
        final mounts = (List<String>)(env.get('mounts') ?: Collections.<String>emptyList())
        final tmpMounted = mounts.any { String p -> p == '/tmp' || p == '/' || '/tmp'.startsWith(p+'/') }
        if( (scratchBackend == 'local' && tmpMounted) || (scratchBackend == 'shared' && !tmpMounted) )
            throw new IllegalArgumentException("OCI Task Environment $environmentId /tmp mount conflicts with scratchBackend=$scratchBackend")
    }
}
