/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic
import groovy.transform.Immutable
import nextflow.cloud.oracle.config.OciFleetAssignmentPolicyMode

@Immutable(copyWith = true)
@CompileStatic
class OciBatchJobRequest {
    String compartmentId
    String jobPoolId
    String taskProfileId
    String taskEnvironmentId
    String displayName
    String description
    String taskName
    List<String> command
    List<String> arguments
    Map<String,String> environment
    Map<String,String> tags
    OciFleetAssignmentPolicyMode fleetAssignmentPolicy
    Float flexFitThreshold
    String retryToken
}
