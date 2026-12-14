/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.nio;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

public final class OciPath implements Path {
    static final String SEPARATOR = "/";

    private final OciFileSystem fileSystem;
    private final String bucket;
    private final List<String> parts;

    OciPath(OciFileSystem fileSystem, String first, String... more) {
        this.fileSystem = Objects.requireNonNull(fileSystem, "fileSystem");
        final StringBuilder value = new StringBuilder(first == null ? "" : first);
        for (String item : more) {
            if (value.length() > 0 && value.charAt(value.length() - 1) != '/') value.append('/');
            value.append(item == null ? "" : item);
        }
        final boolean absolute = value.length() > 0 && value.charAt(0) == '/';
        final List<String> parsed = split(value.toString());
        if (absolute) {
            if (parsed.isEmpty()) throw new IllegalArgumentException("OCI absolute path must include a bucket name");
            this.bucket = parsed.get(0);
            this.parts = immutable(parsed.subList(1, parsed.size()));
        }
        else {
            this.bucket = null;
            this.parts = immutable(parsed);
        }
    }

    OciPath(OciFileSystem fileSystem, String bucket, List<String> parts) {
        this.fileSystem = Objects.requireNonNull(fileSystem, "fileSystem");
        this.bucket = bucket;
        this.parts = immutable(parts);
    }

    static OciPath absolute(OciFileSystem fileSystem, String bucket, String key) {
        return new OciPath(fileSystem, bucket, split(key == null ? "" : key));
    }

    private static List<String> split(String value) {
        if (value == null || value.isEmpty() || value.equals("/")) return new ArrayList<>();
        final List<String> result = new ArrayList<>();
        for (String part : value.split("/")) {
            if (!part.isEmpty()) result.add(part);
        }
        return result;
    }

    private static List<String> immutable(List<String> source) {
        return Collections.unmodifiableList(new ArrayList<>(source));
    }

    public String getBucket() { return bucket; }
    public String getKey() { return String.join(SEPARATOR, parts); }

    @Override public OciFileSystem getFileSystem() { return fileSystem; }
    @Override public boolean isAbsolute() { return bucket != null; }

    @Override
    public Path getRoot() {
        return isAbsolute() ? new OciPath(fileSystem, bucket, Collections.emptyList()) : null;
    }

    @Override
    public Path getFileName() {
        return parts.isEmpty() ? null : new OciPath(fileSystem, null, parts.subList(parts.size() - 1, parts.size()));
    }

    @Override
    public Path getParent() {
        if (parts.isEmpty()) return null;
        if (!isAbsolute() && parts.size() == 1) return null;
        return new OciPath(fileSystem, bucket, parts.subList(0, parts.size() - 1));
    }

    @Override public int getNameCount() { return parts.size(); }

    @Override
    public Path getName(int index) {
        if (index < 0 || index >= parts.size()) throw new IllegalArgumentException("Invalid path name index: " + index);
        return new OciPath(fileSystem, null, parts.subList(index, index + 1));
    }

    @Override
    public Path subpath(int beginIndex, int endIndex) {
        if (beginIndex < 0 || endIndex > parts.size() || beginIndex >= endIndex)
            throw new IllegalArgumentException("Invalid subpath range: " + beginIndex + ".." + endIndex);
        return new OciPath(fileSystem, null, parts.subList(beginIndex, endIndex));
    }

    @Override
    public boolean startsWith(Path other) {
        if (!(other instanceof OciPath)) return false;
        final OciPath that = (OciPath)other;
        if (that.isAbsolute() != isAbsolute()) return false;
        if (that.isAbsolute() && !Objects.equals(bucket, that.bucket)) return false;
        if (that.parts.size() > parts.size()) return false;
        return parts.subList(0, that.parts.size()).equals(that.parts);
    }

    @Override public boolean startsWith(String other) { return startsWith(new OciPath(fileSystem, other)); }

    @Override
    public boolean endsWith(Path other) {
        if (!(other instanceof OciPath)) return false;
        final OciPath that = (OciPath)other;
        if (that.isAbsolute() && (!isAbsolute() || !Objects.equals(bucket, that.bucket))) return false;
        if (that.parts.size() > parts.size()) return false;
        return parts.subList(parts.size() - that.parts.size(), parts.size()).equals(that.parts);
    }

