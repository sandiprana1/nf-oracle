/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.config

import groovy.transform.CompileStatic

/**
 * Controls how OCI Batch assigns a compute task to a compatible fleet.
 *
 * OCI_DEFAULT intentionally leaves the policy unset so existing deployments
 * retain the service-default behavior.
 */
@CompileStatic
enum OciFleetAssignmentPolicyMode {
    OCI_DEFAULT,
    BEST_FIT,
    FLEX_FIT

    static OciFleetAssignmentPolicyMode parse(Object value) {
        final normalized = (value ?: 'oci-default')
            .toString()
            .trim()
            .replace('-', '_')
            .toUpperCase()
        try {
            return valueOf(normalized)
        }
        catch( IllegalArgumentException e ) {
            throw new IllegalArgumentException("Invalid OCI Batch fleet assignment policy '$value' -- expected one of: oci-default, best-fit, flex-fit")
        }
    }
}
