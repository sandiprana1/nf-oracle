/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.staging

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import groovy.transform.Immutable

@Immutable
@CompileStatic
class OciTaskManifest {
    static final int SCHEMA_VERSION = 1

    int schemaVersion
    String runId
    String taskHash
    String attemptId
    String workUri
    String completionUri
    OciBootstrap bootstrap
    List<OciTaskInput> inputs
    List<String> outputIncludes

    String toJson() {
        JsonOutput.toJson(toMap())
    }

    Map<String,Object> toMap() {
        final result = new LinkedHashMap<String,Object>()
        result.schemaVersion = schemaVersion
        result.runId = runId
        result.taskHash = taskHash
        result.attemptId = attemptId
        result.workUri = workUri
        result.completionUri = completionUri
        result.bootstrap = bootstrap.toMap()
        result.inputs = inputs.collect { OciTaskInput it -> it.toMap() }
        result.outputs = [include: outputIncludes]
        return result
    }

    static OciTaskManifest fromJson(String json) {
        final value = new JsonSlurper().parseText(json)
        if( !(value instanceof Map) )
            throw new IllegalArgumentException('OCI task manifest must be a JSON object')
        final root = (Map)value
        final version = requiredInt(root, 'schemaVersion')
        if( version != SCHEMA_VERSION && version != 2 )
            throw new IllegalArgumentException("Unsupported OCI task manifest schemaVersion=$version; expected $SCHEMA_VERSION")
        final bootstrapMap = requiredMap(root, 'bootstrap')
        final outputMap = requiredMap(root, 'outputs')
        final inputs = new ArrayList<OciTaskInput>()
        for( Object item : (List)(root.get('inputs') ?: Collections.emptyList()) ) {
            if( !(item instanceof Map) )
                throw new IllegalArgumentException('OCI task manifest inputs must be JSON objects')
            final map = (Map)item
            inputs.add(new OciTaskInput(required(map,'uri'), required(map,'path'), requiredLong(map,'size'), optional(map,'checksum')))
        }
        final includes = new ArrayList<String>()
        for( Object item : (List)(outputMap.get('include') ?: Collections.emptyList()) )
            includes.add(item.toString())
        return new OciTaskManifest(
            version,
            required(root,'runId'),
            required(root,'taskHash'),
            required(root,'attemptId'),
            required(root,'workUri'),
            required(root,'completionUri'),
            new OciBootstrap(required(bootstrapMap,'uri'), requiredLong(bootstrapMap,'size'), required(bootstrapMap,'checksum')),
            inputs,
            includes)
    }

    void validate() {
        if( schemaVersion != SCHEMA_VERSION && schemaVersion != 2 ) throw new IllegalArgumentException("Unsupported OCI task manifest schemaVersion=$schemaVersion")
        for( String value : [runId, taskHash, attemptId, workUri, completionUri, bootstrap?.uri] )
            if( !value ) throw new IllegalArgumentException('OCI task manifest contains an empty required field')
        if( !workUri.startsWith('oci://') || !completionUri.startsWith('oci://') || !bootstrap.uri.startsWith('oci://') )
            throw new IllegalArgumentException('OCI task manifest storage locations must use oci:// URIs')
        for( OciTaskInput input : inputs ) {
            if( !input.uri?.startsWith('oci://') ) throw new IllegalArgumentException("OCI task input must use an oci:// URI: ${input.uri}")
            if( !input.path || input.path.startsWith('/') || input.path.tokenize('/').contains('..') )
                throw new IllegalArgumentException("OCI task input path must be safe and relative: ${input.path}")
        }
    }

    private static Map requiredMap(Map map, String key) {
        final value = map.get(key)
        if( !(value instanceof Map) ) throw new IllegalArgumentException("OCI task manifest field '$key' must be an object")
        return (Map)value
    }

    private static String required(Map map, String key) {
        final value = optional(map,key)
        if( !value ) throw new IllegalArgumentException("Missing OCI task manifest field '$key'")
        return value
    }

    private static String optional(Map map, String key) { map.get(key)?.toString() }
    private static int requiredInt(Map map, String key) { requiredLong(map,key) as int }
    private static long requiredLong(Map map, String key) {
        final value = map.get(key)
        if( !(value instanceof Number) ) throw new IllegalArgumentException("OCI task manifest field '$key' must be numeric")
        return ((Number)value).longValue()
    }
}
