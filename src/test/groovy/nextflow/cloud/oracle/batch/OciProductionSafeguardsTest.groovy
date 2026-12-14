/* Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0. */
package nextflow.cloud.oracle.batch

import spock.lang.Specification
import java.nio.file.Files
import nextflow.cloud.oracle.config.OciBatchConfig

class OciProductionSafeguardsTest extends Specification {
    def 'remote validation checks real minima, image, identity and scratch without mutating resources'() {
        given:
        def records=[pool:[state:'ACTIVE',contextId:'context'],context:[state:'ACTIVE'],
            profile:[state:'ACTIVE',ocpus:2,memory:16,disk:100,architecture:'amd64',gpus:0],
            environment:[state:'ACTIVE',image:'iad.ocir.io/ns/repo@sha256:abc',uid:1000,mounts:[]]]
        def inspector=Mock(OciRuntimeInspector)
        def validator=new OciRuntimeValidator(inspector)
        when:
        validator.validate('pool','profile','environment','iad.ocir.io/ns/repo@sha256:abc',new OciResourceRequirements(2,16,100,'amd64',0),'local')
        validator.validate('pool','profile','environment','iad.ocir.io/ns/repo@sha256:abc',new OciResourceRequirements(2,16,100,'amd64',0),'local')
        then:
        1 * inspector.inspect('pool','pool') >> records.pool
        1 * inspector.inspect('context','context') >> records.context
        1 * inspector.inspect('profile','profile') >> records.profile
        1 * inspector.inspect('environment','environment') >> records.environment
        when:
        validator.validate('pool','profile','environment','different',new OciResourceRequirements(2,16,100,'amd64',0),'local')
        then: thrown(IllegalArgumentException)
        when:
        validator.validate('pool','profile','environment','iad.ocir.io/ns/repo@sha256:abc',new OciResourceRequirements(4,16,100,'amd64',0),'local')
        then: thrown(IllegalArgumentException)
    }

    def 'journal preserves ambiguous identity and never reuses an earlier job for a new attempt'() {
        given:
        def path=Files.createTempFile('oci-journal-', '.json'); Files.delete(path)
        def journal=new OciSubmissionJournal(path,'session','hash')
        when:
        journal.save('SUBMITTING','a1','token-1')
        then:
        new OciSubmissionJournal(path,'session','hash').snapshot().state=='SUBMITTING'
        when:
        journal.save('SUBMITTED','a1','token-1','job-1')
        journal.save('TERMINAL','a1','token-1','job-1')
        journal.save('SUBMITTING','a2','token-2')
        then:
        !journal.snapshot().job_id
        journal.snapshot().retry_token=='token-2'
        when:
        new OciSubmissionJournal(path,'different-session','hash')
        then: thrown(IllegalArgumentException)
        cleanup: Files.deleteIfExists(path)
    }

    def 'only observed remote terminal state releases cancellation ownership'() {
        given:
        def client=new FakeOciBatchClient(job:new OciBatchJobStatus('job','IN_PROGRESS',null,null))
        def observed=new java.util.concurrent.atomic.AtomicBoolean()
        def uncertain=new java.util.concurrent.atomic.AtomicBoolean()
        def manager=new OciCancellationManager(client,20)
        when:
        manager.cancel('job',{ observed.set(true); null },{ uncertain.set(true); null })
        manager.close()
        then:
        !observed.get()
        uncertain.get()
        !client.canceled.empty
        !OciCancellationManager.confirmedTerminal('UNKNOWN_ENUM_VALUE')
        !OciCancellationManager.confirmedTerminal('NEEDS_ATTENTION')
    }

    def 'infrastructure retry hints do not invent application exit codes'() {
        expect:
        OciTaskException.infrastructure('job','FailedScheduling There is not enough fleet capacity').retryable
        !OciTaskException.infrastructure('job','image pull failed: permission denied').retryable
        !OciTaskException.infrastructure('job','unknown provider failure').retryable
        OciTaskException.infrastructure('job','FailedScheduling').reasonCode=='CAPACITY_UNAVAILABLE'
    }

    def 'runtime policies reject ambiguous booleans and unbounded durations'() {
        when: new OciBatchConfig([enforceTaskTime:'true'])
        then: thrown(IllegalArgumentException)
        when: new OciBatchConfig([cancellationTimeout:'0 sec'])
        then: thrown(IllegalArgumentException)
        expect:
        new OciBatchConfig([:]).validateRemoteResources
        new OciBatchConfig([:]).submissionJournal
        !new OciBatchConfig([:]).enforceTaskTime
    }
}
