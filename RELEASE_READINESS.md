# Release readiness - 0.2.0-rc.1

This is an experimental candidate, not a production-qualified release. Nothing
has been registered, uploaded or published by the local release preparation.

## Automated checks

- Standalone build and 91 JVM tests pass against Nextflow 26.07.0-edge.
- All 91 JVM tests also pass against Nextflow 26.10.8.
- Seven archive integrity regression checks pass.
- The explicit OCI Object Storage write/read/delete integration test passes.
- The source secret scan passes. One synthetic unit-test token is narrowly
  annotated; no production secret was allowlisted.
- The final JVM runtime SBOM scan reports zero matches using the recorded
  December 11, 2026 database. Jackson is aligned to 2.21.7 and Commons Lang to
  3.18.0. POM-only optional/test references are not executable dependencies.
- Agent race tests and vet pass on Darwin ARM64; static Linux AMD64/ARM64
  agents are built. Linux AMD64 version execution is verified on the controller.
- Linux AMD64 Go scan reports four module-only advisories in x/crypto, zero
  imported-package findings and zero reachable vulnerable calls. The vulnerable
  SSH/OpenPGP packages are not imported by this agent. Upgrading to x/crypto
  0.59.0 would raise its required Go baseline to 1.26; no unrelated baseline
  change was made merely to suppress unused-module alerts.
- Plugin ZIP and agent bundles carry project license, upstream attribution,
  inventory and SBOMs. Dependency and notice hashes are checked.
- Eight live OCI checks pass: staging/nested output and cached resume on both
  actual Nextflow runtimes, expected exit-23 failure, queued cancellation,
  pre-submit image/environment mismatch rejection and schema-2 execution with
  command deadlines enabled. Six published output objects match the input bytes.
  All observed submission journals are TERMINAL. The temporary image, Task
  Environment, test objects/object versions and isolated controller directory
  have been removed. Seven terminal job records remain as service history; the
  tested SDK has no job-delete API. Production qualification is not implied.

## Owner/reviewer actions before publication

1. Confirm rights to publish the code and use `Oracle` as the provider identity.
2. Review retained upstream notices and five non-normalized declarations:
   combined CDDL/GPL language and inherited jQuery declarations. These are
   retained verbatim; the tooling does not choose a license on the owner's behalf.
3. Establish the public repository/support URL and enable private vulnerability
   reporting or a monitored private security contact; update SECURITY.md.
4. Review the exact final commit/tag, checksums, findings and cloud evidence.
5. Obtain registry ownership approval and publish only with separate authorization.

## Production promotion remains separate

Independent security review, sustained load/concurrency, failure/recovery and
restore qualification remain required by runtime-release.json. Shared scratch
and Arm execution require their own evidence if advertised. ARM64 cross-build
success alone is not an Arm fleet execution qualification. Registry publication
does not provide those certifications.
