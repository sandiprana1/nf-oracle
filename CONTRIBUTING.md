# Contributing

This repository contains the standalone `nf-oracle` plugin and its task agent.
It does not depend on a parent Nextflow checkout, portal, Terraform or RM stack.

Use Java 25, Python 3.9 or later and the checked-in Gradle wrapper. Go requirements
are recorded in `runtime-release.json`; use the pinned release Go toolchain for
release binaries. The first build requires access to public dependency servers.

From the project root:

```bash
source ci/release_env.sh
./gradlew test verifyPluginPackage --no-daemon
python3 -m unittest discover -s ci -p 'test_*.py'
(cd agent && go test -race ./... && go vet ./...)
```

The environment script confines writable caches and temporary files to the
ignored `.release-work/` directory. It does not change your home directory or
install tools system-wide. Avoid `make install` for release qualification; it
can install into your normal Nextflow plugin directory.

Dependency locks are stored per tested Nextflow baseline under `gradle/locks/`.
Changes to dependencies require a reviewed lock refresh, regenerated license
inventory, SBOM and vulnerability scan. `ci/license_inventory.py` downloads
upstream public metadata; `ci/check_licenses.py` checks the retained evidence
without requiring a license service. Multiple declared license choices are not
selected automatically.

Unit tests do not launch OCI jobs. `integrationTest` and `validation/` workflows
are explicit cloud tests and can incur charges. Use an isolated Nextflow home,
a dedicated prefix and prepared non-root task images. Preserve evidence before
cleaning up test jobs, objects and any temporary image/environment.

Never commit credentials, test resource IDs, private logs, build caches or
compiled artifacts. See `SECURITY.md` for security-reporting requirements.
