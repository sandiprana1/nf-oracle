/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.batch

import com.oracle.bmc.batch.BatchComputing
import com.oracle.bmc.batch.model.BatchJob
import com.oracle.bmc.batch.model.BestFitFleetAssignmentPolicy
import com.oracle.bmc.batch.model.CreateComputeTaskDetails
import com.oracle.bmc.batch.model.FlexFitFleetAssignmentPolicy
import com.oracle.bmc.batch.requests.CreateBatchJobRequest
import com.oracle.bmc.batch.responses.CreateBatchJobResponse
import nextflow.cloud.oracle.util.OciRetryPolicy
import nextflow.cloud.oracle.config.OciFleetAssignmentPolicyMode
import spock.lang.Specification

class OciSdkBatchClientTest extends Specification {

    def 'should translate the internal request into current OCI SDK models'() {
        given:
        CreateBatchJobRequest captured
        def sdk = Mock(BatchComputing)
        def client = new OciSdkBatchClient(sdk, new OciRetryPolicy(1))
        def description = 'd' * 300
        def request = new OciBatchJobRequest(
            'compartment', 'pool', 'profile', 'environment', 'display', description, 'task-1',
            ['/opt/nextflow/bin/nxf-oci-agent'], ['run','--manifest','oci://bucket/task.json'],
            [NXF_DEBUG:'1'], [plugin:'nf-oracle'], OciFleetAssignmentPolicyMode.BEST_FIT, null, 'retry-token')

        when:
        def result = client.submit(request)

        then:
        1 * sdk.createBatchJob(_ as CreateBatchJobRequest) >> { CreateBatchJobRequest value ->
            captured = value
            CreateBatchJobResponse.builder()
                .__httpStatusCode__(202)
                .opcRequestId('request-id')
                .batchJob(BatchJob.builder().id('ocid1.batchjob.test').build())
                .build()
        }
        result.jobId == 'ocid1.batchjob.test'
        result.requestId == 'request-id'

        and:
        captured.opcRetryToken == 'retry-token'
        captured.createBatchJobDetails.compartmentId == 'compartment'
        captured.createBatchJobDetails.batchJobPoolId == 'pool'
        captured.createBatchJobDetails.description == 'd' * 255
        captured.createBatchJobDetails.freeformTags == [plugin:'nf-oracle']
        captured.createBatchJobDetails.tasks.size() == 1
        def task = captured.createBatchJobDetails.tasks[0] as CreateComputeTaskDetails
        task.name == 'task-1'
        task.description == 'd' * 255
        task.batchTaskProfileId == 'profile'
        task.batchTaskEnvironmentId == 'environment'
        task.command == ['/opt/nextflow/bin/nxf-oci-agent']
        task.arguments == ['run','--manifest','oci://bucket/task.json']
        task.environmentVariables*.name == ['NXF_DEBUG']
        task.environmentVariables*.value == ['1']
        task.fleetAssignmentPolicy instanceof BestFitFleetAssignmentPolicy
    }

    def 'should translate Flex-fit threshold into the OCI SDK model'() {
        given:
        CreateBatchJobRequest captured
        def sdk = Mock(BatchComputing)
        def client = new OciSdkBatchClient(sdk, new OciRetryPolicy(1))
        def request = new OciBatchJobRequest(
            'compartment', 'pool', 'profile', 'environment', 'display', 'description', 'task-1',
            ['/agent'], ['run'], [:], [:], OciFleetAssignmentPolicyMode.FLEX_FIT, 1.5f, 'retry-token')

        when:
        client.submit(request)

        then:
        1 * sdk.createBatchJob(_ as CreateBatchJobRequest) >> { CreateBatchJobRequest value ->
            captured = value
            CreateBatchJobResponse.builder()
                .__httpStatusCode__(202)
                .batchJob(BatchJob.builder().id('ocid1.batchjob.test').build())
                .build()
        }
        def task = captured.createBatchJobDetails.tasks[0] as CreateComputeTaskDetails
        task.fleetAssignmentPolicy instanceof FlexFitFleetAssignmentPolicy
        (task.fleetAssignmentPolicy as FlexFitFleetAssignmentPolicy).threshold == 1.5f
    }

    def 'should omit the fleet assignment policy in OCI-default mode'() {
        given:
        CreateBatchJobRequest captured
        def sdk = Mock(BatchComputing)
        def client = new OciSdkBatchClient(sdk, new OciRetryPolicy(1))
        def request = new OciBatchJobRequest(
            'compartment', 'pool', 'profile', 'environment', 'display', 'description', 'task-1',
            ['/agent'], ['run'], [:], [:], OciFleetAssignmentPolicyMode.OCI_DEFAULT, null, 'retry-token')

        when:
        client.submit(request)

        then:
        1 * sdk.createBatchJob(_ as CreateBatchJobRequest) >> { CreateBatchJobRequest value ->
            captured = value
            CreateBatchJobResponse.builder()
                .__httpStatusCode__(202)
                .batchJob(BatchJob.builder().id('ocid1.batchjob.test').build())
                .build()
        }
        (captured.createBatchJobDetails.tasks[0] as CreateComputeTaskDetails).fleetAssignmentPolicy == null
    }
}
