/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.batch

import java.nio.file.Files

import nextflow.Session
import nextflow.cloud.oracle.config.OciConfig
import nextflow.cloud.oracle.config.OciFleetAssignmentPolicyMode
import nextflow.cloud.oracle.nio.FakeOciObjectStorageClient
import nextflow.cloud.oracle.nio.OciFileSystemProvider
import nextflow.cloud.oracle.nio.OciPath
import nextflow.cloud.oracle.staging.OciBootstrap
import nextflow.cloud.oracle.staging.OciTaskManifest
import nextflow.exception.ProcessSubmitException
import nextflow.processor.TaskConfig
import nextflow.processor.TaskRun
import nextflow.processor.TaskStatus
import spock.lang.Specification

class OciBatchTaskHandlerTest extends Specification {

    def storage = new FakeOciObjectStorageClient()
    def provider = new OciFileSystemProvider()
    def fs
    OciPath workDir

    def setup() {
        OciFileSystemProvider.setClientFactoryForTests { uri, env -> storage }
        fs = provider.newFileSystem(URI.create('oci://bucket/'), [:])
        workDir = (OciPath)provider.getPath(URI.create('oci://bucket/work/ab/cd'))
    }

    def cleanup() {
        fs?.close()
        OciFileSystemProvider.resetClientFactoryForTests()
    }

    def 'should release pre-acquired admission when launcher validation fails before submission'() {
        given:
        def task = Mock(TaskRun) { getConfig() >> new TaskConfig([cpus:2,memory:'4 GB']) }
        def admission = Mock(OciAdmissionClient)
        def validator = Mock(OciRuntimeValidator)
        def executor = Mock(OciBatchExecutor) {
            getOciConfig() >> config()
            getAdmission() >> admission
            getRuntimeValidator() >> validator
            getProfileResolver() >> Mock(OciTaskProfileResolver)
            getEnvironmentResolver() >> Mock(OciTaskEnvironmentResolver)
            getImageResolver() >> Mock(OciStrictImageResolver)
        }
        def handler = new OciBatchTaskHandler()
        handler.task=task
        handler.@executor=executor
        handler.@attemptId='attempt-1'
        handler.@admitted=true
        when:
        handler.prepareLauncher()
        then:
        1 * validator.validate(_,_,_,_,_,_) >> { throw new IllegalArgumentException('deleted pool') }
        1 * admission.event('attempt-1','terminal',null)
        thrown(IllegalArgumentException)
    }

    def 'should build a complete idempotent Batch request without credentials'() {
        given:
        def config = config()
        def runId = UUID.fromString('00000000-0000-0000-0000-000000000001')
        def task = Mock(TaskRun) {
            getWorkDir() >> workDir
            getContainer() >> 'iad.ocir.io/namespace/repository:tag'
            getHashLog() >> 'ab/cd'
            lazyName() >> 'HELLO (1)'
            getConfig() >> new TaskConfig([cpus:2, memory:'4 GB'])
        }
        def executor = Mock(OciBatchExecutor) {
            getOciConfig() >> config
            getImageResolver() >> new OciStrictImageResolver()
            getProfileResolver() >> Mock(OciTaskProfileResolver) { resolve(task) >> 'ocid1.profile' }
            getEnvironmentResolver() >> Mock(OciTaskEnvironmentResolver) { resolve(task) >> 'ocid1.environment' }
            getSession() >> Mock(Session) { getUniqueId() >> runId }
        }
        def handler = new OciBatchTaskHandler()
        handler.task = task
        handler.@executor = executor
        handler.@attemptId = '2-current'
        handler.@retryToken = 'stable-retry-token'

        when:
        def request = handler.newSubmitRequest()

        then:
        request.compartmentId == 'ocid1.compartment'
        request.jobPoolId == 'ocid1.pool'
        request.taskProfileId == 'ocid1.profile'
        request.taskEnvironmentId == 'ocid1.environment'
        request.fleetAssignmentPolicy == OciFleetAssignmentPolicyMode.BEST_FIT
        request.flexFitThreshold == null
        request.command == ['/opt/nextflow/bin/nxf-oci-agent']
        request.arguments == ['run', '--manifest', 'oci://bucket/work/ab/cd/attempts/2-current/task.json']
        request.retryToken == 'stable-retry-token'
        request.tags['nextflow-run-id'] == runId.toString()
        request.tags['nextflow-task-hash'] == 'ab/cd'
        request.tags['nextflow-attempt-id'] == '2-current'
        request.environment.OCI_RESOURCE_PRINCIPAL_REGION == 'us-ashburn-1'
        request.environment.NXF_OCI_REGION == 'us-ashburn-1'
        request.environment.NXF_OCI_SCRATCH_BACKEND == 'shared'
        request.environment.NXF_OCI_SCRATCH_RESERVE_BYTES == '5368709120'
        request.environment.NXF_OCI_SCRATCH_MIN_FREE_BYTES == '0'
        request.environment.NXF_OCI_DNS_SERVER == '169.254.169.254:53'
        request.environment.OCI_CUSTOM_CLIENT_TIMEOUT == '1800'
        request.environment.keySet().containsAll([
            'NXF_OCI_AGENT_TRANSFERS', 'NXF_OCI_AGENT_MAX_ATTEMPTS',
            'NXF_OCI_AGENT_MULTIPART_THRESHOLD', 'NXF_OCI_AGENT_PART_SIZE'
        ])
        !request.toString().contains('PRIVATE KEY')
    }

