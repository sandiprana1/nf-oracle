/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.util

import com.oracle.bmc.model.BmcException
import spock.lang.Specification

class OciRetryPolicyTest extends Specification {

    def 'should retry throttling with bounded attempts'() {
        given:
        def policy = new NoSleepRetryPolicy(3)
        int calls

        when:
        def result = policy.execute('test', ({
            if( ++calls < 3 ) throw new BmcException(429, 'TooManyRequests', 'slow down', 'request-id')
            return 'ok'
        } as OciCallable<String>))

        then:
        result == 'ok'
        calls == 3
        policy.delays.size() == 2
    }

    def 'should not retry non-retryable service failures'() {
        given:
        def policy = new NoSleepRetryPolicy(5)
        int calls

        when:
        policy.execute('test', ({
            calls++
            throw new BmcException(400, 'InvalidParameter', 'bad request', 'request-id')
        } as OciCallable<String>))

        then:
        thrown(BmcException)
        calls == 1
        policy.delays.empty
    }

    private static class NoSleepRetryPolicy extends OciRetryPolicy {
        final List<Long> delays = []
        NoSleepRetryPolicy(int attempts) { super(attempts, 1L, 2L) }
        @Override protected void sleep(long millis) { delays << millis }
    }
}
