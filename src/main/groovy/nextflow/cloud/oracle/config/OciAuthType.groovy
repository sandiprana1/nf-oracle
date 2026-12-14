/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.config

import groovy.transform.CompileStatic

@CompileStatic
enum OciAuthType {
    CONFIG,
    INSTANCE_PRINCIPAL,
    RESOURCE_PRINCIPAL

    static OciAuthType parse(Object value) {
        final normalized = (value ?: 'config').toString().trim().toLowerCase().replace('_','-')
        switch( normalized ) {
            case 'config': return CONFIG
            case 'instance-principal': return INSTANCE_PRINCIPAL
            case 'resource-principal': return RESOURCE_PRINCIPAL
            default:
                throw new IllegalArgumentException("Invalid OCI authentication type '$value' -- expected one of: config, instance-principal, resource-principal")
        }
    }

    String configName() {
        name().toLowerCase().replace('_','-')
    }
}