    def 'should release admission when strict image validation prevents submission'() {
        given:
        def fixture = submissionHandler('community.wave.seqera.io/library/gawk:example')

        when:
        fixture.handler.submit()

        then:
        def error = thrown(ProcessSubmitException)
        error.message.contains('strict mode')
        0 * fixture.client.submit(_)
        1 * fixture.admission.event('attempt', 'terminal', null)
        0 * fixture.admission.event(_, 'uncertain', _)
    }

    def 'should release admission when a task manifest was not prepared'() {
        given:
        def fixture = submissionHandler()
        fixture.handler.@manifest = null

        when:
        fixture.handler.submit()

        then:
        thrown(ProcessSubmitException)
        0 * fixture.client.submit(_)
        1 * fixture.admission.event('attempt', 'terminal', null)
    }

    def 'should retain admission when a submit response is lost'() {
        given:
        def fixture = submissionHandler()

        when:
        fixture.handler.submit()

        then:
        thrown(ProcessSubmitException)
        1 * fixture.client.submit(_) >> { throw new IOException('submit response lost') }
        1 * fixture.admission.event('attempt', 'uncertain', null)
        0 * fixture.admission.event(_, 'terminal', _)
    }

    def 'should retain admission when the submit response lacks a job identity'() {
        given:
        def fixture = submissionHandler()

        when:
        fixture.handler.submit()

        then:
        thrown(ProcessSubmitException)
        1 * fixture.client.submit(_) >> new OciBatchSubmission(null, 'request-1')
        1 * fixture.admission.event('attempt', 'uncertain', null)
        0 * fixture.admission.event(_, 'terminal', _)
    }

    def 'should keep a known job when admission acknowledgement fails'() {
        given:
        def fixture = submissionHandler()

        when:
        fixture.handler.submit()

        then:
        1 * fixture.client.submit(_) >> new OciBatchSubmission('ocid1.batchjob.test', 'request-1')
        1 * fixture.admission.event('attempt', 'submitted', 'ocid1.batchjob.test') >> {
            throw new IOException('coordinator unavailable')
        }
        0 * fixture.admission.event(_, 'terminal', _)
        fixture.handler.status == TaskStatus.SUBMITTED
    }

    def 'should require valid attempt completion after Batch success'() {
        given:
        def fixture = completionHandler('SUCCEEDED')
        Files.writeString(workDir.resolve('attempts/attempt/complete.json'), completionJson())

        expect:
        fixture.handler.checkIfCompleted()
        fixture.task.exitStatus == 0
        fixture.task.error == null
        fixture.handler.status == TaskStatus.COMPLETED
    }

    def 'should preserve non-zero process exit from completion'() {
        given:
        def fixture = completionHandler('FAILED')
        Files.writeString(workDir.resolve('attempts/attempt/complete.json'), completionJson(
            processExitCode:23, failureType:'PROCESS_FAILED'))

        expect:
        fixture.handler.checkIfCompleted()
        fixture.task.exitStatus == 23
        fixture.task.error.message.contains('PROCESS_FAILED')
    }

    def 'should reject stale completion from a previous run'() {
        given:
        def fixture = completionHandler('SUCCEEDED', '1 ms')
        fixture.handler.@completionWaitStarted = System.currentTimeMillis()-100
        Files.writeString(workDir.resolve('attempts/attempt/complete.json'), completionJson(runId:'old-run'))

        expect:
        fixture.handler.checkIfCompleted()
        fixture.task.exitStatus == Integer.MAX_VALUE
        fixture.task.error.message.contains('Invalid OCI task completion')
    }

    def 'should fail bounded completion wait and infrastructure failure'() {
        given:
        def missing = completionHandler('SUCCEEDED', '1 ms')
        missing.handler.@completionWaitStarted = System.currentTimeMillis()-100

        expect:
        missing.handler.checkIfCompleted()
        missing.task.error.message.contains('completion manifest was not published')

        when:
        def failed = completionHandler('FAILED')
        failed.client.task = new OciBatchTaskStatus('nextflow-task', 'FAILED', 'image pull failed', ['host unavailable'], 'req')

        then:
        failed.handler.checkIfCompleted()
        failed.task.error.message.contains('INFRASTRUCTURE_FAILED')
        failed.task.error.message.contains('image pull failed')
    }

