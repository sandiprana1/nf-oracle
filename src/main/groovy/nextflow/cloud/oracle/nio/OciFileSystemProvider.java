/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.nio;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import nextflow.cloud.oracle.OciClientFactory;
import nextflow.cloud.oracle.config.OciConfig;
import nextflow.cloud.oracle.storage.OciListResult;
import nextflow.cloud.oracle.storage.OciObjectMetadata;
import nextflow.cloud.oracle.storage.OciObjectStorageClient;
import nextflow.cloud.oracle.storage.OciSdkObjectStorageClient;
import nextflow.cloud.oracle.util.OciRetryPolicy;

public class OciFileSystemProvider extends FileSystemProvider {
    public static final String SCHEME = "oci";
    private static final int LIST_PAGE_SIZE = 1000;

    @FunctionalInterface
    public interface ClientFactory {
        OciObjectStorageClient create(URI uri, Map<String, ?> env);
    }

    private static final ClientFactory DEFAULT_CLIENT_FACTORY = (uri, env) -> {
        @SuppressWarnings("unchecked")
        final OciConfig config = OciConfig.fromMap((Map)env);
        config.validateRegion();
        final OciClientFactory factory = new OciClientFactory(config);
        return new OciSdkObjectStorageClient(
                factory.createObjectStorageClient(),
                config.getRegion(),
                config.getObjectStorage().getNamespace(),
                config.getObjectStorage(),
                new OciRetryPolicy(config.getObjectStorage().getMaxTransferAttempts()));
    };

    private static volatile ClientFactory clientFactory = DEFAULT_CLIENT_FACTORY;

    final Map<String, OciFileSystem> fileSystems = new ConcurrentHashMap<>();

    public static void setClientFactoryForTests(ClientFactory factory) {
        clientFactory = Objects.requireNonNull(factory, "factory");
    }

    public static void resetClientFactoryForTests() {
        clientFactory = DEFAULT_CLIENT_FACTORY;
    }

    @Override public String getScheme() { return SCHEME; }

