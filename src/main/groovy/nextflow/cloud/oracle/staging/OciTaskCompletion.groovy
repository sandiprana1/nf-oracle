/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.staging

import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import groovy.transform.Immutable
import nextflow.cloud.oracle.batch.OciFailureType

@Immutable
@CompileStatic
class OciTaskCompletion {
    static final int SCHEMA_VERSION = 1

    int schemaVersion
    String runId
    String taskHash
    String attemptId
    int processExitCode
    String stagingStatus
    OciFailureType failureType
    String message
    List<OciCompletionOutput> outputs

    static OciTaskCompletion fromJson(String json) {
        final value = new JsonSlurper().parseText(json)
        if( !(value instanceof Map) )
            throw new IllegalArgumentException('OCI completion manifest must be a JSON object')
        final root = (Map)value
        final version = number(root,'schemaVersion') as int
        if( version != SCHEMA_VERSION )
            throw new IllegalArgumentException("Unsupported OCI completion schemaVersion=$version; expected $SCHEMA_VERSION")
        final outputs = new ArrayList<OciCompletionOutput>()
        for( Object item : (List)(root.get('outputs') ?: Collections.emptyList()) ) {
            if( !(item instanceof Map) ) throw new IllegalArgumentException('OCI completion outputs must be objects')
            final output = (Map)item
            outputs.add(new OciCompletionOutput(required(output,'path'), required(output,'uri'), number(output,'size'), output.get('checksum')?.toString()))
        }
        final failure = root.get('failureType') ? OciFailureType.valueOf(root.get('failureType').toString()) : null
        return new OciTaskCompletion(
            version,
            required(root,'runId'),
            required(root,'taskHash'),
            required(root,'attemptId'),
            number(root,'processExitCode') as int,
            required(root,'stagingStatus'),
            failure,
            root.get('message')?.toString(),
            outputs)
    }

    private static String required(Map map, String key) {
        final value = map.get(key)?.toString()
        if( !value ) throw new IllegalArgumentException("Missing OCI completion field '$key'")
        return value
    }

    private static long number(Map map, String key) {
        final value = map.get(key)
        if( !(value instanceof Number) ) throw new IllegalArgumentException("OCI completion field '$key' must be numeric")
        return ((Number)value).longValue()
    }
}
