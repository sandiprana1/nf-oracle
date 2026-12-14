/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic

@CompileStatic
class OciStrictImageResolver implements OciImageResolver {

    @Override
    String validate(String image) {
        if( !image || !(image ==~ /(?i)^[a-z0-9-]+\.ocir\.io\/[a-z0-9_.-]+\/[a-z0-9_.\/-]+(?::[a-z0-9_.-]+|@sha256:[a-f0-9]{64})?$/) ) {
            throw new IllegalArgumentException("""OCI Batch container cannot be used in strict mode.

Expected:
- image available in regional OCIR (for example, iad.ocir.io/namespace/repository:tag)
- non-root execution configured in the pre-created Task Environment
- /opt/nextflow/bin/nxf-oci-agent available
- writable task scratch directory

Offending image: ${image ?: '(missing)'}

Configure a compatible image and matching oci.batch.taskEnvironmentId.""")
        }
        return image
    }
}
