/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.nio

import java.nio.file.Path

import groovy.transform.CompileStatic
import nextflow.Global
import nextflow.file.FileHelper
import nextflow.file.FileSystemPathFactory

@CompileStatic
class OciPathFactory extends FileSystemPathFactory {

    @Override
    protected Path parseUri(String value) {
        if( !value?.startsWith('oci://') )
            return null
        return create(value)
    }

    static OciPath create(String value) {
        if( !value )
            throw new IllegalArgumentException('Missing OCI path argument')
        final uri = URI.create(value)
        if( uri.scheme != OciFileSystemProvider.SCHEME )
            throw new IllegalArgumentException("OCI path must use the oci:// scheme -- offending value '$value'")
        final config = Global.config ?: Collections.emptyMap()
        return (OciPath)FileHelper.getOrCreateFileSystemFor(uri, config).provider().getPath(uri)
    }

    @Override
    protected String toUriString(Path path) {
        path instanceof OciPath ? path.toUri().toString() : null
    }

    @Override protected String getBashLib(Path target) { null }
    @Override protected String getUploadCmd(String source, Path target) { null }
}
