/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

enum OciFailureType {
    PROCESS_FAILED,
    STAGE_IN_FAILED,
    STAGE_OUT_FAILED,
    INFRASTRUCTURE_FAILED,
    EXECUTION_TIMEOUT,
    ADMISSION_TIMEOUT,
    CANCELED
}
