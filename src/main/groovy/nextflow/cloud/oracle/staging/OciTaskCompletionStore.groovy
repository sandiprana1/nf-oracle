/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.staging

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

import groovy.transform.CompileStatic

@CompileStatic
class OciTaskCompletionStore {

    OciTaskCompletion loadIfPresent(OciTaskManifest expected, Path path) {
        load(expected, path, true)
    }

    OciTaskCompletion loadFailureIfPresent(OciTaskManifest expected, Path path) {
        load(expected, path, false)
    }

    private static OciTaskCompletion load(OciTaskManifest expected, Path path, boolean requireComplete) {
        try {
            if( !Files.exists(path) )
                return null
            final json = Files.readString(path, StandardCharsets.UTF_8)
            return requireComplete
                ? OciTaskCompletionValidator.validate(expected, json)
                : OciTaskCompletionValidator.validateIdentity(expected, json)
        }
        catch( NoSuchFileException ignored ) {
            return null
        }
    }
}
