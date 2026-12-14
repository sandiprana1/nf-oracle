/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.nio

import com.esotericsoftware.kryo.io.Input
import com.esotericsoftware.kryo.io.Output
import spock.lang.Specification

class OciPathSerializerTest extends Specification {

    def client = new FakeOciObjectStorageClient()
    OciPath path

    def setup() {
        OciFileSystemProvider.setClientFactoryForTests { uri, env -> client }
    }

    def cleanup() {
        path?.fileSystem?.close()
        OciFileSystemProvider.resetClientFactoryForTests()
    }

    def 'should round-trip OCI path through plugin serializer'() {
        given:
        path = OciPathFactory.create("oci://serializer-${UUID.randomUUID()}/nested/file%20name.txt")
        def serializer = new OciPathSerializer()
        def output = new Output(128)

        when:
        serializer.write(null, output, path)
        output.flush()
        def result = serializer.read(null, new Input(output.toBytes()), OciPath)

        then:
        result == path
        result.toUri().toString().endsWith('/nested/file%20name.txt')
    }

    def 'should reject non OCI schemes'() {
        when:
        OciPathFactory.create('s3://bucket/key')
        then:
        thrown(IllegalArgumentException)

        when:
        OciPathFactory.create('oci:/bucket/key')
        then:
        thrown(IllegalArgumentException)

        when:
        OciPathFactory.create('oci://user@bucket/key')
        then:
        thrown(IllegalArgumentException)
    }
}
