/* Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0. */
package nextflow.cloud.oracle.batch

import spock.lang.Specification
import com.oracle.bmc.batch.BatchComputing
import com.oracle.bmc.batch.model.*
import com.oracle.bmc.batch.responses.*
import nextflow.cloud.oracle.util.OciRetryPolicy

class OciRuntimeInspectionTest extends Specification {
    def 'SDK inspection reads actual profile and environment fields'() {
        given:
        def sdk=Mock(BatchComputing)
        def client=new OciSdkBatchClient(sdk,new OciRetryPolicy(1))
        when:
        def profile=client.inspect('profile','profile')
        def env=client.inspect('environment','environment')
        then:
        1 * sdk.getBatchTaskProfile(_) >> GetBatchTaskProfileResponse.builder().batchTaskProfile(
            BatchTaskProfile.builder().minOcpus(2).minMemoryInGBs(16).minDiskSizeInGBs(100)
                .lifecycleState(BatchTaskProfile.LifecycleState.Active)
                .extendedInformation(CpuArchitectureTaskProfileExtendedInformation.builder()
                    .architecture(CpuArchitectureTaskProfileExtendedInformation.Architecture.GenericX86).build()).build()).build()
        1 * sdk.getBatchTaskEnvironment(_) >> GetBatchTaskEnvironmentResponse.builder().batchTaskEnvironment(
            BatchTaskEnvironment.builder().imageUrl('image').lifecycleState(BatchTaskEnvironment.LifecycleState.Active)
                .securityContext(SecurityContext.builder().runAsUser(1000).build())
                .volumes([NfsVolume.builder().localMountDirectoryPath('/tmp').build()]).build()).build()
        profile.architecture=='amd64'
        profile.ocpus==2
        profile.memory==16
        profile.disk==100
        env.uid==1000
        env.image=='image'
        env.mounts==['/tmp']
    }
}
