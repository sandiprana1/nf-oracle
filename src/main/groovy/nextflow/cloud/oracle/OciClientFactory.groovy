/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle

import com.oracle.bmc.auth.AbstractAuthenticationDetailsProvider
import com.oracle.bmc.auth.ConfigFileAuthenticationDetailsProvider
import com.oracle.bmc.auth.InstancePrincipalsAuthenticationDetailsProvider
import com.oracle.bmc.auth.ResourcePrincipalAuthenticationDetailsProvider
import com.oracle.bmc.batch.BatchComputing
import com.oracle.bmc.batch.BatchComputingClient
import com.oracle.bmc.objectstorage.ObjectStorage
import com.oracle.bmc.objectstorage.ObjectStorageClient
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import nextflow.cloud.oracle.config.OciAuthType
import nextflow.cloud.oracle.config.OciConfig

@Slf4j
@CompileStatic
class OciClientFactory {

    private final OciConfig config
    private final AbstractAuthenticationDetailsProvider provider

    OciClientFactory(OciConfig config) {
        this(config, null)
    }

    OciClientFactory(OciConfig config, AbstractAuthenticationDetailsProvider provider) {
        this.config = Objects.requireNonNull(config, 'config')
        this.provider = provider ?: withPluginClassLoader { createProvider(config) }
    }

    /**
     * OCI SDK discovers its HTTP implementation with ServiceLoader. In a
     * production PF4J installation the SDK and Jersey provider live in the
     * plugin classloader, while Nextflow's launcher classloader is normally the
     * thread context classloader. Make the plugin dependencies visible for the
     * duration of every SDK construction call and always restore the caller's
     * loader afterwards.
     */
    protected static <T> T withPluginClassLoader(Closure<T> action) {
        final thread = Thread.currentThread()
        final previous = thread.contextClassLoader
        final pluginLoader = OciClientFactory.class.classLoader
        try {
            thread.contextClassLoader = pluginLoader
            return action.call()
        }
        finally {
            thread.contextClassLoader = previous
        }
    }

    protected static AbstractAuthenticationDetailsProvider createProvider(OciConfig config) {
        switch( config.auth.type ) {
            case OciAuthType.CONFIG:
                log.debug "OCI authentication via config file profile '${config.auth.profile}'"
                return new ConfigFileAuthenticationDetailsProvider(config.auth.configFile, config.auth.profile)
            case OciAuthType.INSTANCE_PRINCIPAL:
                log.debug 'OCI authentication via instance principal'
                return InstancePrincipalsAuthenticationDetailsProvider.builder().build()
            case OciAuthType.RESOURCE_PRINCIPAL:
                log.debug 'OCI authentication via resource principal'
                return ResourcePrincipalAuthenticationDetailsProvider.builder().build()
            default:
                throw new IllegalStateException("Unsupported OCI authentication type: ${config.auth.type}")
        }
    }

    BatchComputing createBatchClient() {
        config.validateRegion()
        final client = withPluginClassLoader { BatchComputingClient.builder().build(provider) }
        client.setRegion(config.region)
        return client
    }

    ObjectStorage createObjectStorageClient() {
        config.validateRegion()
        final client = withPluginClassLoader { ObjectStorageClient.builder().build(provider) }
        client.setRegion(config.region)
        return client
    }
}
