/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.batch

class FakeOciBatchClient implements OciBatchClient {
    OciBatchJobStatus job
    OciBatchTaskStatus task
    OciBatchJobRequest submitted
    List<String> canceled = []

    OciBatchSubmission submit(OciBatchJobRequest request) {
        submitted = request
        new OciBatchSubmission('ocid1.batchjob.test', 'request-1')
    }
    OciBatchJobStatus getJob(String jobId) { job }
    OciBatchTaskStatus getTask(String jobId, String taskName) { task }
    void cancel(String jobId) { canceled << jobId }
    void close() {}
}
