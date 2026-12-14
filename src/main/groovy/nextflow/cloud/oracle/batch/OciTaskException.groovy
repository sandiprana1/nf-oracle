/* Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0. */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic
import nextflow.exception.ProcessException

/** Stable fields for errorStrategy/previousException; never fabricate a tool exit status. */
@CompileStatic
class OciTaskException extends ProcessException {
    final OciFailureType failureType
    final String reasonCode
    final boolean retryable
    final String jobId
    OciTaskException(OciFailureType type, String code, boolean retryable, String jobId, String message) {
        super("$message [reasonCode=$code; retryable=$retryable]".toString())
        this.failureType=type; this.reasonCode=code; this.retryable=retryable; this.jobId=jobId
    }

    static OciTaskException infrastructure(String jobId, String reason) {
        final text = reason.toLowerCase()
        final permanent = ['notauthorized','not authorized','invalidparameter','image pull','not found','permission denied'].any { text.contains(it) }
        final capacity = text.contains('failedscheduling') || text.contains('not enough fleet capacity')
        new OciTaskException(OciFailureType.INFRASTRUCTURE_FAILED,
            permanent ? 'CONFIGURATION_OR_ACCESS' : capacity ? 'CAPACITY_UNAVAILABLE' : 'INFRASTRUCTURE_UNKNOWN',
            !permanent && capacity,jobId,"OCI task $jobId failed [INFRASTRUCTURE_FAILED]: $reason")
    }
}
