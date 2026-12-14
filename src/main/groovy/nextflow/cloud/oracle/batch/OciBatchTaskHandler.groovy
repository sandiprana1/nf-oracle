/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.nio.file.Files
import groovy.json.JsonOutput

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import nextflow.SysEnv
import nextflow.cloud.oracle.nio.OciPath
import nextflow.cloud.oracle.staging.OciTaskCompletion
import nextflow.cloud.oracle.staging.OciTaskCompletionStore
import nextflow.cloud.oracle.staging.OciTaskManifest
import nextflow.cloud.oracle.staging.OciTaskManifestBuilder
import nextflow.exception.ProcessException
import nextflow.exception.ProcessSubmitException
import nextflow.processor.TaskHandler
import nextflow.processor.TaskRun
import nextflow.processor.TaskStatus
import nextflow.util.TestOnly

/** Reconciles OCI Batch lifecycle with the agent's attempt-specific completion. */
@Slf4j
@CompileStatic
class OciBatchTaskHandler extends TaskHandler {

    private OciBatchExecutor executor
    private OciBatchClient client
    private OciBatchScriptLauncher launcher
    private OciTaskManifest manifest
    private final OciTaskManifestBuilder manifestBuilder = new OciTaskManifestBuilder()
    private final OciTaskCompletionStore completionStore = new OciTaskCompletionStore()

    private OciPath outputFile
    private OciPath errorFile
    private OciPath completionFile
    private String attemptId
    private String taskName = 'nextflow-task'
    private String retryToken
    private volatile String jobId
    private int missingJobAttempts
    private int missingTaskAttempts
    private long completionWaitStarted
    private boolean admitted
    private long lastAdmissionWarning
    private long nextAdmissionCheck
    private long admissionWaitStarted
    private OciSubmissionJournal journal
    private boolean recovered

    @TestOnly
    protected OciBatchTaskHandler() {}

    OciBatchTaskHandler(TaskRun task, OciBatchExecutor executor) {
        super(task)
        this.executor = Objects.requireNonNull(executor, 'executor')
        this.client = executor.client
        if( !(task.workDir instanceof OciPath) )
            throw new IllegalArgumentException("OCI Batch task work directory must use oci://: ${task.workDir}")
        this.outputFile = (OciPath)task.workDir.resolve(TaskRun.CMD_OUTFILE)
        this.errorFile = (OciPath)task.workDir.resolve(TaskRun.CMD_ERRFILE)
        this.attemptId = "${task.config.attempt ?: 1}-${UUID.randomUUID()}"
        this.completionFile = (OciPath)task.workDir.resolve("attempts/$attemptId/complete.json")
        this.retryToken = UUID.nameUUIDFromBytes("${executor.session.uniqueId}:${task.hashLog}:$attemptId".getBytes(StandardCharsets.UTF_8)).toString()
        if( executor.ociConfig.batch.submissionJournal ) {
            journal = new OciSubmissionJournal(task.workDir.resolve(".oci-submission-${executor.session.uniqueId}.json"),executor.session.uniqueId.toString(),task.hashLog)
            final previous=journal.snapshot()
            if( previous && previous.get('state') != 'TERMINAL' && previous.get('state') != 'PREPARED' ) {
                if( !previous.get('job_id') || previous.get('state') in ['CANCEL_REQUESTED','CANCELLATION_UNCONFIRMED'] )
                    throw new IllegalArgumentException('Uncertain OCI submission/cancellation remains in the work-directory journal; reconcile the recorded attempt before resume')
                this.jobId=previous.get('job_id').toString()
                this.attemptId=previous.get('attempt_id').toString()
                this.retryToken=previous.get('retry_token').toString()
                this.completionFile=(OciPath)task.workDir.resolve("attempts/$attemptId/complete.json")
                this.recovered=true
            }
        }
    }

    String getJobId() { jobId }
    String getAttemptId() { attemptId }
    OciTaskManifest getManifest() { manifest }

    @Override
    nextflow.trace.TraceRecord getTraceRecord() {
        final record=super.getTraceRecord()
        if( jobId ) record.put('native_id',jobId)
        return record
    }

