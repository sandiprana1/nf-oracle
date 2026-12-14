nextflow.enable.dsl = 2
params.image = null
params.outdir = null
params.input = null
params.mode = 'success'

process OCI_STAGE_ROUNDTRIP {
    container params.image
    cpus 1
    memory '1 GB'
    disk '100 GB'
    publishDir params.outdir, mode: 'copy'
    input:
    path source_file
    output:
    path 'result.txt'
    path 'nested'
    script:
    """
    test -r '${source_file}'
    mkdir -p nested/deeper
    cp '${source_file}' result.txt
    cp '${source_file}' nested/deeper/payload.txt
    test -s result.txt
    """
}

process OCI_EXPECTED_FAILURE {
    container params.image
    cpus 1
    memory '1 GB'
    disk '100 GB'
    errorStrategy 'terminate'
    maxRetries 0
    script:
    '''
    printf 'Intentional release-validation failure\n' >&2
    exit 23
    '''
}

process OCI_CANCEL_PROBE {
    container params.image
    cpus 1
    memory '1 GB'
    disk '100 GB'
    script:
    '''
    sleep 600
    '''
}

workflow {
    if (!params.image || !params.outdir)
        error 'Supply a prepared digest-pinned --image and unique OCI --outdir'
    if (params.mode == 'success') {
        if (!params.input) error 'Supply --input for the staging contract test'
        OCI_STAGE_ROUNDTRIP(file(params.input, checkIfExists: true))
    }
    else if (params.mode == 'failure') OCI_EXPECTED_FAILURE()
    else if (params.mode == 'cancel') OCI_CANCEL_PROBE()
    else error 'Unknown validation mode'
}
