/*
 * Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0.
 */
package nextflow.cloud.oracle.batch

import nextflow.processor.TaskConfig
import nextflow.util.MemoryUnit
import spock.lang.Specification
import spock.lang.Unroll

class OciResourceRequirementsTest extends Specification {

    def 'should map process resources and round GiB upward'() {
        given:
        def task = new TaskConfig([cpus:4, memory:'1537 MB', disk:'10.1 GB', arch:'linux/arm64'])

        when:
        def result = OciResourceRequirements.from(task)

        then:
        result.ocpus == 4
        result.memoryGiB == 2
        result.diskGiB == 11
        result.architecture == 'arm64'
        result.cacheKey() == 'arm64-4ocpu-2gb-11gb'
    }

    @Unroll
    def 'should normalize architecture #VALUE'() {
        expect:
        OciResourceRequirements.normalizeArchitecture(VALUE) == EXPECTED

        where:
        VALUE         | EXPECTED
        null          | 'amd64'
        'linux/amd64' | 'amd64'
        'x86_64'      | 'amd64'
        'linux/arm64' | 'arm64'
        'aarch64'     | 'arm64'
    }

    def 'should calculate byte-accurate GiB ceiling'() {
        expect:
        OciResourceRequirements.ceilGiB(null) == 0
        OciResourceRequirements.ceilGiB(MemoryUnit.of('1 GB')) == 1
        OciResourceRequirements.ceilGiB(new MemoryUnit((1L << 30) + 1)) == 2
    }

    def 'should reject unsupported resource semantics'() {
        when:
        OciResourceRequirements.normalizeArchitecture('ppc64le')
        then:
        thrown(IllegalArgumentException)

        when:
        OciResourceRequirements.from(new TaskConfig([accelerator:1]))
        then:
        thrown(IllegalArgumentException)
    }

    def 'should route dedicated A10 GPU resources separately from CPU'() {
        when:
        def result = OciResourceRequirements.from(new TaskConfig([cpus:8, memory:'32 GB', disk:'100 GB', accelerator:[request:1, limit:1, type:'A10']]))
        then:
        result.gpuCount == 1
        result.cacheKey() == 'amd64-8ocpu-32gb-100gb-1gpu-a10'
    }

    @Unroll
    def 'should reject unsupported accelerator configuration #CONFIG'() {
        when:
        OciResourceRequirements.from(new TaskConfig(CONFIG))
        then:
        thrown(IllegalArgumentException)
        where:
        CONFIG << [[accelerator:[request:1,limit:2,type:'A10']], [accelerator:[limit:1.5,type:'A10']], [accelerator:[limit:3,type:'A10']], [accelerator:[limit:1,type:'A100']], [arch:'arm64', accelerator:[limit:1,type:'A10']]]
    }
}