    @Override
    void prepareLauncher() {
        if( recovered ) {
            manifest=OciTaskManifest.fromJson(Files.readString(OciTaskManifestBuilder.manifestPath((OciPath)task.workDir,attemptId)))
            if( manifest.runId != executor.session.uniqueId.toString() || manifest.taskHash != task.hashLog || manifest.attemptId != attemptId )
                throw new IllegalArgumentException('Recovered OCI attempt manifest identity mismatch')
            return
        }
        try {
            executor.runtimeValidator?.validate(executor.ociConfig.batch.jobPoolId,
                executor.profileResolver.resolve(task),executor.environmentResolver.resolve(task),
                executor.imageResolver.validate(task.getContainer()),OciResourceRequirements.from(task.config),executor.ociConfig.batch.scratchBackend)
            final bean = task.toTaskBean()
            launcher = new OciBatchScriptLauncher(bean, executor.remoteBinDir != null)
            launcher.build()
            manifest = manifestBuilder.build(
                executor.session.uniqueId.toString(),
                task.hashLog,
                attemptId,
                (OciPath)task.workDir,
                launcher.remoteInputFiles,
                bean.outputFiles,
                executor.remoteBinDir)
        }
        catch( Exception e ) {
            // Launcher/contract validation happens before any CreateBatchJob.
            // Return an already acquired reservation if this preparation fails.
            admissionEvent('terminal')
            throw e
        }
    }

    @Override
    boolean isReady() {
        if( !super.isReady() ) return false
        if( recovered ) return true
        if( executor?.admission == null || admitted ) return true
        if( !admissionWaitStarted ) admissionWaitStarted=System.currentTimeMillis()
        if( System.currentTimeMillis()-admissionWaitStarted > executor.ociConfig.batch.admissionTimeout.toMillis() )
            throw new OciTaskException(OciFailureType.ADMISSION_TIMEOUT,'ADMISSION_TIMEOUT',false,null,'Controller admission deadline exceeded before OCI submission; no remote task was launched')
        if( System.currentTimeMillis() < nextAdmissionCheck ) return false
        nextAdmissionCheck = System.currentTimeMillis()+1000
        final resourceKey = OciResourceRequirements.from(task.config).cacheKey()
        final profileId = executor.profileResolver.resolve(task)
        try {
            admitted = executor.admission.acquire(attemptId, resourceKey, profileId)
            return admitted
        }
        catch( IllegalArgumentException e ) {
            throw new ProcessSubmitException("Shared admission contract rejected `${task.lazyName()}`: ${e.message}", e)
        }
        catch( IOException e ) {
            if( System.currentTimeMillis()-lastAdmissionWarning > 60000 ) {
                log.warn "[OCI BATCH] Shared admission unavailable/rejected for `${task.lazyName()}`; keeping task unsubmitted. ${e.message}"
                lastAdmissionWarning = System.currentTimeMillis()
            }
            return false
        }
    }

    @Override
    void submit() {
        if( recovered ) { this.status=TaskStatus.SUBMITTED; return }
        boolean submissionStarted = false
        try {
            if( manifest == null )
                throw new ProcessSubmitException('OCI Batch task manifest was not prepared before submission')
            if( executor?.admission != null && !admitted )
                throw new ProcessSubmitException('Shared capacity admission was not acquired')
            // Request validation cannot create a remote job. Release its local
            // reservation on failure; only an attempted submit can be uncertain.
            final request = newSubmitRequest()
            journal?.save('SUBMITTING',attemptId,retryToken)
            submissionStarted = true
            final submission = client.submit(request)
            if( !submission?.jobId )
                throw new ProcessSubmitException('OCI Batch returned no job OCID')
            this.jobId = submission.jobId
            journal?.save('SUBMITTED',attemptId,retryToken,jobId)
            admissionEvent('submitted')
            this.status = TaskStatus.SUBMITTED
            log.debug "[OCI BATCH] Process `${task.lazyName()}` submitted > job=$jobId; requestId=${submission.requestId ?: '(none)'}; work-dir=${task.workDirStr}"
        }
        catch( ProcessSubmitException e ) {
            if( submissionStarted ) recordJournal('UNCERTAIN')
            admissionEvent(submissionStarted ? 'uncertain' : 'terminal')
            throw e
        }
        catch( Exception e ) {
            if( submissionStarted ) recordJournal('UNCERTAIN')
            admissionEvent(submissionStarted ? 'uncertain' : 'terminal')
            throw new ProcessSubmitException("Unable to submit OCI Batch process `${task.lazyName()}`: ${e.message}", e)
        }
    }

