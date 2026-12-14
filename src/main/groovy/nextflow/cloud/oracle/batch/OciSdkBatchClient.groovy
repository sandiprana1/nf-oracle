/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import com.oracle.bmc.batch.BatchComputing
import com.oracle.bmc.batch.model.BatchTaskExecutionDetails
import com.oracle.bmc.batch.model.BatchJob
import com.oracle.bmc.batch.model.BatchTask
import com.oracle.bmc.batch.model.ComputeTask
import com.oracle.bmc.batch.model.ComputeTaskExecutionDetails
import com.oracle.bmc.batch.model.CreateBatchJobDetails
import com.oracle.bmc.batch.model.CreateBatchTaskDetails
import com.oracle.bmc.batch.model.CreateComputeTaskDetails
import com.oracle.bmc.batch.model.EnvironmentVariable
import com.oracle.bmc.batch.model.BestFitFleetAssignmentPolicy
import com.oracle.bmc.batch.model.FleetAssignmentPolicy
import com.oracle.bmc.batch.model.FlexFitFleetAssignmentPolicy
import com.oracle.bmc.batch.requests.CancelBatchJobRequest
import com.oracle.bmc.batch.requests.CreateBatchJobRequest
import com.oracle.bmc.batch.requests.GetBatchJobRequest
import com.oracle.bmc.batch.requests.GetBatchTaskRequest
import com.oracle.bmc.batch.responses.CreateBatchJobResponse
import com.oracle.bmc.batch.responses.GetBatchJobResponse
import com.oracle.bmc.batch.responses.GetBatchTaskResponse
import com.oracle.bmc.model.BmcException
import groovy.transform.CompileStatic
import groovy.transform.CompileDynamic
import com.oracle.bmc.batch.requests.GetBatchJobPoolRequest
import com.oracle.bmc.batch.requests.GetBatchContextRequest
import com.oracle.bmc.batch.requests.GetBatchTaskProfileRequest
import com.oracle.bmc.batch.requests.GetBatchTaskEnvironmentRequest
import groovy.util.logging.Slf4j
import nextflow.cloud.oracle.util.OciCallable
import nextflow.cloud.oracle.util.OciRetryPolicy
import nextflow.cloud.oracle.config.OciFleetAssignmentPolicyMode

@Slf4j
@CompileStatic
class OciSdkBatchClient implements OciBatchClient, OciRuntimeInspector {

    private static final int DESCRIPTION_MAX_LENGTH = 255

    private final BatchComputing client
    private final OciRetryPolicy retry

    OciSdkBatchClient(BatchComputing client, OciRetryPolicy retry) {
        this.client = Objects.requireNonNull(client, 'client')
        this.retry = Objects.requireNonNull(retry, 'retry')
    }

    @Override
    OciBatchSubmission submit(OciBatchJobRequest request) {
        final String description = limitDescription(request.description)
        final taskBuilder = CreateComputeTaskDetails.builder()
            .name(request.taskName)
            .description(description)
            .batchTaskProfileId(request.taskProfileId)
            .batchTaskEnvironmentId(request.taskEnvironmentId)
            .command(request.command)
            .arguments(request.arguments)
            .environmentVariables(environment(request.environment))
        final policy = fleetAssignmentPolicy(request)
        if( policy != null )
            taskBuilder.fleetAssignmentPolicy(policy)
        final task = taskBuilder.build()

        final details = CreateBatchJobDetails.builder()
            .compartmentId(request.compartmentId)
            .batchJobPoolId(request.jobPoolId)
            .displayName(request.displayName)
            .description(description)
            .tasks(List.<CreateBatchTaskDetails>of(task))
            .freeformTags(request.tags ?: Collections.<String,String>emptyMap())
            .build()

        final sdkRequest = CreateBatchJobRequest.builder()
            .createBatchJobDetails(details)
            .opcRetryToken(request.retryToken)
            .build()

        final CreateBatchJobResponse response = retry.execute('CreateBatchJob', ({ client.createBatchJob(sdkRequest) } as OciCallable<CreateBatchJobResponse>))
        final String jobId = response.batchJob?.id
        if( !jobId )
            throw new IllegalStateException("OCI Batch CreateBatchJob returned no job OCID; requestId=${response.opcRequestId ?: '(none)'}")
        return new OciBatchSubmission(jobId, response.opcRequestId)
    }

    private static String limitDescription(String description) {
        return description?.take(DESCRIPTION_MAX_LENGTH)
    }

    private static FleetAssignmentPolicy fleetAssignmentPolicy(OciBatchJobRequest request) {
        switch( request.fleetAssignmentPolicy ?: OciFleetAssignmentPolicyMode.OCI_DEFAULT ) {
            case OciFleetAssignmentPolicyMode.BEST_FIT:
                return BestFitFleetAssignmentPolicy.builder().build()
            case OciFleetAssignmentPolicyMode.FLEX_FIT:
                final builder = FlexFitFleetAssignmentPolicy.builder()
                if( request.flexFitThreshold != null )
                    builder.threshold(request.flexFitThreshold)
                return builder.build()
            case OciFleetAssignmentPolicyMode.OCI_DEFAULT:
                return null
            default:
                throw new IllegalArgumentException("Unsupported OCI Batch fleet assignment policy: ${request.fleetAssignmentPolicy}")
        }
    }

