/* Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0. */
package nextflow.cloud.oracle.batch

import groovy.transform.CompileStatic
import java.util.concurrent.*

/** Never equate a cancel acknowledgement with observed remote termination. */
@CompileStatic
class OciCancellationManager implements AutoCloseable {
    private final OciBatchClient client
    private final long timeoutMillis
    private final ExecutorService workers
    OciCancellationManager(OciBatchClient client, long timeoutMillis) {
        this.client=client;this.timeoutMillis=timeoutMillis
        ThreadFactory factory={ Runnable task ->
            final thread=new Thread(task,'nf-oci-cancel');thread.daemon=true;thread
        } as ThreadFactory
        workers=new ThreadPoolExecutor(2,2,0L,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<Runnable>(256),factory)
    }
    void cancel(String jobId, Closure<Void> observed, Closure<Void> uncertain) {
        workers.submit({
            final deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            try {
                while( System.nanoTime()<deadline && !Thread.currentThread().isInterrupted() ) {
                    try { client.cancel(jobId) } catch( Exception ignored ) { /* A subsequent read is authoritative. */ }
                    final job=client.getJob(jobId)
                    if( job && confirmedTerminal(job.lifecycleState) ) { observed.call(); return }
                    Thread.sleep(1000)
                }
            }
            catch( InterruptedException ignored ) { Thread.currentThread().interrupt() }
            catch( Exception ignored ) { /* Preserve unresolved ownership. */ }
            uncertain.call()
        } as Runnable)
    }
    static boolean confirmedTerminal(String state) {
        state?.toUpperCase() in ['SUCCEEDED','FAILED','CANCELED','CANCELLED']
    }
    @Override void close() {
        workers.shutdown()
        if( !workers.awaitTermination(timeoutMillis+5000,TimeUnit.MILLISECONDS) ) workers.shutdownNow()
    }
}
