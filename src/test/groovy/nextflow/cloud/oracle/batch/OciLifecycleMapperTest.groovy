/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.batch

import spock.lang.Specification
import spock.lang.Unroll

class OciLifecycleMapperTest extends Specification {

    @Unroll
    def 'should map OCI lifecycle #STATE'() {
        when:
        def result = OciLifecycleMapper.map(STATE)

        then:
        result.phase == PHASE
        result.terminal == TERMINAL
        result.successful == SUCCESS
        result.failureType == FAILURE

        where:
        STATE                | PHASE                           | TERMINAL | SUCCESS | FAILURE
        'ACCEPTED'           | OciLifecyclePhase.PENDING       | false    | false   | null
        'WAITING'            | OciLifecyclePhase.PENDING       | false    | false   | null
        'IN_PROGRESS'        | OciLifecyclePhase.RUNNING       | false    | false   | null
        'SUCCEEDED'          | OciLifecyclePhase.SUCCEEDED     | true     | true    | null
        'FAILED'             | OciLifecyclePhase.FAILED        | true     | false   | OciFailureType.INFRASTRUCTURE_FAILED
        'NEEDS_ATTENTION'    | OciLifecyclePhase.FAILED        | true     | false   | OciFailureType.INFRASTRUCTURE_FAILED
        'CANCELING'          | OciLifecyclePhase.CANCELING     | false    | false   | OciFailureType.CANCELED
        'CANCELED'           | OciLifecyclePhase.CANCELED      | true     | false   | OciFailureType.CANCELED
        'UNKNOWN_ENUM_VALUE' | OciLifecyclePhase.UNKNOWN       | true     | false   | OciFailureType.INFRASTRUCTURE_FAILED
        'future-state'       | OciLifecyclePhase.UNKNOWN       | true     | false   | OciFailureType.INFRASTRUCTURE_FAILED
        null                 | OciLifecyclePhase.UNKNOWN       | true     | false   | OciFailureType.INFRASTRUCTURE_FAILED
    }
}