    protected OciBatchJobRequest newSubmitRequest() {
        final image = executor.imageResolver.validate(task.getContainer())
        final profileId=executor.profileResolver.resolve(task)
        final environmentId=executor.environmentResolver.resolve(task)
        executor.runtimeValidator?.validate(executor.ociConfig.batch.jobPoolId,profileId,environmentId,image,
            OciResourceRequirements.from(task.config),executor.ociConfig.batch.scratchBackend)
        final manifestUri = OciTaskManifestBuilder.manifestPath((OciPath)task.workDir, attemptId).toUri().toString()
        if( executor.ociConfig.batch.enforceTaskTime && task.config.getTime() ) {
            final seconds=(long)Math.ceil(task.config.getTime().toMillis()/1000d)
            if( seconds < 1 || seconds > 31536000 ) throw new IllegalArgumentException('OCI command time must be between one second and one year')
            final document=manifest.toMap()
            document.put('schemaVersion',2)
            document.put('execution',[maxCommandSeconds:seconds,terminationGraceSeconds:executor.ociConfig.batch.terminationGraceSeconds,
                stageTimeoutSeconds:executor.ociConfig.batch.stageTimeout.toSeconds()])
            Files.writeString(OciTaskManifestBuilder.manifestPath((OciPath)task.workDir,attemptId),JsonOutput.toJson(document))
        }
        final env = new LinkedHashMap<String,String>()
        final debug = SysEnv.get('NXF_DEBUG')
        if( debug ) env.put('NXF_DEBUG', debug)
        // OCI Batch injects the RPST and private key for its batchjob principal,
        // but currently omits the region required by OCI SDK RP v2.2.
        env.put('OCI_RESOURCE_PRINCIPAL_REGION', executor.ociConfig.region)
        env.put('NXF_OCI_REGION', executor.ociConfig.region)
        final dnsServer = executor.ociConfig.batch.dnsServer
        if( dnsServer ) env.put('NXF_OCI_DNS_SERVER', dnsServer)
        final storage = executor.ociConfig.objectStorage
        env.put('NXF_OCI_AGENT_TRANSFERS', storage.maxConnections.toString())
        env.put('NXF_OCI_AGENT_MAX_ATTEMPTS', storage.maxTransferAttempts.toString())
        // OCI Go SDK defaults its HTTP client to 60 seconds, including reading
        // the response body. Give each large-object attempt enough time to end.
        env.put('OCI_CUSTOM_CLIENT_TIMEOUT', storage.transferTimeout.toSeconds().toString())
        env.put('NXF_OCI_AGENT_MULTIPART_THRESHOLD', storage.multipartThreshold.bytes.toString())
        env.put('NXF_OCI_AGENT_PART_SIZE', storage.multipartPartSize.bytes.toString())
        env.put('NXF_OCI_TELEMETRY', executor.ociConfig.batch.telemetryEnabled.toString())
        env.put('NXF_OCI_SCRATCH_BACKEND', executor.ociConfig.batch.scratchBackend)
        env.put('NXF_OCI_SCRATCH_RESERVE_BYTES', (executor.ociConfig.batch.localScratchReserveGb * 1073741824L).toString())
        env.put('NXF_OCI_SCRATCH_MIN_FREE_BYTES', (executor.ociConfig.batch.localScratchMinFreeGb * 1073741824L).toString())
        env.put('NXF_OCI_TELEMETRY_INTERVAL', executor.ociConfig.batch.telemetryIntervalSeconds.toString() + 's')
        env.put('NXF_OCI_TELEMETRY_CHECKPOINT', executor.ociConfig.batch.telemetryCheckpointSeconds.toString() + 's')
        final display = sanitize("nf-${task.hashLog}-${task.lazyName()}", 255)
        final tags = [
            'nextflow-run-id': executor.session.uniqueId.toString(),
            'nextflow-task-hash': task.hashLog,
            'nextflow-attempt-id': attemptId,
        ] as Map<String,String>
        final portalJob = System.getenv('NF_PORTAL_JOB_ID')
        if( portalJob && portalJob ==~ /[a-f0-9]{32}/ ) tags.put('nextflow-portal-job-id', portalJob)
        return new OciBatchJobRequest(
            executor.ociConfig.batch.compartmentId,
            executor.ociConfig.batch.jobPoolId,
            profileId,
            environmentId,
            display,
            "Nextflow process ${task.lazyName()} using $image",
            taskName,
            List.of(executor.ociConfig.batch.agentPath),
            List.of('run', '--manifest', manifestUri),
            env,
            tags,
            executor.ociConfig.batch.fleetAssignmentPolicy,
            executor.ociConfig.batch.flexFitThreshold,
            retryToken)
    }

