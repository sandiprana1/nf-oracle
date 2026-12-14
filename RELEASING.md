# Preparing an nf-oracle release

This process builds local artifacts. It does not claim a registry name, upload a
release, push a Git repository or modify an installed controller.

## Source and ownership

Confirm the right to publish the source and the provider identity (`Oracle` in
the current Gradle metadata). Preserve upstream notices; do not automatically
reassign copyright. The project license is Apache-2.0. Owner authorization and
private security-reporting setup are manual release gates.

## Isolated verification

From the project root, source `ci/release_env.sh`. Use the reviewed Java and Go
versions in `runtime-release.json`. Run `./gradlew test verifyPluginPackage` and
`python3 -m unittest discover -s ci -p 'test_*.py'`. Run Go race tests and vet.
Neither normal test command creates cloud resources.

For a dependency change, run `./gradlew releaseDependencies --write-locks`,
`(cd agent && go mod download)`, then `python3 ci/license_inventory.py`. Review
`licenses/inventory.json`, retained upstream notices, and declarations that
cannot be normalized automatically. Regeneration is not legal approval. Run
`./gradlew verifyLicenses verifyPluginPackage` afterward.

The wrapper, SDK/plugin versions and dependencies are pinned or locked. Alternate
Nextflow baselines have separate locks. Running tests with
`-PnextflowVersion=26.10.8` does not change the published minimum baseline;
`runtime-release.json` and the manifest must agree for packaging.

## Agent artifacts and security

Build static, version-stamped Linux AMD64 and ARM64 agents as shown in README.
Test their version output on matching Linux architecture. See `AGENT_INSTALL.md`.
Generate CycloneDX SBOMs for the JVM ZIP and both binaries using reviewed tools.
Place them in `build/release/` as `nf-oracle-VERSION.cdx.json`,
`nxf-oci-agent-linux-amd64.cdx.json` and `nxf-oci-agent-linux-arm64.cdx.json`.
Run source-secret scanning, JVM dependency scanning and Go `govulncheck`, and
review results and database freshness. Public advisory matches do not prove
exploitability; record imported/reachable-package evidence and disposition.

`python3 ci/bundle_release.py` verifies the ZIP and creates deterministic agent
archives with licensing, installation instructions and SBOMs, plus SHA256SUMS.
Archive timestamps use SOURCE_DATE_EPOCH (zero if unset). Retain build-tool
versions and source digests as provenance; a checksum is not a signature.

## OCI contract validation

Use an existing controller or a new VM with Java 25, network/IAM access and an
isolated NXF_HOME/NXF_PLUGINS_DIR. Existing Batch fleets, pool and compatible Task
Profiles can be reused. Task Environments must match the exact prepared image
and agent tuple; do not overwrite a production image to test a candidate.

`validation/main.nf` is a hello smoke test. `validation/contract.nf` adds file
staging/nested output (`--mode success --input FILE`), intentional exit 23
(`--mode failure`) and a cancellation probe (`--mode cancel`). Configure the
variables in `validation/nextflow.config`, including `oci.auth.type`, and pass a
regional digest-pinned image and unique work/results prefixes. Run from an
isolated working directory so the Nextflow session cache is isolated too.

Verify output contents, then repeat with `-resume` and confirm CACHED status.
For failure, confirm nonzero exit and exit 23 evidence. For cancellation, stop
only the owned test Nextflow process and verify its exact remote jobs terminate
and reservations reconcile. Validate each intended runtime version. Run the launcher with `-version` and
check the actual reported version before each matrix case. A bundled `-dist`
launcher contains a fixed runtime; setting NXF_VER does not switch that bundled
JAR. Use a separately checksum-verified distribution for the other version.
Local and
shared scratch need separate tests when both are advertised. Queue capacity or
service errors are failures/pending evidence, never automatic passes.

Confirm all exact test jobs are terminal; cancel only owned jobs if necessary.
The tested Batch SDK has no DeleteBatchJob API, so terminal job history remains.
Delete the exact temporary Task Environment and uniquely owned OCIR image only
after tasks finish. Remove only the exact test object prefixes.
Retain private evidence under `.release-work/evidence/`; never publish it without
redaction. Do not blanket-delete a shared repository or bucket.

## Publication gate

Review `RELEASE_READINESS.md` and private evidence. A candidate can remain marked
experimental and `qualified: false`; production promotion requires the broader
security, failure/recovery, load and restore qualification recorded in the
runtime contract. Do not set `qualified: true` merely because a build passes.

Create and review the Git commit/tag. Claim ownership and an expiring token in
the Nextflow registry only when authorized. Keep the token in private user
configuration or NPR_API_KEY. `make release` publishes and is a deliberate,
separate operation. Verify registry installation in another clean Nextflow home
and publish matching agent assets/checksums only after authorization.
