/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.config

import groovy.transform.CompileStatic
import nextflow.Global
import nextflow.Session
import nextflow.SysEnv
import nextflow.config.spec.ConfigOption
import nextflow.config.spec.ConfigScope
import nextflow.config.spec.ScopeName
import nextflow.script.dsl.Description

@ScopeName('oci')
@Description('The `oci` scope configures OCI Batch and Object Storage integration.')
@CompileStatic
class OciConfig implements ConfigScope {

    @ConfigOption
    @Description('OCI region, for example `us-ashburn-1`.')
    final String region

    final OciAuthConfig auth
    final OciBatchConfig batch
    final OciObjectStorageConfig objectStorage

    OciConfig() {}

    OciConfig(Map opts, Map<String,String> env = SysEnv.get()) {
        region = (opts.region ?: env.get('OCI_REGION'))?.toString()?.trim()
        auth = new OciAuthConfig((Map)opts.auth ?: Collections.emptyMap(), env)
        batch = new OciBatchConfig((Map)opts.batch ?: Collections.emptyMap())
        objectStorage = new OciObjectStorageConfig((Map)opts.objectStorage ?: Collections.emptyMap())
    }

    static OciConfig fromSession(Session session) {
        if( !session )
            throw new IllegalArgumentException('Cannot create OCI configuration without a Nextflow session')
        return fromMap(session.config)
    }

    static OciConfig fromMap(Map config) {
        new OciConfig((Map)config?.get('oci') ?: Collections.emptyMap())
    }

    static OciConfig config() {
        return fromMap(Global.config)
    }

    void validateRegion() {
        if( !region )
            throw new IllegalArgumentException("Missing OCI region -- set 'oci.region' or OCI_REGION")
    }

    @Override
    String toString() {
        "OciConfig(region=${region}, auth=${auth}, objectStorageNamespace=${objectStorage.namespace ?: '(auto)'}, batchJobPoolId=${batch.jobPoolId ?: '(unset)'})"
    }
}