    @Override
    boolean checkIfRunning() {
        if( !jobId || !isSubmitted() ) return false
        final job = getJobOrHandleMissing()
        if( isCompleted() ) return true
        if( job == null ) return false
        final taskStatus = getTaskOrHandleMissing(job)
        if( isCompleted() ) return true
        final state = effectiveState(job, taskStatus)
        if( state.phase == OciLifecyclePhase.RUNNING || state.terminal ) {
            status = TaskStatus.RUNNING
            return true
        }
        return false
    }

    @Override
    boolean checkIfCompleted() {
        if( isCompleted() ) return true
        if( !jobId || !isRunning() ) return false

        final job = getJobOrHandleMissing()
        if( isCompleted() ) return true
        if( job == null ) return false
        final remoteTask = getTaskOrHandleMissing(job)
        if( isCompleted() ) return true
        final state = effectiveState(job, remoteTask)
        if( state.phase == OciLifecyclePhase.UNKNOWN || (state.terminal && !OciCancellationManager.confirmedTerminal(job.lifecycleState) && !OciCancellationManager.confirmedTerminal(remoteTask?.lifecycleState)) ) {
            recordJournal('UNCERTAIN'); admissionEvent('uncertain')
            markFailed(OciFailureType.INFRASTRUCTURE_FAILED,'Unrecognized provider state; remote termination is unconfirmed. Reconcile before retry/cleanup.',Integer.MAX_VALUE)
            return true
        }
        if( !state.terminal ) {
            // This is a generous residency watchdog, not the command timer.
            // The agent enforces command time excluding stage-in/stage-out.
            if( executor.ociConfig.batch.enforceTaskTime && task.config.getTime() && startTimeMillis ) {
                final budget=task.config.getTime().toMillis()+2L*executor.ociConfig.batch.stageTimeout.toMillis()+
                    executor.ociConfig.batch.completionTimeout.toMillis()+executor.ociConfig.batch.terminationGraceSeconds*1000L
                if( System.currentTimeMillis()-startTimeMillis>budget ) {
                    kill()
                    markFailed(OciFailureType.EXECUTION_TIMEOUT,'Agent residency watchdog expired; remote cancellation must be reconciled before retry/cleanup.',Integer.MAX_VALUE)
                    return true
                }
            }
            return false
        }
        recordJournal('TERMINAL')
        admissionEvent('terminal')

        if( !state.successful ) {
            try {
                final completion = completionStore.loadFailureIfPresent(manifest, completionPath())
                if( completion?.failureType != null ) {
                    applyCompletion(completion)
                    return true
                }
            }
            catch( Exception e ) {
                log.debug "[OCI BATCH] Ignoring invalid failure completion for job=$jobId: ${e.message}"
            }
            final reason = failureReason(job, remoteTask)
            markFailed(state.failureType ?: OciFailureType.INFRASTRUCTURE_FAILED, reason, Integer.MAX_VALUE)
            return true
        }

        try {
            final completion = completionStore.loadIfPresent(manifest, completionPath())
            if( completion == null ) {
                if( completionWaitStarted == 0L ) completionWaitStarted = System.currentTimeMillis()
                if( System.currentTimeMillis() - completionWaitStarted < executor.ociConfig.batch.completionTimeout.toMillis() )
                    return false
                markFailed(OciFailureType.STAGE_OUT_FAILED,
                    "OCI Batch job $jobId succeeded but the completion manifest was not published within ${executor.ociConfig.batch.completionTimeout}",
                    Integer.MAX_VALUE)
                return true
            }
            applyCompletion(completion)
            return true
        }
        catch( Exception e ) {
            markFailed(OciFailureType.STAGE_OUT_FAILED,
                "Invalid OCI task completion for job $jobId: ${e.message}",
                Integer.MAX_VALUE)
            return true
        }
    }

    private OciBatchJobStatus getJobOrHandleMissing() {
        final job = client.getJob(jobId)
        if( job != null ) {
            missingJobAttempts = 0
            return job
        }
        if( ++missingJobAttempts >= executor.ociConfig.batch.missingJobMaxAttempts ) {
            markFailed(OciFailureType.INFRASTRUCTURE_FAILED,
                "OCI Batch job $jobId was not found after $missingJobAttempts consecutive polls",
                Integer.MAX_VALUE)
        }
        return null
    }

