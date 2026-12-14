/* Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0. */
package nextflow.cloud.oracle.batch

/** Read-only remote contract inspection; no resource creation or image mutation. */
interface OciRuntimeInspector {
    Map inspect(String kind, String id)
}
