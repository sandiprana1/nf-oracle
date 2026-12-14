/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import java.nio.file.Path

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import nextflow.cloud.oracle.OciClientFactory
import nextflow.cloud.oracle.config.OciConfig
import nextflow.cloud.oracle.nio.OciPath
import nextflow.cloud.oracle.util.OciRetryPolicy
import nextflow.exception.AbortOperationException
import nextflow.executor.Executor
import nextflow.extension.FilesEx
import nextflow.processor.TaskHandler
import nextflow.processor.TaskMonitor
import nextflow.processor.TaskPollingMonitor
import nextflow.processor.TaskRun
import nextflow.util.Duration
import nextflow.util.ServiceName
import org.pf4j.ExtensionPoint

/** Experimental OCI Batch executor backed by OCI Object Storage. */
@Slf4j
@ServiceName('ocibatch')
@CompileStatic
class OciBatchExecutor extends Executor implements ExtensionPoint {

    private OciConfig ociConfig
    private OciBatchClient client
    private OciTaskProfileResolver profileResolver
    private OciTaskEnvironmentResolver environmentResolver
    private OciImageResolver imageResolver
    private Path remoteBinDir
    private OciAdmissionClient admission
    private OciRuntimeValidator runtimeValidator
    private OciCancellationManager cancellations
    private final Set<String> canceledJobs = new HashSet<>()

    OciConfig getOciConfig() { ociConfig }
    OciBatchClient getClient() { client }
    OciTaskProfileResolver getProfileResolver() { profileResolver }
    OciTaskEnvironmentResolver getEnvironmentResolver() { environmentResolver }
    OciImageResolver getImageResolver() { imageResolver }
    Path getRemoteBinDir() { remoteBinDir }
    OciAdmissionClient getAdmission() { admission }
    OciRuntimeValidator getRuntimeValidator() { runtimeValidator }
    OciCancellationManager getCancellations() { cancellations }

    @Override
    final boolean isContainerNative() { true }

    @Override
    String containerConfigEngine() { 'docker' }

    @Override
    final Path getWorkDir() { session.bucketDir ?: session.workDir }

    @Override
    protected void register() {
        super.register()
        ociConfig = OciConfig.fromSession(session)
        ociConfig.validateRegion()
        ociConfig.batch.validateForExecution()
        validateWorkDir()

        final factory = new OciClientFactory(ociConfig)
        client = new OciRateLimitedBatchClient(
            new OciSdkBatchClient(
                factory.createBatchClient(),
                new OciRetryPolicy(ociConfig.batch.maxApiAttempts)),
            ociConfig.batch.submitRateLimit)
        profileResolver = new OciTaskProfileResolver(ociConfig.batch)
        environmentResolver = new OciTaskEnvironmentResolver(ociConfig.batch)
        imageResolver = new OciStrictImageResolver()
        cancellations = new OciCancellationManager(client,ociConfig.batch.cancellationTimeout.toMillis())
        if( ociConfig.batch.validateRemoteResources ) runtimeValidator = new OciRuntimeValidator((OciRuntimeInspector)client)
        try { runtimeValidator?.validatePool(ociConfig.batch.jobPoolId) }
        catch( Exception error ) { cancellations.close(); client.close(); throw error }
        if( ociConfig.batch.admissionEndpoint )
            admission = new OciAdmissionClient(ociConfig.batch.admissionEndpoint, ociConfig.batch.admissionTokenFile)
        uploadBinDir()
        log.debug "[OCI BATCH] Executor config=$ociConfig"
    }

    protected void validateWorkDir() {
        if( !(workDir instanceof OciPath) ) {
            session.abort()
            throw new AbortOperationException("Executor `ocibatch` requires an OCI Object Storage work directory -- use `-w oci://<bucket>/<prefix>` or set `workDir` in configuration")
        }
    }

    protected void uploadBinDir() {
        if( session.binDir && !session.binDir.empty() && !session.disableRemoteBinDir ) {
            final target = getTempDir()
            log.info "Uploading local `bin` scripts folder to ${target.toUriString()}/bin"
            remoteBinDir = FilesEx.copyTo(session.binDir, target)
        }
    }

    @Override
    protected TaskMonitor createTaskMonitor() {
        final opts = OciConfig.fromSession(session)
        TaskPollingMonitor.create(session, config, name, 1000, opts.batch.pollInterval ?: Duration.of('10 sec'))
    }

    @Override
    TaskHandler createTaskHandler(TaskRun task) {
        new OciBatchTaskHandler(task, this)
    }

    boolean shouldCancelJob(String jobId) {
        if( !jobId ) return false
        if( jobId in canceledJobs ) return false
        synchronized(canceledJobs) {
            return canceledJobs.add(jobId)
        }
    }

    @Override
    void shutdown() {
        try { cancellations?.close() }
        finally { client?.close() }
    }
}
