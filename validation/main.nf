nextflow.enable.dsl = 2
params.image = null
params.outdir = null
process OCI_HELLO {
    container params.image
    cpus 1
    memory '1 GB'
    disk '100 GB'
    publishDir params.outdir, mode: 'copy'
    output:
    path 'hello.txt'
    script:
    """
    printf 'Hello from OCI Batch\\n' > hello.txt
    """
}
workflow {
    if (!params.image || !params.outdir)
        error 'Supply --image (prepared digest-pinned OCIR image) and --outdir (unique OCI URI)'
    OCI_HELLO()
}
