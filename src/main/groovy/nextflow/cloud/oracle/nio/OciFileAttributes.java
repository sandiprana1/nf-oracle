/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.nio;

import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

public final class OciFileAttributes implements BasicFileAttributes {
    private final String key;
    private final long size;
    private final FileTime modified;
    private final boolean directory;

    public OciFileAttributes(String key, long size, long modifiedMillis, boolean directory) {
        this.key = key;
        this.size = size;
        this.modified = FileTime.fromMillis(Math.max(0L, modifiedMillis));
        this.directory = directory;
    }

    @Override public FileTime lastModifiedTime() { return modified; }
    @Override public FileTime lastAccessTime() { return modified; }
    @Override public FileTime creationTime() { return modified; }
    @Override public boolean isRegularFile() { return !directory; }
    @Override public boolean isDirectory() { return directory; }
    @Override public boolean isSymbolicLink() { return false; }
    @Override public boolean isOther() { return false; }
    @Override public long size() { return directory ? 0L : size; }
    @Override public Object fileKey() { return key; }
}
