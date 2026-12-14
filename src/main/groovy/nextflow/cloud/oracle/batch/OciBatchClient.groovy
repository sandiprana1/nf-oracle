/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

interface OciBatchClient extends AutoCloseable {
    OciBatchSubmission submit(OciBatchJobRequest request)
    OciBatchJobStatus getJob(String jobId)
    OciBatchTaskStatus getTask(String jobId, String taskName)
    void cancel(String jobId)
    void close()
}
