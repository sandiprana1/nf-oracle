/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.nio;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.nio.file.WatchService;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import nextflow.cloud.oracle.storage.OciObjectStorageClient;

public final class OciFileSystem extends FileSystem {
    private final OciFileSystemProvider provider;
    private final OciObjectStorageClient client;
    private final String bucket;
    private final AtomicBoolean open = new AtomicBoolean(true);

    OciFileSystem(OciFileSystemProvider provider, OciObjectStorageClient client, String bucket) {
        this.provider = provider;
        this.client = client;
        this.bucket = bucket;
    }

    @Override public FileSystemProvider provider() { return provider; }

    @Override
    public void close() {
        if (open.getAndSet(false)) {
            provider.remove(bucket, this);
            client.close();
        }
    }

    @Override public boolean isOpen() { return open.get(); }
    @Override public boolean isReadOnly() { return false; }
    @Override public String getSeparator() { return "/"; }
    @Override public Iterable<Path> getRootDirectories() { return Collections.singletonList(OciPath.absolute(this, bucket, "")); }
    @Override public Iterable<FileStore> getFileStores() { return Collections.emptyList(); }
    @Override public Set<String> supportedFileAttributeViews() { return Collections.singleton("basic"); }

    @Override
    public Path getPath(String first, String... more) {
        final OciPath result = new OciPath(this, first, more);
        if (result.isAbsolute() && !bucket.equals(result.getBucket()))
            throw new IllegalArgumentException("OCI filesystem for bucket '" + bucket + "' cannot create path for bucket '" + result.getBucket() + "'");
        return result;
    }

    @Override
    public PathMatcher getPathMatcher(String syntaxAndPattern) {
        final PathMatcher delegate = FileSystems.getDefault().getPathMatcher(syntaxAndPattern);
        return path -> delegate.matches(Paths.get(path.toString()));
    }

    @Override public UserPrincipalLookupService getUserPrincipalLookupService() { throw new UnsupportedOperationException(); }
    @Override public WatchService newWatchService() throws IOException { throw new UnsupportedOperationException(); }

    OciObjectStorageClient client() { return client; }
    public String getBucket() { return bucket; }
}