    @Override
    OciBatchJobStatus getJob(String jobId) {
        final request = GetBatchJobRequest.builder().batchJobId(jobId).build()
        try {
            final GetBatchJobResponse response = retry.execute('GetBatchJob', ({ client.getBatchJob(request) } as OciCallable<GetBatchJobResponse>))
            final BatchJob job = response.batchJob
            return job ? new OciBatchJobStatus(job.id, state(job.lifecycleState), job.lifecycleDetails, response.opcRequestId) : null
        }
        catch( BmcException e ) {
            if( e.statusCode == 404 )
                return null
            throw e
        }
    }

    @Override
    OciBatchTaskStatus getTask(String jobId, String taskName) {
        final request = GetBatchTaskRequest.builder().batchJobId(jobId).taskName(taskName).build()
        try {
            final GetBatchTaskResponse response = retry.execute('GetBatchTask', ({ client.getBatchTask(request) } as OciCallable<GetBatchTaskResponse>))
            final BatchTask task = response.batchTask
            if( !task )
                return null
            final errors = new ArrayList<String>()
            if( task instanceof ComputeTask ) {
                for( BatchTaskExecutionDetails entry : ((ComputeTask)task).mostRecentExecutionHistory ?: Collections.<BatchTaskExecutionDetails>emptyList() ) {
                    if( entry instanceof ComputeTaskExecutionDetails )
                        errors.addAll(((ComputeTaskExecutionDetails)entry).errors ?: Collections.<String>emptyList())
                }
            }
            return new OciBatchTaskStatus(task.name, state(task.lifecycleState), task.lifecycleDetails, errors, response.opcRequestId)
        }
        catch( BmcException e ) {
            if( e.statusCode == 404 )
                return null
            throw e
        }
    }

    @Override
    void cancel(String jobId) {
        final request = CancelBatchJobRequest.builder().batchJobId(jobId).build()
        try {
            retry.execute('CancelBatchJob', ({ client.cancelBatchJob(request); return Boolean.TRUE } as OciCallable<Boolean>))
        }
        catch( BmcException e ) {
            if( e.statusCode == 404 ) {
                log.debug "OCI Batch cancel raced with a terminal or missing job=$jobId; status=${e.statusCode}; requestId=${e.opcRequestId ?: '(none)'}"
                return
            }
            if( e.statusCode == 409 ) {
                final observed = getJob(jobId)
                if( observed && OciCancellationManager.confirmedTerminal(observed.lifecycleState) ) return
            }
            throw e
        }
    }

    @Override
    @CompileDynamic
    Map inspect(String kind, String id) {
        // Only documented read operations and selected non-secret fields are returned.
        switch(kind) {
            case 'pool':
                def x=retry.execute('GetBatchJobPool', { client.getBatchJobPool(GetBatchJobPoolRequest.builder().batchJobPoolId(id).build()) } as OciCallable).batchJobPool
                return [state:state(x.lifecycleState),contextId:x.batchContextId]
            case 'context':
                def x=retry.execute('GetBatchContext', { client.getBatchContext(GetBatchContextRequest.builder().batchContextId(id).build()) } as OciCallable).batchContext
                return [state:state(x.lifecycleState)]
            case 'profile':
                def x=retry.execute('GetBatchTaskProfile', { client.getBatchTaskProfile(GetBatchTaskProfileRequest.builder().batchTaskProfileId(id).build()) } as OciCallable).batchTaskProfile
                def info=x.extendedInformation
                String architecture='unknown'; int gpus=0
                if( info instanceof com.oracle.bmc.batch.model.CpuArchitectureTaskProfileExtendedInformation ) {
                    def a=info.architecture.toString().toLowerCase()
                    architecture=a.contains('arm') ? 'arm64' : (a.contains('x86') || a.contains('amd')) ? 'amd64' : 'unknown'
                }
                else if( info instanceof com.oracle.bmc.batch.model.CpuShapeTaskProfileExtendedInformation || info instanceof com.oracle.bmc.batch.model.GpuShapeTaskProfileExtendedInformation ) {
                    String shape=info.shapeName
                    if( shape ==~ /VM\.Standard\.A[124]\.Flex/ ) architecture='arm64'
                    else if( shape ==~ /VM\.Standard(?:\.E[456]|3)\.Flex/ ) architecture='amd64'
                    else if( shape in ['VM.GPU.A10.1','VM.GPU.A10.2'] ) { architecture='amd64';gpus=shape.endsWith('.2')?2:1 }
                }
                return [state:state(x.lifecycleState),ocpus:x.minOcpus,memory:x.minMemoryInGBs,disk:x.minDiskSizeInGBs,architecture:architecture,gpus:gpus]
            case 'environment':
                def x=retry.execute('GetBatchTaskEnvironment', { client.getBatchTaskEnvironment(GetBatchTaskEnvironmentRequest.builder().batchTaskEnvironmentId(id).build()) } as OciCallable).batchTaskEnvironment
                return [state:state(x.lifecycleState),image:x.imageUrl,uid:x.securityContext?.runAsUser,
                        mounts:(x.volumes ?: []).collect { it instanceof com.oracle.bmc.batch.model.NfsVolume ? it.localMountDirectoryPath : '/' }]
            default: throw new IllegalArgumentException('Unsupported OCI inspection kind')
        }
    }

    @Override
    void close() {
        client.close()
    }

    private static List<EnvironmentVariable> environment(Map<String,String> values) {
        final result = new ArrayList<EnvironmentVariable>()
        for( Map.Entry<String,String> entry : values ?: Collections.<String,String>emptyMap() ) {
            result.add(EnvironmentVariable.builder().name(entry.key).value(entry.value).build())
        }
        return result
    }

    private static String state(Object value) {
        value == null ? 'UNKNOWN' : value.toString()
    }
}
