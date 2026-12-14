/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import nextflow.cloud.oracle.config.OciBatchConfig
import nextflow.processor.TaskRun

@Slf4j
@CompileStatic
class OciTaskProfileResolver {
    private final OciBatchConfig config

    OciTaskProfileResolver(OciBatchConfig config) {
        this.config = config
    }

    String resolve(TaskRun task) {
        final requirements = OciResourceRequirements.from(task.config)
        final key = requirements.cacheKey()
        final mapped = config.taskProfiles.get(key)
        if( mapped )
            return mapped
        if( config.taskProfileId && !requirements.gpuCount ) {
            if( config.taskProfiles )
                log.warn1 "No OCI Task Profile mapping for process `${task.lazyName()}` resource key '$key'; using fallback taskProfileId. Verify that the pre-created profile satisfies cpus, memory, disk, and architecture."
            return config.taskProfileId
        }
        throw new IllegalArgumentException("No OCI Batch Task Profile configured for process `${task.lazyName()}` resource key '$key' -- add oci.batch.taskProfiles['$key'] or oci.batch.taskProfileId")
    }
}
