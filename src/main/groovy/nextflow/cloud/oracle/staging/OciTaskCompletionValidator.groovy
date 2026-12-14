/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.staging

import groovy.transform.CompileStatic

@CompileStatic
class OciTaskCompletionValidator {

    static OciTaskCompletion validate(OciTaskManifest expected, String json) {
        final result = validateIdentity(expected, json)
        if( result.stagingStatus != 'COMPLETE' )
            throw new IllegalArgumentException("OCI completion stagingStatus is '${result.stagingStatus}', expected 'COMPLETE'")
        return result
    }

    static OciTaskCompletion validateIdentity(OciTaskManifest expected, String json) {
        final result = OciTaskCompletion.fromJson(json)
        if( result.runId != expected.runId )
            throw new IllegalArgumentException("OCI completion runId mismatch: expected '${expected.runId}', found '${result.runId}'")
        if( result.taskHash != expected.taskHash )
            throw new IllegalArgumentException("OCI completion taskHash mismatch: expected '${expected.taskHash}', found '${result.taskHash}'")
        if( result.attemptId != expected.attemptId )
            throw new IllegalArgumentException("OCI completion attemptId mismatch: expected '${expected.attemptId}', found '${result.attemptId}'")
        return result
    }
}
