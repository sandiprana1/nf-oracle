// Provider/auth/namespace initialization may contact OCI; this workflow submits no Batch tasks.
nextflow.enable.dsl = 2
workflow {
    def root = file('oci://nf-oracle-plugin-load-check/no-network-needed')
    assert root.toUri().scheme == 'oci'
    log.info "OCI filesystem provider resolved an oci:// URI"
}
