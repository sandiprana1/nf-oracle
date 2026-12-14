/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.batch

import com.google.common.util.concurrent.RateLimiter
import groovy.transform.CompileStatic
import nextflow.util.RateUnit

/** Bounds create-job request rate independently of task polling cadence. */
@CompileStatic
class OciRateLimitedBatchClient implements OciBatchClient, OciRuntimeInspector {
    private final OciBatchClient target
    private final RateLimiter submitLimiter

    OciRateLimitedBatchClient(OciBatchClient target, String submitRateLimit) {
        this.target = Objects.requireNonNull(target, 'target')
        this.submitLimiter = RateUnit.of(submitRateLimit).rateLimiter
    }

    @Override
    OciBatchSubmission submit(OciBatchJobRequest request) {
        submitLimiter.acquire()
        return target.submit(request)
    }

    @Override OciBatchJobStatus getJob(String jobId) { target.getJob(jobId) }
    @Override OciBatchTaskStatus getTask(String jobId, String taskName) { target.getTask(jobId, taskName) }
    @Override void cancel(String jobId) { target.cancel(jobId) }
    @Override void close() { target.close() }
    @Override Map inspect(String kind, String id) {
        if( !(target instanceof OciRuntimeInspector) ) throw new IllegalStateException('Remote contract inspection is unavailable')
        ((OciRuntimeInspector)target).inspect(kind,id)
    }
}
