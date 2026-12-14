package nextflow.cloud.oracle.batch

import nextflow.cloud.oracle.config.OciBatchConfig
import nextflow.processor.TaskConfig
import nextflow.processor.TaskRun
import spock.lang.Specification

class OciTaskProfileResolverTest extends Specification {
    def 'GPU tasks must never fall back to a CPU default profile'() {
        given:
        def task = Mock(TaskRun)
        task.getConfig() >> new TaskConfig([cpus:2, memory:'8 GB', disk:'100 GB', accelerator:[limit:1,type:'A10']])
        task.lazyName() >> 'CUDA_TEST'
        def resolver = new OciTaskProfileResolver(new OciBatchConfig([taskProfileId:'cpu-default']))
        when:
        resolver.resolve(task)
        then:
        thrown(IllegalArgumentException)
    }

    def 'GPU tasks select their exact GPU profile mapping'() {
        given:
        def task = Mock(TaskRun)
        task.getConfig() >> new TaskConfig([cpus:2, memory:'8 GB', disk:'100 GB', accelerator:[limit:1,type:'A10']])
        def resolver = new OciTaskProfileResolver(new OciBatchConfig([taskProfiles:['amd64-2ocpu-8gb-100gb-1gpu-a10':'a10-profile']]))
        expect:
        resolver.resolve(task) == 'a10-profile'
    }
}
