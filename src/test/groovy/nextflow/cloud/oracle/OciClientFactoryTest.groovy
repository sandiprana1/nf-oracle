/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle

import com.oracle.bmc.http.client.HttpProvider
import spock.lang.Specification

class OciClientFactoryTest extends Specification {

    def 'should expose the plugin classloader and restore the caller classloader'() {
        given:
        def thread = Thread.currentThread()
        def original = thread.contextClassLoader
        def callerLoader = new ClassLoader(null) {}
        thread.contextClassLoader = callerLoader

        when:
        def provider
        def observed = OciClientFactory.withPluginClassLoader {
            provider = HttpProvider.getDefault()
            Thread.currentThread().contextClassLoader
        }

        then:
        provider.class.name == 'com.oracle.bmc.http.client.jersey.JerseyHttpProvider'
        observed.is(OciClientFactory.class.classLoader)
        thread.contextClassLoader.is(callerLoader)

        when:
        OciClientFactory.withPluginClassLoader {
            throw new IllegalStateException('test failure')
        }

        then:
        thrown(IllegalStateException)
        thread.contextClassLoader.is(callerLoader)

        cleanup:
        thread.contextClassLoader = original
    }
}
