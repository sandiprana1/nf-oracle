/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.integration

import java.nio.file.Files

import nextflow.cloud.oracle.nio.OciFileSystemProvider
import spock.lang.Requires
import spock.lang.Specification

/** Opt-in and non-destructive beyond its uniquely prefixed temporary object. */
@Requires({ System.getenv('NF_OCI_TEST_REGION') && System.getenv('NF_OCI_TEST_BUCKET') })
class OciObjectStorageIntegrationTest extends Specification {

    def 'should round-trip a uniquely named Object Storage object'() {
        given:
        def region = System.getenv('NF_OCI_TEST_REGION')
        def bucket = System.getenv('NF_OCI_TEST_BUCKET')
        def provider = new OciFileSystemProvider()
        def uri = URI.create("oci://$bucket/nf-oracle-integration/${UUID.randomUUID()}.txt")
        def fs = provider.newFileSystem(uri, [oci:[region:region]])
        def path = provider.getPath(uri)

        when:
        Files.writeString(path, 'nf-oracle integration')

        then:
        Files.readString(path) == 'nf-oracle integration'

        cleanup:
        if( path ) Files.deleteIfExists(path)
        fs?.close()
    }
}
