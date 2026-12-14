/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.nio;

import java.io.IOException;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

final class OciFileAttributesView implements BasicFileAttributeView {
    private final OciFileSystemProvider provider;
    private final OciPath path;

    OciFileAttributesView(OciFileSystemProvider provider, OciPath path) {
        this.provider = provider;
        this.path = path;
    }

    @Override public String name() { return "basic"; }

    @Override
    public BasicFileAttributes readAttributes() throws IOException {
        return provider.readAttributes(path, BasicFileAttributes.class);
    }

    @Override
    public void setTimes(FileTime lastModifiedTime, FileTime lastAccessTime, FileTime createTime) {
        throw new UnsupportedOperationException("OCI Object Storage timestamps cannot be changed");
    }
}