    @Override public boolean endsWith(String other) { return endsWith(new OciPath(fileSystem, other)); }

    @Override
    public Path normalize() {
        final List<String> normalized = new ArrayList<>();
        for (String part : parts) {
            if (part.equals(".")) continue;
            if (part.equals("..")) {
                if (!normalized.isEmpty() && !normalized.get(normalized.size() - 1).equals("..")) normalized.remove(normalized.size() - 1);
                else if (!isAbsolute()) normalized.add(part);
            }
            else normalized.add(part);
        }
        return normalized.equals(parts) ? this : new OciPath(fileSystem, bucket, normalized);
    }

    @Override
    public Path resolve(Path other) {
        requireOci(other);
        final OciPath that = (OciPath)other;
        if (that.isAbsolute()) return that;
        if (that.parts.isEmpty()) return this;
        final List<String> result = new ArrayList<>(parts);
        result.addAll(that.parts);
        return new OciPath(fileSystem, bucket, result);
    }

    @Override public Path resolve(String other) { return resolve(new OciPath(fileSystem, other)); }

    @Override
    public Path resolveSibling(Path other) {
        requireOci(other);
        final Path parent = getParent();
        return parent == null ? other : parent.resolve(other);
    }

    @Override public Path resolveSibling(String other) { return resolveSibling(new OciPath(fileSystem, other)); }

    @Override
    public Path relativize(Path other) {
        requireOci(other);
        final OciPath that = (OciPath)other;
        if (isAbsolute() != that.isAbsolute()) throw new IllegalArgumentException("Both OCI paths must have the same absolute form");
        if (isAbsolute() && !Objects.equals(bucket, that.bucket)) throw new IllegalArgumentException("Cannot relativize OCI paths from different buckets");
        int common = 0;
        while (common < parts.size() && common < that.parts.size() && parts.get(common).equals(that.parts.get(common))) common++;
        final List<String> result = new ArrayList<>();
        for (int i = common; i < parts.size(); i++) result.add("..");
        result.addAll(that.parts.subList(common, that.parts.size()));
        return new OciPath(fileSystem, null, result);
    }

    @Override
    public URI toUri() {
        if (!isAbsolute()) throw new IllegalStateException("Relative OCI path has no URI: " + this);
        try {
            return new URI("oci", bucket, "/" + getKey(), null);
        }
        catch (URISyntaxException e) {
            throw new IllegalStateException("Cannot create OCI URI for path: " + this, e);
        }
    }

    @Override public Path toAbsolutePath() { if (isAbsolute()) return this; throw new IllegalStateException("Relative OCI path cannot be made absolute: " + this); }
    @Override public Path toRealPath(LinkOption... options) { return toAbsolutePath().normalize(); }
    @Override public File toFile() { throw new UnsupportedOperationException("OCI paths are not local files"); }
    @Override public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) { throw new UnsupportedOperationException(); }
    @Override public WatchKey register(WatchService watcher, WatchEvent.Kind<?>... events) { throw new UnsupportedOperationException(); }

    @Override
    public Iterator<Path> iterator() {
        final List<Path> result = new ArrayList<>();
        for (String part : parts) result.add(new OciPath(fileSystem, null, Collections.singletonList(part)));
        return result.iterator();
    }

    @Override public int compareTo(Path other) { requireOci(other); return toString().compareTo(other.toString()); }

    @Override
    public String toString() {
        final String key = getKey();
        if (!isAbsolute()) return key;
        return "/" + bucket + "/" + key;
    }

    @Override
    public boolean equals(Object value) {
        if (this == value) return true;
        if (!(value instanceof OciPath)) return false;
        final OciPath that = (OciPath)value;
        return Objects.equals(bucket, that.bucket) && parts.equals(that.parts);
    }

    @Override public int hashCode() { return Objects.hash(bucket, parts); }

    private static void requireOci(Path value) {
        if (!(value instanceof OciPath)) throw new IllegalArgumentException("Path must be an OciPath: " + value);
    }
}
