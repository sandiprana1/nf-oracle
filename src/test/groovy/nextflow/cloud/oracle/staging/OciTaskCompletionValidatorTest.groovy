/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.staging

import nextflow.cloud.oracle.batch.OciFailureType
import spock.lang.Specification

class OciTaskCompletionValidatorTest extends Specification {

    def manifest = new OciTaskManifest(
        1, 'run-1', 'ab/cd', 'attempt-2', 'oci://bucket/work',
        'oci://bucket/work/attempts/attempt-2/complete.json',
        new OciBootstrap('oci://bucket/bootstrap.tar.gz', 10, 'sha256:abc'),
        [], ['*.txt'])

    def 'should accept current complete attempt'() {
        when:
        def completion = OciTaskCompletionValidator.validate(manifest, completionJson())

        then:
        completion.processExitCode == 0
        completion.outputs[0].path == 'result.txt'
    }

    def 'should reject stale or incomplete attempts'() {
        when:
        OciTaskCompletionValidator.validate(manifest, completionJson(attemptId:'attempt-1'))
        then:
        thrown(IllegalArgumentException)

        when:
        OciTaskCompletionValidator.validate(manifest, completionJson(runId:'old-run'))
        then:
        thrown(IllegalArgumentException)

        when:
        OciTaskCompletionValidator.validate(manifest, completionJson(stagingStatus:'FAILED', failureType:'STAGE_OUT_FAILED'))
        then:
        thrown(IllegalArgumentException)
    }

    def 'should parse failure completion only for classification'() {
        when:
        def result = OciTaskCompletionValidator.validateIdentity(
            manifest,
            completionJson(processExitCode:125, stagingStatus:'FAILED', failureType:'STAGE_IN_FAILED'))

        then:
        result.failureType == OciFailureType.STAGE_IN_FAILED
        result.stagingStatus == 'FAILED'
    }

    private String completionJson(Map overrides=[:]) {
        def values = [
            schemaVersion:1, runId:'run-1', taskHash:'ab/cd', attemptId:'attempt-2',
            processExitCode:0, stagingStatus:'COMPLETE',
            outputs:[[path:'result.txt', uri:'oci://bucket/work/result.txt', size:3, checksum:'sha256:abc']]
        ] + overrides
        groovy.json.JsonOutput.toJson(values)
    }
}
