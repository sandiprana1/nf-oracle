# nf-oracle

## Summary

`nf-oracle` supplies the `ocibatch` Nextflow executor and native `oci://` Object
Storage paths. This is a self-contained plugin project: it contains no portal,
Terraform, Resource Manager or pipeline-onboarding application.

**Experimental release candidate: 0.2.0-rc.1.** The declared baseline is Nextflow
26.07.0-edge and Java 25. This is not a production certification or a claim of
compatibility with every newer Nextflow release. The source includes newer
runtime safeguards; the deployed controller's plugin is upgraded separately.

## Get Started

Install Java 25 and Python 3 for package verification. Gradle is downloaded by
the included, checksum-pinned wrapper. No Nextflow source checkout, sibling
folder, Maven-local publication, OCI credentials or Go installation is required
to build/test the JVM plugin. The first build needs internet access to Gradle,
Maven Central and Seqera's published Maven repository.

```bash
./gradlew test verifyPluginPackage --no-daemon
# Equivalent: make verify
```

The distribution is `build/distributions/nf-oracle-0.2.0-rc.1.zip`.
To install it locally, explicitly run `make install` (Gradle `installPlugin`).
Use a temporary `NXF_HOME` / `NXF_PLUGINS_DIR` when testing isolated installation.
Do not assume that this release candidate is published in the public registry.

To execute workloads you must provide an OCI Batch Context/fleets/Job Pool,
compatible Task Profiles, prepared regional digest-pinned OCIR images and Task
Environments with non-root identity and writable scratch. Each task image needs
the matching Linux `nxf-oci-agent` at `/opt/nextflow/bin/nxf-oci-agent`. IAM and
network access must permit controller API calls, image pulls, task resource
principals and Object Storage access. The plugin does not provision these.

The companion agent is a separate, self-contained Go module under `agent/`.
Go >=1.25 is a build-time dependency for the agent, not a dependency of the JVM
plugin build or end-user Nextflow JVM. CI/release builds pin Go 1.27.5. Build
native Linux binaries for the task architecture, not the controller platform:

```bash
(cd agent && go test ./...)
(cd agent && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -ldflags "-s -w -X main.version=$(cat ../VERSION)" -o build/nxf-oci-agent-linux-amd64 ./cmd/nxf-oci-agent)
(cd agent && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags "-s -w -X main.version=$(cat ../VERSION)" -o build/nxf-oci-agent-linux-arm64 ./cmd/nxf-oci-agent)
```

The Go module retains its source module identity; it resolves its own internal
packages locally and does not require the parent Nextflow repository.

## Examples

After installing the plugin, configure existing reviewed Batch resources:

```groovy
plugins { id 'nf-oracle@0.2.0-rc.1' }
process.executor = 'ocibatch'
oci {
    region = 'us-ashburn-1'
    auth.type = 'instance-principal'
    batch {
        compartmentId = System.getenv('OCI_COMPARTMENT_OCID')
        jobPoolId = System.getenv('OCI_BATCH_JOB_POOL_ID')
        taskProfileId = System.getenv('OCI_BATCH_TASK_PROFILE_ID')
        taskEnvironmentId = System.getenv('OCI_BATCH_TASK_ENVIRONMENT_ID')
        scratchBackend = 'local'
    }
}
```

`taskProfileId` must satisfy the task requirements; `taskEnvironmentId` must
match the supplied prepared image. For mixed-image pipelines configure the
`oci.batch.taskProfiles` / `oci.batch.taskEnvironments` maps instead of a single
default. A local-scratch environment must not mount NFS over `/tmp`; disk size is
not guaranteed available free space. FSS/NFS mounts can be used with `shared`.

The tiny `validation/` pipeline is an **explicit cloud test**, not part of unit
tests; it incurs OCI charges. Set the variables used in its config and run:

```bash
nextflow -C validation/nextflow.config run validation/main.nf \
  -w 'oci://YOUR_WORK_BUCKET/nf-oracle-validation/UNIQUE_ID' \
  --image 'REGION.ocir.io/NAMESPACE/REPOSITORY@sha256:REVIEWED_DIGEST' \
  --outdir 'oci://YOUR_RESULTS_BUCKET/nf-oracle-validation/UNIQUE_ID'
```

For a separately opted-in native filesystem round-trip test, set
`NF_OCI_TEST_REGION` / `NF_OCI_TEST_BUCKET` to a dedicated bucket and run
`./gradlew integrationTest`. This creates/deletes one uniquely prefixed object.
Normal `test` never executes that class, even if those variables are present.

## Plugin development

The layout follows the [Nextflow plugin development guide](https://docs.seqera.io/nextflow/plugins/developing-plugins)
and uses `io.nextflow.nextflow-plugin`. Gradle resolves the Nextflow SDK and test
fixtures as published Maven artifacts. There are no `project(':nextflow')`
references or included parent builds. Java/Groovy sources use Gradle joint
compilation under `src/main/groovy`; resources and tests use standard locations.

Useful commands: `make assemble`, `make test`, `make verify`, `make install`,
`make agent-test`, `make agent-build` and `make clean`. Changing
`-PnextflowVersion=...` changes the dependency/baseline for compatibility testing;
it does not establish support for that version without passing validation.
Package verification also requires the reviewed `runtime-release.json` baseline
to agree; update that contract explicitly when promoting a different baseline.

`make release` invokes the SDK's `releasePlugin` task. Publishing requires a
claimed/approved registry identity, reviewed release and a registry API key in
private Gradle properties or environment. No credentials are included and CI
does not publish or create OCI resources. Provider metadata is `Oracle`; it does
not assert that the project is already accepted into `nextflow-io`.

The original export manifest is retained privately with local release evidence.
Generated build files and local release caches are not public source. Compatibility/load/fault/restore qualification, dependency and
license review, and an approved distribution remain release gates.

## License

Apache License 2.0 (`Apache-2.0`). See [COPYING](COPYING). Existing source copyright notices
are retained. Bundled third-party dependencies retain their respective licenses.


Release preparation, isolated build commands and outstanding publication gates
are documented in [RELEASING.md](RELEASING.md). See
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for dependency attribution,
[SECURITY.md](SECURITY.md) for vulnerability reporting, and
[CONTRIBUTING.md](CONTRIBUTING.md) for development checks.
