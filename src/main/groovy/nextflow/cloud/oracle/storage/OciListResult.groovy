/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.storage

import groovy.transform.CompileStatic
import groovy.transform.Immutable

@Immutable
@CompileStatic
class OciListResult {
    List<OciObjectMetadata> objects
    List<String> prefixes
    String nextStartWith
}
