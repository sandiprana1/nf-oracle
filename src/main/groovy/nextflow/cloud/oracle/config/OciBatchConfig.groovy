/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.config

import groovy.transform.CompileStatic
import nextflow.config.spec.ConfigOption
import nextflow.config.spec.ConfigScope
import nextflow.script.dsl.Description
import nextflow.util.Duration
import nextflow.util.RateUnit

@CompileStatic
class OciBatchConfig implements ConfigScope {

    @ConfigOption final String compartmentId
    @ConfigOption final String jobPoolId
    @ConfigOption final String taskProfileId
    @ConfigOption final String taskEnvironmentId

    @ConfigOption
    @Description('Map of deterministic resource keys to pre-created Task Profile OCIDs.')
    final Map<String,String> taskProfiles

    @ConfigOption
    @Description('Map of container image names to pre-created Task Environment OCIDs.')
    final Map<String,String> taskEnvironments

    @ConfigOption final OciImagePreparationMode imageMode
    @ConfigOption
    @Description('OCI Batch fleet assignment policy: oci-default, best-fit, or flex-fit.')
    final OciFleetAssignmentPolicyMode fleetAssignmentPolicy
    @ConfigOption
    @Description('Optional positive Flex-fit threshold; valid only when fleetAssignmentPolicy is flex-fit.')
    final Float flexFitThreshold
    @ConfigOption
    @Description('Task scratch backend: shared (legacy default) or local worker disk; local requires an environment without a /tmp NFS mount and current agent images.')
    final String scratchBackend
    @ConfigOption
    @Description('Additional local startup headroom in GiB beyond known staged input bytes (default 5). Does not estimate intermediate/output working sets.')
    final int localScratchReserveGb
    @ConfigOption
    @Description('Absolute local free-space floor in GiB at startup (default 0). Uses the larger of this floor and staged inputs plus reserve.')
    final int localScratchMinFreeGb
    @ConfigOption final String agentPath
    @ConfigOption
    @Description('Optional IP address and port of the DNS resolver used by the task agent for OCI API calls.')
    final String dnsServer
    @ConfigOption final Duration pollInterval
    @ConfigOption final String submitRateLimit
    @ConfigOption final int maxApiAttempts
    @ConfigOption final int missingJobMaxAttempts
    @ConfigOption final Duration completionTimeout
    @ConfigOption final boolean validateRemoteResources
    @ConfigOption final boolean enforceTaskTime
    @ConfigOption final boolean submissionJournal
    @ConfigOption final Duration admissionTimeout
    @ConfigOption final Duration cancellationTimeout
    @ConfigOption final Duration stageTimeout
    @ConfigOption final int terminationGraceSeconds
    @ConfigOption final String admissionEndpoint
    @ConfigOption final String admissionTokenFile
    @ConfigOption
    @Description('Collect best-effort non-root task telemetry in the task agent (default: true; requires telemetry-capable images).')
    final boolean telemetryEnabled
    @ConfigOption
    @Description('Task telemetry sample interval in seconds, 1–60 (default: 10).')
    final int telemetryIntervalSeconds
    @ConfigOption
    @Description('Best-effort telemetry checkpoint interval in seconds, 60–3600 (default: 60).')
    final int telemetryCheckpointSeconds

    OciBatchConfig() {}

