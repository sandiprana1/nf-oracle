/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic

@CompileStatic
class OciLifecycleMapper {

    static OciLifecycleStatus map(Object value) {
        final state = normalize(value)
        switch( state ) {
            case 'ACCEPTED':
            case 'WAITING':
                return new OciLifecycleStatus(OciLifecyclePhase.PENDING, false, false, null)
            case 'IN_PROGRESS':
            case 'INPROGRESS':
                return new OciLifecycleStatus(OciLifecyclePhase.RUNNING, false, false, null)
            case 'SUCCEEDED':
                return new OciLifecycleStatus(OciLifecyclePhase.SUCCEEDED, true, true, null)
            case 'FAILED':
            case 'NEEDS_ATTENTION':
            case 'NEEDSATTENTION':
                return new OciLifecycleStatus(OciLifecyclePhase.FAILED, true, false, OciFailureType.INFRASTRUCTURE_FAILED)
            case 'CANCELING':
                return new OciLifecycleStatus(OciLifecyclePhase.CANCELING, false, false, OciFailureType.CANCELED)
            case 'CANCELED':
            case 'CANCELLED':
                return new OciLifecycleStatus(OciLifecyclePhase.CANCELED, true, false, OciFailureType.CANCELED)
            case 'UNKNOWN':
            case 'UNKNOWN_ENUM_VALUE':
            case 'UNKNOWNENUMVALUE':
            default:
                // Failing closed avoids polling forever when OCI introduces a
                // state the plugin cannot interpret safely.
                return new OciLifecycleStatus(OciLifecyclePhase.UNKNOWN, true, false, OciFailureType.INFRASTRUCTURE_FAILED)
        }
    }

    private static String normalize(Object value) {
        if( value == null )
            return 'UNKNOWN'
        value.toString().trim().replace('-','_').replace(' ','_').toUpperCase()
    }
}
