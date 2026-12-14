# Security

The current release is experimental. No production support or independent
security certification is implied by registry publication.

Do not include credentials, private keys, access tokens, patient/sample data or
unredacted controller logs in public issues. Share a minimal redacted reproducer
and the plugin/agent/Nextflow/Java versions.

Before the first public release, the repository owner must enable GitHub private
vulnerability reporting or publish a monitored private reporting contact here.
No public reporting endpoint has been configured by this source preparation.
Until that owner action is complete, privately contact the repository owner to
arrange secure disclosure; do not publish vulnerability details in an issue.

Supported versions and response commitments must be declared by the maintainer.
Only combinations validated in the release evidence should be advertised.

Release checks include source-secret scanning, JVM dependency vulnerability
analysis, Go call-reachability analysis, dependency/license inventories and
SBOMs. Scanner results require review: a module-level match is different from a
reachable vulnerable function. Missing scans, stale databases and unreviewed
findings must remain visible release gates.