    OciBatchConfig(Map opts) {
        compartmentId = string(opts.compartmentId)
        jobPoolId = string(opts.jobPoolId)
        taskProfileId = string(opts.taskProfileId)
        taskEnvironmentId = string(opts.taskEnvironmentId)
        taskProfiles = immutableStringMap(opts.taskProfiles)
        taskEnvironments = immutableStringMap(opts.taskEnvironments)
        imageMode = OciImagePreparationMode.parse(opts.imageMode)
        fleetAssignmentPolicy = OciFleetAssignmentPolicyMode.parse(opts.fleetAssignmentPolicy)
        flexFitThreshold = optionalPositiveFloat(opts.flexFitThreshold, 'oci.batch.flexFitThreshold')
        if( flexFitThreshold != null && fleetAssignmentPolicy != OciFleetAssignmentPolicyMode.FLEX_FIT )
            throw new IllegalArgumentException("Config option 'oci.batch.flexFitThreshold' is valid only when fleetAssignmentPolicy='flex-fit'")
        scratchBackend = string(opts.scratchBackend) ?: 'shared'
        localScratchReserveGb = opts.localScratchReserveGb != null ? opts.localScratchReserveGb as int : 5
        localScratchMinFreeGb = opts.localScratchMinFreeGb != null ? opts.localScratchMinFreeGb as int : 0
        if( !(scratchBackend in ['local','shared']) || localScratchReserveGb < 0 || localScratchReserveGb > 1000 || localScratchMinFreeGb < 0 || localScratchMinFreeGb > 1000 )
            throw new IllegalArgumentException('Scratch backend must be local/shared; reserve and minimum free must be 0–1000 GiB')
        agentPath = string(opts.agentPath) ?: '/opt/nextflow/bin/nxf-oci-agent'
        dnsServer = string(opts.dnsServer)
        pollInterval = opts.pollInterval ? opts.pollInterval as Duration : Duration.of('10 sec')
        submitRateLimit = string(opts.submitRateLimit) ?: '20/sec'
        RateUnit.of(submitRateLimit)
        maxApiAttempts = positive(opts.maxApiAttempts, 5, 'oci.batch.maxApiAttempts')
        missingJobMaxAttempts = positive(opts.missingJobMaxAttempts, 6, 'oci.batch.missingJobMaxAttempts')
        completionTimeout = opts.completionTimeout ? opts.completionTimeout as Duration : Duration.of('2 min')
        validateRemoteResources = booleanOption(opts,'validateRemoteResources',true)
        enforceTaskTime = booleanOption(opts,'enforceTaskTime',false)
        submissionJournal = booleanOption(opts,'submissionJournal',true)
        admissionTimeout = opts.admissionTimeout ? opts.admissionTimeout as Duration : Duration.of('1 h')
        cancellationTimeout = opts.cancellationTimeout ? opts.cancellationTimeout as Duration : Duration.of('2 min')
        stageTimeout = opts.stageTimeout ? opts.stageTimeout as Duration : Duration.of('2 h')
        terminationGraceSeconds = positive(opts.terminationGraceSeconds,10,'oci.batch.terminationGraceSeconds')
        if( terminationGraceSeconds > 300 || [pollInterval,completionTimeout,admissionTimeout,cancellationTimeout,stageTimeout].any { it.toMillis() <= 0 } )
            throw new IllegalArgumentException('OCI deadlines must be positive; termination grace must be 1–300 seconds')
        admissionEndpoint = string(opts.admissionEndpoint)
        admissionTokenFile = string(opts.admissionTokenFile)
        if( opts.telemetryEnabled != null && !(opts.telemetryEnabled instanceof Boolean) )
            throw new IllegalArgumentException('oci.batch.telemetryEnabled must be a boolean')
        telemetryEnabled = opts.telemetryEnabled != null ? (boolean)opts.telemetryEnabled : true
        telemetryIntervalSeconds = positive(opts.telemetryIntervalSeconds, 10, 'oci.batch.telemetryIntervalSeconds')
        telemetryCheckpointSeconds = positive(opts.telemetryCheckpointSeconds, 60, 'oci.batch.telemetryCheckpointSeconds')
        if( telemetryIntervalSeconds > 60 || telemetryCheckpointSeconds < 60 || telemetryCheckpointSeconds > 3600 )
            throw new IllegalArgumentException('Telemetry sample interval must be 1–60 seconds and checkpoint interval 60–3600 seconds')
        if( !!admissionEndpoint != !!admissionTokenFile )
            throw new IllegalArgumentException('admissionEndpoint and admissionTokenFile must be configured together')
    }

    void validateForExecution() {
        final missing = new ArrayList<String>()
        if( !compartmentId ) missing.add('oci.batch.compartmentId')
        if( !jobPoolId ) missing.add('oci.batch.jobPoolId')
        if( !taskProfileId && taskProfiles.isEmpty() ) missing.add('oci.batch.taskProfileId or oci.batch.taskProfiles')
        if( !taskEnvironmentId && taskEnvironments.isEmpty() ) missing.add('oci.batch.taskEnvironmentId or oci.batch.taskEnvironments')
        if( missing )
            throw new IllegalArgumentException("Missing required OCI Batch configuration: ${missing.join(', ')}")
        if( imageMode != OciImagePreparationMode.STRICT )
            throw new IllegalArgumentException("OCI Batch image mode '${imageMode.name().toLowerCase()}' is not implemented; use imageMode='strict'")
    }

    private static String string(Object value) { value?.toString()?.trim() ?: null }

    private static boolean booleanOption(Map opts, String name, boolean fallback) {
        if( opts.containsKey(name) && !(opts.get(name) instanceof Boolean) )
            throw new IllegalArgumentException("oci.batch.$name must be a boolean")
        return opts.containsKey(name) ? (boolean)opts.get(name) : fallback
    }

    private static int positive(Object value, int fallback, String name) {
        final result = value != null ? value as int : fallback
        if( result < 1 )
            throw new IllegalArgumentException("Config option '$name' must be greater than zero")
        return result
    }

    private static Float optionalPositiveFloat(Object value, String name) {
        if( value == null || !value.toString().trim() )
            return null
        final Float result
        try {
            result = Float.valueOf(value.toString().trim())
        }
        catch( NumberFormatException e ) {
            throw new IllegalArgumentException("Config option '$name' must be a positive number")
        }
        if( result.isNaN() || result.isInfinite() || result <= 0 )
            throw new IllegalArgumentException("Config option '$name' must be a positive number")
        return result
    }

    private static Map<String,String> immutableStringMap(Object value) {
        if( value == null )
            return Collections.<String,String>emptyMap()
        if( !(value instanceof Map) )
            throw new IllegalArgumentException('OCI Batch resource mappings must be maps of string keys to OCIDs')
        final result = new LinkedHashMap<String,String>()
        for( Map.Entry entry : ((Map)value).entrySet() ) {
            final key = string(entry.key)
            final val = string(entry.value)
            if( !key || !val )
                throw new IllegalArgumentException('OCI Batch resource mappings cannot contain empty keys or values')
            result.put(key, val)
        }
        return Collections.unmodifiableMap(result)
    }
}
