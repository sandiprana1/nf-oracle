/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import java.nio.file.Path
import java.nio.file.Paths

import groovy.transform.CompileStatic
import nextflow.cloud.oracle.nio.OciPath
import nextflow.executor.BashWrapperBuilder
import nextflow.processor.TaskBean

/** Builds ordinary Nextflow command files in Object Storage for agent bootstrap. */
@CompileStatic
class OciBatchScriptLauncher extends BashWrapperBuilder {

    final OciPath remoteWorkDir
    final Map<String,Path> remoteInputFiles

    OciBatchScriptLauncher(TaskBean bean, boolean hasRemoteBin) {
        super(bean, new OciBatchFileCopyStrategy(bean, hasRemoteBin))
        if( !(bean.workDir instanceof OciPath) )
            throw new IllegalArgumentException("OCI Batch task work directory must be an oci:// path: ${bean.workDir}")

        this.remoteWorkDir = (OciPath)bean.workDir
        this.remoteInputFiles = Collections.unmodifiableMap(new LinkedHashMap<String,Path>(bean.inputFiles))

        // The agent creates and enters an isolated local directory before invoking
        // .command.run.  The generated wrapper must therefore contain local paths.
        bean.workDir = Paths.get('.')
        bean.targetDir = Paths.get('.')
        bean.scratch = false
    }

    @Override
    protected Path targetWrapperFile() { remoteWorkDir.resolve('.command.run') }

    @Override
    protected Path targetScriptFile() { remoteWorkDir.resolve('.command.sh') }

    @Override
    protected Path targetInputFile() { remoteWorkDir.resolve('.command.in') }

    @Override
    protected Path targetStageFile() { remoteWorkDir.resolve('.command.stage') }
}