    private OciBatchTaskStatus getTaskOrHandleMissing(OciBatchJobStatus job) {
        final remoteTask = client.getTask(jobId, taskName)
        if( remoteTask != null ) {
            missingTaskAttempts = 0
            return remoteTask
        }
        final jobState = OciLifecycleMapper.map(job.lifecycleState)
        if( jobState.phase in [OciLifecyclePhase.RUNNING, OciLifecyclePhase.SUCCEEDED] &&
            ++missingTaskAttempts >= executor.ociConfig.batch.missingJobMaxAttempts ) {
            markFailed(OciFailureType.INFRASTRUCTURE_FAILED,
                "OCI Batch task '$taskName' in job $jobId was not found after $missingTaskAttempts consecutive polls",
                Integer.MAX_VALUE)
        }
        return null
    }

    private static OciLifecycleStatus effectiveState(OciBatchJobStatus job, OciBatchTaskStatus task) {
        final jobState = OciLifecycleMapper.map(job.lifecycleState)
        if( jobState.terminal ) return jobState
        return task != null ? OciLifecycleMapper.map(task.lifecycleState) : jobState
    }

    private void applyCompletion(OciTaskCompletion completion) {
        task.exitStatus = completion.processExitCode
        task.stdout = outputFile
        task.stderr = errorFile
        if( completion.processExitCode != 0 || completion.failureType != null ) {
            final type = completion.failureType ?: OciFailureType.PROCESS_FAILED
            task.error = new OciTaskException(type,type.name(),false,jobId,"OCI task $jobId failed [$type]: ${completion.message ?: "process exit ${completion.processExitCode}"}")
        }
        status = TaskStatus.COMPLETED
    }

    private Path completionPath() {
        if( completionFile != null ) return completionFile
        return Path.of(URI.create(manifest.completionUri))
    }

    private void markFailed(OciFailureType type, String message, int exitStatus) {
        task.exitStatus = exitStatus
        task.stdout = outputFile
        task.stderr = errorFile
        task.error = type == OciFailureType.INFRASTRUCTURE_FAILED ? OciTaskException.infrastructure(jobId,message) :
            new OciTaskException(type,type.name(),false,jobId,"OCI task $jobId failed [$type]: $message")
        status = TaskStatus.COMPLETED
    }

    private void admissionEvent(String event) {
        if( !admitted || executor?.admission == null ) return
        try { executor.admission.event(attemptId,event,jobId) }
        catch( Exception e ) {
            // Never drop a known Batch Job merely because bookkeeping failed.
            // The portal reconciler retains/rechecks the allocation.
            log.warn "[OCI BATCH] Admission $event reconciliation needed for job=${jobId ?: '(unknown)'}: ${e.message}"
        }
    }

    private static String failureReason(OciBatchJobStatus job, OciBatchTaskStatus task) {
        final values = new ArrayList<String>()
        if( task?.lifecycleDetails ) values.add(task.lifecycleDetails)
        values.addAll(task?.errors ?: Collections.<String>emptyList())
        if( job?.lifecycleDetails ) values.add(job.lifecycleDetails)
        return values ? values.join(' - ') : 'OCI Batch reported a terminal failure without lifecycle details'
    }

    @Override
    protected void killTask() {
        if( jobId && executor.shouldCancelJob(jobId) ) {
            log.debug "[OCI BATCH] Canceling job $jobId"
            recordJournal('CANCEL_REQUESTED')
            if( executor.cancellations ) {
                executor.cancellations.cancel(jobId,{
                    recordJournal('TERMINAL'); admissionEvent('terminal'); return null
                },{
                    recordJournal('CANCELLATION_UNCONFIRMED'); admissionEvent('uncertain')
                    log.warn "[OCI BATCH] Cancellation unconfirmed for job=$jobId; reconcile remote state before retry/cleanup"
                    return null
                })
            }
            else client.cancel(jobId)
        }
    }

    private void recordJournal(String state) {
        try { journal?.save(state,attemptId,retryToken,jobId) }
        catch( Exception ignored ) { log.warn "[OCI BATCH] Could not persist $state for job=${jobId ?: '(unknown)'}; preserve work/cache and reconcile before resume" }
    }

    private static String sanitize(String value, int max) {
        final result = value.replaceAll(/[^A-Za-z0-9_.-]+/, '-').replaceAll(/^-+|-+$/, '')
        return result.take(max) ?: 'nextflow-task'
    }
}
