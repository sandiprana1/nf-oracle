/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import java.nio.file.Path

import groovy.transform.CompileStatic
import nextflow.executor.SimpleFileCopyStrategy
import nextflow.processor.TaskBean

/**
 * Produces a wrapper that operates only on the task's local scratch folder.
 *
 * Input and output movement is deliberately absent from the shell wrapper:
 * nxf-oci-agent performs it from the versioned task manifest.  This keeps OCI
 * credentials and SDK/CLI dependencies out of generated user scripts.
 */
@CompileStatic
class OciBatchFileCopyStrategy extends SimpleFileCopyStrategy {

    private final boolean hasRemoteBin

    OciBatchFileCopyStrategy(TaskBean bean, boolean hasRemoteBin) {
        super(bean)
        this.hasRemoteBin = hasRemoteBin
    }

    @Override
    String getBeforeStartScript() {
        hasRemoteBin
            ? 'chmod +x nextflow-bin/* 2>/dev/null || true\nexport PATH="$PWD/nextflow-bin:$PATH"'
            : null
    }

    @Override
    String getStageInputFilesScript(Map<String,Path> inputFiles) {
        // Inputs are already present when the wrapper starts.
        return null
    }

    @Override
    String getUnstageOutputFilesScript(List<String> outputFiles, Path targetDir) {
        // The agent stages declared outputs and control files after the wrapper exits.
        return null
    }
}
