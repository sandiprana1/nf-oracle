/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.util

import java.util.concurrent.ThreadLocalRandom

import com.oracle.bmc.model.BmcException
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

@Slf4j
@CompileStatic
class OciRetryPolicy {

    private static final Set<Integer> RETRYABLE_STATUS = Set.of(-1, 408, 429, 500, 502, 503, 504)

    final int maxAttempts
    final long baseDelayMillis
    final long maxDelayMillis

    OciRetryPolicy(int maxAttempts, long baseDelayMillis = 200L, long maxDelayMillis = 10_000L) {
        if( maxAttempts < 1 )
            throw new IllegalArgumentException('OCI retry maxAttempts must be greater than zero')
        this.maxAttempts = maxAttempts
        this.baseDelayMillis = baseDelayMillis
        this.maxDelayMillis = maxDelayMillis
    }

    <T> T execute(String operation, OciCallable<T> action) {
        int attempt = 1
        while( true ) {
            try {
                return action.call()
            }
            catch( BmcException e ) {
                if( attempt >= maxAttempts || !isRetryable(e) )
                    throw e
                final delay = delayMillis(attempt)
                log.debug "Retrying OCI operation '$operation' after status=${e.statusCode}; requestId=${e.opcRequestId ?: '(none)'}; attempt=${attempt + 1}/$maxAttempts; delay=${delay}ms"
                sleep(delay)
                attempt++
            }
        }
    }

    protected boolean isRetryable(BmcException error) {
        error != null && RETRYABLE_STATUS.contains(error.statusCode)
    }

    protected long delayMillis(int attempt) {
        final exponent = Math.min(20, Math.max(0, attempt - 1))
        final cap = Math.min(maxDelayMillis, baseDelayMillis * (1L << exponent))
        return cap <= 1 ? cap : ThreadLocalRandom.current().nextLong(cap + 1)
    }

    protected void sleep(long millis) {
        try {
            Thread.sleep(millis)
        }
        catch( InterruptedException e ) {
            Thread.currentThread().interrupt()
            throw new IllegalStateException('Interrupted while backing off an OCI API request', e)
        }
    }
}
