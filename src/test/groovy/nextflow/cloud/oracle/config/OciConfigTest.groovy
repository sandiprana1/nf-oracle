/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.config

import spock.lang.Specification
import spock.lang.Unroll

class OciConfigTest extends Specification {

    def 'should apply safe defaults and environment overrides'() {
        when:
        def config = new OciConfig([:], [OCI_REGION:'us-phoenix-1', OCI_CONFIG_PROFILE:'DEV'])

        then:
        config.region == 'us-phoenix-1'
        config.auth.type == OciAuthType.CONFIG
        config.auth.profile == 'DEV'
        config.auth.configFile == '~/.oci/config'
        config.batch.agentPath == '/opt/nextflow/bin/nxf-oci-agent'
        config.batch.dnsServer == null
        config.batch.fleetAssignmentPolicy == OciFleetAssignmentPolicyMode.OCI_DEFAULT
        config.batch.flexFitThreshold == null
        config.batch.telemetryEnabled
        config.batch.telemetryIntervalSeconds == 10
        config.batch.telemetryCheckpointSeconds == 60
        config.objectStorage.maxConnections == 16
        config.objectStorage.maxTransferAttempts == 5
        config.objectStorage.transferTimeout.toMinutes() == 30
        config.objectStorage.multipartThreshold.toMega() == 128
        config.objectStorage.multipartPartSize.toMega() == 64
    }

    def 'should configure local scratch without changing legacy shared defaults'() {
        expect:
        new OciBatchConfig([:]).scratchBackend == 'shared'
        new OciBatchConfig([:]).localScratchReserveGb == 5
        new OciBatchConfig([scratchBackend:'local',localScratchMinFreeGb:200]).localScratchMinFreeGb == 200
        when:
        new OciBatchConfig([scratchBackend:'tmpfs'])
        then:
        thrown(IllegalArgumentException)
        when:
        new OciBatchConfig([localScratchReserveGb:-1])
        then:
        thrown(IllegalArgumentException)
    }

    def 'should configure an explicit Batch agent DNS resolver'() {
        when:
        def config = new OciBatchConfig([dnsServer:' 169.254.169.254:53 '])

        then:
        config.dnsServer == '169.254.169.254:53'
    }

    def 'should configure optional bounded task telemetry'() {
        when:
        def config = new OciBatchConfig([telemetryEnabled:false, telemetryIntervalSeconds:5, telemetryCheckpointSeconds:120])
        then:
        !config.telemetryEnabled
        config.telemetryIntervalSeconds == 5
        config.telemetryCheckpointSeconds == 120
    }

    @Unroll
    def 'should reject invalid task telemetry #VALUE'() {
        when:
        new OciBatchConfig(VALUE)
        then:
        thrown(IllegalArgumentException)
        where:
        VALUE << [[telemetryEnabled:'false'], [telemetryIntervalSeconds:0], [telemetryIntervalSeconds:61],
                  [telemetryCheckpointSeconds:59], [telemetryCheckpointSeconds:3601]]
    }

    @Unroll
    def 'should parse Batch fleet assignment policy #VALUE'() {
        when:
        def config = new OciBatchConfig([
            fleetAssignmentPolicy:VALUE,
            flexFitThreshold:THRESHOLD
        ])

        then:
        config.fleetAssignmentPolicy == EXPECTED
        config.flexFitThreshold == THRESHOLD

        where:
        VALUE         | THRESHOLD | EXPECTED
        'oci-default' | null      | OciFleetAssignmentPolicyMode.OCI_DEFAULT
        'best-fit'    | null      | OciFleetAssignmentPolicyMode.BEST_FIT
        'BEST_FIT'    | null      | OciFleetAssignmentPolicyMode.BEST_FIT
        'flex-fit'    | 1.5f      | OciFleetAssignmentPolicyMode.FLEX_FIT
    }

    @Unroll
    def 'should parse authentication type #VALUE'() {
        expect:
        OciAuthType.parse(VALUE) == EXPECTED

        where:
        VALUE                  | EXPECTED
        'config'               | OciAuthType.CONFIG
        'instance-principal'   | OciAuthType.INSTANCE_PRINCIPAL
        'instance_principal'   | OciAuthType.INSTANCE_PRINCIPAL
        'resource-principal'   | OciAuthType.RESOURCE_PRINCIPAL
    }

    def 'should reject invalid settings'() {
        when:
        new OciAuthConfig([type:'password'], [:])
        then:
        thrown(IllegalArgumentException)

        when:
        new OciObjectStorageConfig([maxConnections:0])
        then:
        thrown(IllegalArgumentException)

        when:
        new OciObjectStorageConfig([multipartPartSize:'9 MB'])
        then:
        thrown(IllegalArgumentException)

        when:
        new OciObjectStorageConfig([transferTimeout:'500 ms'])
        then:
        thrown(IllegalArgumentException)

        when:
        new OciBatchConfig([submitRateLimit:'unbounded'])
        then:
        thrown(IllegalArgumentException)

        when:
        new OciBatchConfig([fleetAssignmentPolicy:'smallest'])
        then:
        thrown(IllegalArgumentException)

        when:
        new OciBatchConfig([fleetAssignmentPolicy:'best-fit', flexFitThreshold:1.5])
        then:
        thrown(IllegalArgumentException)

        when:
        new OciBatchConfig([fleetAssignmentPolicy:'flex-fit', flexFitThreshold:0])
        then:
        thrown(IllegalArgumentException)
    }

    def 'should validate required batch resources and implemented image mode'() {
        when:
        new OciBatchConfig([:]).validateForExecution()
        then:
        def error = thrown(IllegalArgumentException)
        error.message.contains('compartmentId')
        error.message.contains('jobPoolId')

        when:
        new OciBatchConfig([
            compartmentId:'compartment', jobPoolId:'pool', taskProfileId:'profile',
            taskEnvironmentId:'environment', imageMode:'mirror'
        ]).validateForExecution()
        then:
        def modeError = thrown(IllegalArgumentException)
        modeError.message.contains('not implemented')
    }

    def 'should not expose credentials through configuration strings'() {
        given:
        def marker = 'PRIVATE-KEY-MATERIAL'
        def config = new OciConfig([
            region:'us-ashburn-1',
            auth:[configFile:'/secure/config', profile:'PRIVATE']
        ], [OCI_SECURITY_TOKEN:marker])

        expect:
        !config.toString().contains(marker)
        !config.auth.toString().contains(marker)
    }
}