    @Override
    public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
        checkScheme(uri);
        final String bucket = bucket(uri);
        final OciObjectStorageClient client = clientFactory.create(uri, env == null ? Collections.emptyMap() : env);
        final OciFileSystem result = new OciFileSystem(this, client, bucket);
        final OciFileSystem previous = fileSystems.putIfAbsent(bucket, result);
        if (previous != null) {
            client.close();
            throw new FileSystemAlreadyExistsException("OCI filesystem already exists for bucket: " + bucket);
        }
        return result;
    }

    @Override
    public FileSystem getFileSystem(URI uri) {
        checkScheme(uri);
        final OciFileSystem result = fileSystems.get(bucket(uri));
        if (result == null) throw new FileSystemNotFoundException("No OCI filesystem for bucket: " + bucket(uri));
        return result;
    }

    @Override
    public Path getPath(URI uri) {
        checkScheme(uri);
        final String bucket = bucket(uri);
        final OciFileSystem fs = (OciFileSystem)getFileSystem(uri);
        return OciPath.absolute(fs, bucket, key(uri));
    }

    @Override
    public InputStream newInputStream(Path path, OpenOption... options) throws IOException {
        final OciPath target = requirePath(path);
        if (options.length != 0) throw new UnsupportedOperationException("OCI input stream options are not supported");
        final OciFileAttributes attrs = attributes(target);
        if (attrs.isDirectory()) throw new IOException("Cannot open an OCI directory for reading: " + target.toUri());
        return target.getFileSystem().client().getObject(target.getBucket(), target.getKey());
    }

    @Override
    public OutputStream newOutputStream(Path path, OpenOption... options) throws IOException {
        final OciPath target = requirePath(path);
        if (target.getKey().isEmpty()) throw new IOException("Cannot write to an OCI bucket root");
        final Set<OpenOption> opts = new HashSet<>();
        Collections.addAll(opts, options);
        if (opts.isEmpty()) {
            opts.add(StandardOpenOption.CREATE);
            opts.add(StandardOpenOption.TRUNCATE_EXISTING);
            opts.add(StandardOpenOption.WRITE);
        }
        verifyOutputOptions(opts);
        final boolean exists = exists(target);
        if (opts.contains(StandardOpenOption.CREATE_NEW) && exists)
            throw new FileAlreadyExistsException(target.toUri().toString());
        if (!exists && !opts.contains(StandardOpenOption.CREATE) && !opts.contains(StandardOpenOption.CREATE_NEW))
            throw new NoSuchFileException(target.toUri().toString());

        final Path temp = Files.createTempFile("nxf-oci-output-", ".tmp");
        if (opts.contains(StandardOpenOption.APPEND) && exists) download(target, temp);
        final OutputStream delegate = Files.newOutputStream(temp,
                opts.contains(StandardOpenOption.APPEND)
                        ? new OpenOption[]{StandardOpenOption.WRITE, StandardOpenOption.APPEND}
                        : new OpenOption[]{StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING});
        return new FilterOutputStream(delegate) {
            private boolean closed;
            @Override
            public void close() throws IOException {
                if (closed) return;
                closed = true;
                IOException failure = null;
                try { super.close(); }
                catch (IOException e) { failure = e; }
                if (failure == null) {
                    try { upload(target, temp); }
                    catch (IOException e) { failure = e; }
                }
                try { Files.deleteIfExists(temp); }
                catch (IOException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
                if (failure != null) throw failure;
            }
        };
    }

    @Override
    public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException {
        if (attrs.length > 0) throw new UnsupportedOperationException("OCI file attributes on create are not supported");
        final OciPath target = requirePath(path);
        final Set<OpenOption> opts = new HashSet<>(options);
        if (opts.isEmpty()) opts.add(StandardOpenOption.READ);
        final boolean write = opts.contains(StandardOpenOption.WRITE) || opts.contains(StandardOpenOption.APPEND)
                || opts.contains(StandardOpenOption.CREATE) || opts.contains(StandardOpenOption.CREATE_NEW)
                || opts.contains(StandardOpenOption.TRUNCATE_EXISTING);
        final boolean exists = exists(target);
        if (opts.contains(StandardOpenOption.CREATE_NEW) && exists)
            throw new FileAlreadyExistsException(target.toUri().toString());
        if (!exists && !opts.contains(StandardOpenOption.CREATE) && !opts.contains(StandardOpenOption.CREATE_NEW))
            throw new NoSuchFileException(target.toUri().toString());

        final Path temp = Files.createTempFile("nxf-oci-channel-", ".tmp");
        if (exists && !opts.contains(StandardOpenOption.TRUNCATE_EXISTING)) download(target, temp);
        final Set<OpenOption> local = new HashSet<>(opts);
        local.remove(StandardOpenOption.DELETE_ON_CLOSE);
        local.remove(StandardOpenOption.CREATE_NEW);
        local.add(StandardOpenOption.CREATE);
        if (write) local.add(StandardOpenOption.WRITE);
        final SeekableByteChannel delegate = Files.newByteChannel(temp, local);
        final boolean deleteOnClose = opts.contains(StandardOpenOption.DELETE_ON_CLOSE);
        return new SeekableByteChannel() {
            private final AtomicBoolean open = new AtomicBoolean(true);
            @Override public int read(ByteBuffer dst) throws IOException { return delegate.read(dst); }
            @Override public int write(ByteBuffer src) throws IOException { return delegate.write(src); }
            @Override public long position() throws IOException { return delegate.position(); }
            @Override public SeekableByteChannel position(long newPosition) throws IOException { delegate.position(newPosition); return this; }
            @Override public long size() throws IOException { return delegate.size(); }
            @Override public SeekableByteChannel truncate(long size) throws IOException { delegate.truncate(size); return this; }
            @Override public boolean isOpen() { return open.get() && delegate.isOpen(); }
            @Override
            public void close() throws IOException {
                if (!open.getAndSet(false)) return;
                IOException failure = null;
                try { delegate.close(); }
                catch (IOException e) { failure = e; }
                try {
                    if (deleteOnClose) target.getFileSystem().client().deleteObject(target.getBucket(), target.getKey());
                    else if (write) upload(target, temp);
                }
                catch (Exception e) { failure = asIo("Unable to finalize OCI channel for " + target.toUri(), e); }
                try { Files.deleteIfExists(temp); }
                catch (IOException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
                if (failure != null) throw failure;
            }
        };
    }

    @Override
    public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) throws IOException {
        final OciPath directory = requirePath(dir);
        if (!attributes(directory).isDirectory()) throw new java.nio.file.NotDirectoryException(directory.toUri().toString());
        final String prefix = directory.getKey().isEmpty() ? "" : directory.getKey() + "/";
        final LinkedHashMap<String, Path> entries = new LinkedHashMap<>();
        String start = null;
        do {
            final OciListResult page = directory.getFileSystem().client().listObjects(directory.getBucket(), prefix, "/", start, LIST_PAGE_SIZE);
            for (OciObjectMetadata item : page.getObjects()) {
                if (item.getKey().equals(prefix)) continue;
                final Path child = OciPath.absolute(directory.getFileSystem(), directory.getBucket(), item.getKey());
                if (filter.accept(child)) entries.put(child.toString(), child);
            }
            for (String item : page.getPrefixes()) {
                final String normalized = item.endsWith("/") ? item.substring(0, item.length() - 1) : item;
                final Path child = OciPath.absolute(directory.getFileSystem(), directory.getBucket(), normalized);
                if (filter.accept(child)) entries.put(child.toString(), child);
            }
            final String next = page.getNextStartWith();
            if (next != null && next.equals(start)) throw new IOException("OCI ListObjects returned an unchanged pagination token for " + directory.toUri());
            start = next;
        } while (start != null);
        return directoryStream(new ArrayList<>(entries.values()));
    }

    @Override
    public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
        if (attrs.length > 0) throw new UnsupportedOperationException("OCI directory attributes are not supported");
        final OciPath target = requirePath(dir);
        if (target.getKey().isEmpty()) return;
        final OciObjectMetadata exact = target.getFileSystem().client().headObject(target.getBucket(), target.getKey());
        if (exact != null && !exact.isDirectory()) throw new FileAlreadyExistsException(target.toUri().toString());
        final String marker = target.getKey().endsWith("/") ? target.getKey() : target.getKey() + "/";
        target.getFileSystem().client().putObject(target.getBucket(), marker, InputStream.nullInputStream(), 0L, "application/x-directory");
    }

    @Override
    public void delete(Path path) throws IOException {
        final OciPath target = requirePath(path);
        if (target.getKey().isEmpty()) throw new UnsupportedOperationException("Deleting OCI buckets is not supported");
        final OciFileAttributes attrs = attributes(target);
        if (attrs.isDirectory()) {
            final String prefix = target.getKey() + "/";
            final OciListResult children = target.getFileSystem().client().listObjects(target.getBucket(), prefix, null, null, 2);
            for (OciObjectMetadata item : children.getObjects()) {
                if (!item.getKey().equals(prefix)) throw new DirectoryNotEmptyException(target.toUri().toString());
            }
            target.getFileSystem().client().deleteObject(target.getBucket(), prefix);
            target.getFileSystem().client().deleteObject(target.getBucket(), target.getKey());
        }
        else target.getFileSystem().client().deleteObject(target.getBucket(), target.getKey());
    }

    @Override
    public void copy(Path source, Path target, CopyOption... options) throws IOException {
        final OciPath from = requirePath(source);
        final OciPath to = requirePath(target);
        if (isSameFile(from, to)) return;
        boolean replace = false;
        for (CopyOption option : options) {
            if (option == StandardCopyOption.REPLACE_EXISTING) replace = true;
            else if (option != StandardCopyOption.COPY_ATTRIBUTES) throw new UnsupportedOperationException("Unsupported OCI copy option: " + option);
        }
        if (!replace && exists(to)) throw new FileAlreadyExistsException(to.toUri().toString());
        final OciFileAttributes attrs = attributes(from);
        if (attrs.isDirectory()) createDirectory(to);
        else from.getFileSystem().client().copyObject(from.getBucket(), from.getKey(), to.getBucket(), to.getKey());
    }

    @Override
    public void move(Path source, Path target, CopyOption... options) throws IOException {
        for (CopyOption option : options)
            if (option == StandardCopyOption.ATOMIC_MOVE) throw new UnsupportedOperationException("Atomic OCI moves are not supported");
        copy(source, target, options);
        delete(source);
    }

    @Override public boolean isSameFile(Path path, Path path2) { return requirePath(path).equals(requirePath(path2)); }
    @Override public boolean isHidden(Path path) { final Path name = path.getFileName(); return name != null && name.toString().startsWith("."); }
    @Override public FileStore getFileStore(Path path) { throw new UnsupportedOperationException(); }

    @Override
    public void checkAccess(Path path, AccessMode... modes) throws IOException {
        final OciPath target = requirePath(path);
        attributes(target);
        for (AccessMode mode : modes) {
            if (mode == AccessMode.EXECUTE) throw new AccessDeniedException(target.toUri().toString(), null, "OCI objects are not executable through NIO");
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
        final OciPath target = requirePath(path);
        if (type == BasicFileAttributeView.class || type.isAssignableFrom(BasicFileAttributeView.class))
            return (V)new OciFileAttributesView(this, target);
        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options) throws IOException {
        if (type != BasicFileAttributes.class && !type.isAssignableFrom(OciFileAttributes.class))
            throw new UnsupportedOperationException("Only basic OCI file attributes are supported");
        return (A)attributes(requirePath(path));
    }

    @Override
    public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) throws IOException {
        final OciFileAttributes attrs = attributes(requirePath(path));
        final Map<String,Object> result = new HashMap<>();
        result.put("lastModifiedTime", attrs.lastModifiedTime());
        result.put("lastAccessTime", attrs.lastAccessTime());
        result.put("creationTime", attrs.creationTime());
        result.put("size", attrs.size());
        result.put("isRegularFile", attrs.isRegularFile());
        result.put("isDirectory", attrs.isDirectory());
        result.put("isSymbolicLink", false);
        result.put("isOther", false);
        result.put("fileKey", attrs.fileKey());
        return result;
    }

    @Override public void setAttribute(Path path, String attribute, Object value, LinkOption... options) { throw new UnsupportedOperationException("OCI object attributes are immutable through NIO"); }

    void remove(String bucket, OciFileSystem fileSystem) { fileSystems.remove(bucket, fileSystem); }

    private OciFileAttributes attributes(OciPath path) throws IOException {
        if (path.getKey().isEmpty()) return new OciFileAttributes("/", 0L, 0L, true);
        OciObjectMetadata item = path.getFileSystem().client().headObject(path.getBucket(), path.getKey());
        if (item != null) return toAttributes(item, item.isDirectory());
        final String prefix = path.getKey() + "/";
        item = path.getFileSystem().client().headObject(path.getBucket(), prefix);
        if (item != null) return toAttributes(item, true);
        final OciListResult children = path.getFileSystem().client().listObjects(path.getBucket(), prefix, null, null, 1);
        if (!children.getObjects().isEmpty() || !children.getPrefixes().isEmpty())
            return new OciFileAttributes(prefix, 0L, 0L, true);
        throw new NoSuchFileException(path.toUri().toString());
    }

    private static OciFileAttributes toAttributes(OciObjectMetadata item, boolean directory) {
        return new OciFileAttributes(item.getKey(), item.getSize(), item.getLastModifiedMillis(), directory);
    }

    private boolean exists(OciPath path) {
        try { attributes(path); return true; }
        catch (IOException e) { return false; }
    }

    private void download(OciPath source, Path target) throws IOException {
        try (InputStream input = source.getFileSystem().client().getObject(source.getBucket(), source.getKey())) {
            Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
        }
        catch (Exception e) { throw asIo("Unable to download " + source.toUri(), e); }
    }

    private void upload(OciPath target, Path source) throws IOException {
        try {
            target.getFileSystem().client().putFile(target.getBucket(), target.getKey(), source, Files.probeContentType(source));
        }
        catch (Exception e) { throw asIo("Unable to upload " + target.toUri(), e); }
    }

    private static void verifyOutputOptions(Set<OpenOption> options) {
        for (OpenOption option : options) {
            if (option != StandardOpenOption.WRITE && option != StandardOpenOption.APPEND
                    && option != StandardOpenOption.CREATE && option != StandardOpenOption.CREATE_NEW
                    && option != StandardOpenOption.TRUNCATE_EXISTING && option != StandardOpenOption.SYNC
                    && option != StandardOpenOption.DSYNC)
                throw new UnsupportedOperationException("Unsupported OCI output option: " + option);
        }
        if (options.contains(StandardOpenOption.APPEND) && options.contains(StandardOpenOption.TRUNCATE_EXISTING))
            throw new IllegalArgumentException("APPEND and TRUNCATE_EXISTING cannot be used together");
    }

    private static DirectoryStream<Path> directoryStream(List<Path> paths) {
        return new DirectoryStream<>() {
            private boolean closed;
            private boolean iterated;
            @Override
            public Iterator<Path> iterator() {
                if (closed) throw new IllegalStateException("Directory stream is closed");
                if (iterated) throw new IllegalStateException("Directory stream iterator already obtained");
                iterated = true;
                return paths.iterator();
            }
            @Override public void close() { closed = true; }
        };
    }

    private static OciPath requirePath(Path path) {
        if (!(path instanceof OciPath)) throw new IllegalArgumentException("Path must be an OciPath: " + path);
        final OciPath result = (OciPath)path;
        if (!result.isAbsolute()) throw new IllegalArgumentException("OCI path must be absolute: " + path);
        return result;
    }

    private static void checkScheme(URI uri) {
        if (uri == null || !SCHEME.equalsIgnoreCase(uri.getScheme()))
            throw new IllegalArgumentException("URI scheme must be oci: " + uri);
        if (uri.getRawAuthority() == null || uri.getRawAuthority().isEmpty() || uri.getUserInfo() != null)
            throw new IllegalArgumentException("OCI URI must use oci://bucket/key without user information: " + uri);
        if (uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException("OCI URI cannot contain a query or fragment: " + uri);
    }

    static String bucket(URI uri) {
        String result = uri.getRawAuthority();
        if (result == null || result.isEmpty()) throw new IllegalArgumentException("OCI URI must include a bucket name: " + uri);
        return result;
    }

    static String key(URI uri) {
        final List<String> segments = segments(uri.getPath());
        return String.join("/", segments);
    }

    private static List<String> segments(String path) {
        final List<String> result = new ArrayList<>();
        if (path != null) for (String segment : path.split("/")) if (!segment.isEmpty()) result.add(segment);
        return result;
    }

    private static IOException asIo(String message, Exception error) {
        return error instanceof IOException ? (IOException)error : new IOException(message, error);
    }
}
