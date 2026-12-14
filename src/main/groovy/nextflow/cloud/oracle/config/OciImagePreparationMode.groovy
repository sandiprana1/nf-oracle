/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.config

import groovy.transform.CompileStatic

@CompileStatic
enum OciImagePreparationMode {
    STRICT,
    MIRROR,
    MUTATE,
    BUILD

    static OciImagePreparationMode parse(Object value) {
        final normalized = (value ?: 'strict').toString().trim().toUpperCase()
        try {
            return valueOf(normalized)
        }
        catch( IllegalArgumentException e ) {
            throw new IllegalArgumentException("Invalid OCI Batch image mode '$value' -- expected one of: strict, mirror, mutate, build")
        }
    }
}
