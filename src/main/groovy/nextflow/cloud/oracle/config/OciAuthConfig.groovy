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

@CompileStatic
class OciAuthConfig implements ConfigScope {

    @ConfigOption
    @Description('OCI authentication type: `config`, `instance-principal`, or `resource-principal`.')
    final OciAuthType type

    @ConfigOption
    @Description('OCI SDK configuration file (default: `~/.oci/config`).')
    final String configFile

    @ConfigOption
    @Description('Named profile in the OCI SDK configuration file (default: `DEFAULT`).')
    final String profile

    OciAuthConfig() {}

    OciAuthConfig(Map opts, Map<String,String> env = Collections.<String,String>emptyMap()) {
        type = OciAuthType.parse(opts.type ?: env.get('OCI_AUTH_TYPE'))
        configFile = (opts.configFile ?: env.get('OCI_CONFIG_FILE') ?: '~/.oci/config').toString()
        profile = (opts.profile ?: env.get('OCI_CONFIG_PROFILE') ?: env.get('OCI_CLI_PROFILE') ?: 'DEFAULT').toString()
    }

    @Override
    String toString() {
        "OciAuthConfig(type=${type.configName()}, configFile=${configFile}, profile=${profile})"
    }
}