    def 'should make cancellation idempotent through the executor'() {
        given:
        def client = new FakeOciBatchClient()
        def executor = Mock(OciBatchExecutor) {
            shouldCancelJob('job-1') >> true
        }
        def handler = new OciBatchTaskHandler()
        handler.@executor = executor
        handler.@client = client
        handler.@jobId = 'job-1'

        when:
        handler.kill()
        handler.kill()

        then:
        client.canceled == ['job-1']
    }

    private Map submissionHandler(String image='iad.ocir.io/namespace/repository:tag') {
        def admission = Mock(OciAdmissionClient)
        def client = Mock(OciBatchClient)
        def task = Mock(TaskRun) {
            getContainer() >> image
            getWorkDir() >> workDir
            getHashLog() >> 'ab/cd'
            lazyName() >> 'HELLO (1)'
            getConfig() >> new TaskConfig([cpus:2, memory:'4 GB'])
        }
        def executor = Mock(OciBatchExecutor) {
            getAdmission() >> admission
            getOciConfig() >> config()
            getImageResolver() >> new OciStrictImageResolver()
            getProfileResolver() >> Mock(OciTaskProfileResolver) { resolve(task) >> 'ocid1.profile' }
            getEnvironmentResolver() >> Mock(OciTaskEnvironmentResolver) { resolve(task) >> 'ocid1.environment' }
            getSession() >> Mock(Session) { getUniqueId() >> UUID.fromString('00000000-0000-0000-0000-000000000001') }
        }
        def manifest = new OciTaskManifest(
            1, 'run-1', 'ab/cd', 'attempt', workDir.toUri().toString(),
            workDir.resolve('attempts/attempt/complete.json').toUri().toString(),
            new OciBootstrap(workDir.resolve('bootstrap.tar.gz').toUri().toString(), 1, 'sha256:a'), [], ['*.txt'])
        def handler = new OciBatchTaskHandler()
        handler.task = task
        handler.@executor = executor
        handler.@client = client
        handler.@manifest = manifest
        handler.@attemptId = 'attempt'
        handler.@admitted = true
        return [handler:handler, admission:admission, client:client]
    }

    private Map completionHandler(String state, String timeout='2 min') {
        def task = new TaskRun()
        def client = new FakeOciBatchClient(
            job:new OciBatchJobStatus('job-1', state, null, 'req-job'),
            task:new OciBatchTaskStatus('nextflow-task', state, null, [], 'req-task'))
        def executor = Mock(OciBatchExecutor) { getOciConfig() >> config(timeout) }
        def manifest = new OciTaskManifest(
            1, 'run-1', 'ab/cd', 'attempt', workDir.toUri().toString(),
            workDir.resolve('attempts/attempt/complete.json').toUri().toString(),
            new OciBootstrap(workDir.resolve('bootstrap.tar.gz').toUri().toString(), 1, 'sha256:a'),
            [], ['*.txt'])
        def handler = new OciBatchTaskHandler()
        handler.task = task
        handler.status = TaskStatus.RUNNING
        handler.@executor = executor
        handler.@client = client
        handler.@manifest = manifest
        handler.@jobId = 'job-1'
        handler.@taskName = 'nextflow-task'
        handler.@outputFile = workDir.resolve(TaskRun.CMD_OUTFILE)
        handler.@errorFile = workDir.resolve(TaskRun.CMD_ERRFILE)
        handler.@completionFile = workDir.resolve('attempts/attempt/complete.json')
        return [handler:handler, task:task, client:client]
    }

    private static OciConfig config(String completionTimeout='2 min') {
        new OciConfig([
            region:'us-ashburn-1',
            objectStorage:[maxConnections:8, maxTransferAttempts:4],
            batch:[
                compartmentId:'ocid1.compartment', jobPoolId:'ocid1.pool',
                taskProfileId:'ocid1.profile', taskEnvironmentId:'ocid1.environment',
                fleetAssignmentPolicy:'best-fit',
                dnsServer:'169.254.169.254:53',
                completionTimeout:completionTimeout
            ]
        ], [:])
    }

    private static String completionJson(Map overrides=[:]) {
        groovy.json.JsonOutput.toJson([
            schemaVersion:1, runId:'run-1', taskHash:'ab/cd', attemptId:'attempt',
            processExitCode:0, stagingStatus:'COMPLETE', outputs:[]
        ] + overrides)
    }
}
