#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source ci/release_env.sh
mkdir -p .release-work/evidence build/release
python3 ci/fetch_audit_tools.py
.release-work/tools/gitleaks dir . --config .gitleaks.toml --redact \
  --report-format json --report-path .release-work/evidence/secret-scan.json
plugin_version="$(cat VERSION)"
.release-work/tools/syft scan "file:build/distributions/nf-oracle-$plugin_version.zip" -q \
  -o "cyclonedx-json=build/release/nf-oracle-$plugin_version.cdx.json"
GRYPE_DB_CACHE_DIR="$PWD/.release-work/grype-db" GRYPE_CHECK_FOR_APP_UPDATE=false \
  .release-work/tools/grype "sbom:build/release/nf-oracle-$plugin_version.cdx.json" \
  --fail-on high -o json > .release-work/evidence/jvm-vulnerabilities.json
vuln_version="$(python3 -c 'import json; print(json.load(open("ci/audit-tools.json"))["govulncheck"])')"
go install "golang.org/x/vuln/cmd/govulncheck@$vuln_version"
(cd agent && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 \
  ../.release-work/go-path/bin/govulncheck -json ./...) \
  > .release-work/evidence/go-vulnerabilities-linux-amd64.jsonstream
for arch in amd64 arm64; do
  .release-work/tools/syft scan "file:agent/build/nxf-oci-agent-linux-$arch" -q \
    -o "cyclonedx-json=build/release/nxf-oci-agent-linux-$arch.cdx.json"
done
python3 ci/bundle_release.py
