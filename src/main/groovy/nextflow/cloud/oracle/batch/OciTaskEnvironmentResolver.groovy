/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic
import nextflow.cloud.oracle.config.OciBatchConfig
import nextflow.processor.TaskRun

@CompileStatic
class OciTaskEnvironmentResolver {
    private final OciBatchConfig config

    OciTaskEnvironmentResolver(OciBatchConfig config) {
        this.config = config
    }

    String resolve(TaskRun task) {
        final image = task.getContainer()
        final mapped = image ? config.taskEnvironments.get(image) : null
        if( mapped )
            return mapped
        if( config.taskEnvironmentId )
            return config.taskEnvironmentId
        throw new IllegalArgumentException("No OCI Batch Task Environment configured for container '$image' -- add oci.batch.taskEnvironments['$image'] or oci.batch.taskEnvironmentId")
    }
}
