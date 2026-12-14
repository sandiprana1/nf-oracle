/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.staging

import groovy.transform.CompileStatic
import groovy.transform.Immutable

@Immutable
@CompileStatic
class OciTaskInput {
    String uri
    String path
    long size
    String checksum

    Map<String,Object> toMap() {
        final result = new LinkedHashMap<String,Object>()
        result.uri = uri
        result.path = path
        result.size = size
        if( checksum ) result.checksum = checksum
        return result
    }
}
