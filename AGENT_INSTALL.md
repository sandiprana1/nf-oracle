# Installing the OCI task agent

The JVM plugin runs on the Nextflow controller. The Linux agent runs inside each
prepared Batch task image; it is not installed by downloading the JVM plugin.

1. Download the archive matching the task architecture, not the controller:
   `amd64` for supported x86 fleets or `arm64` for supported Arm fleets.
2. Verify `SHA256SUMS` from the trusted release. Checksums detect corruption;
   authenticate the release origin separately.
3. Extract the archive into a temporary build directory and retain its licensing
   materials with the image/distribution.
4. Add `nxf-oci-agent` to the image at `/opt/nextflow/bin/nxf-oci-agent`, mode 0755.
   The task identity must be able to execute it. Use a non-root Task Environment,
   the intended scratch backend, and a writable task directory.
5. On matching Linux architecture, run `nxf-oci-agent version` and confirm it
   matches the plugin's reviewed release tuple in `runtime-release.json`.
6. Push the prepared image to regional OCIR; configure the matching digest-pinned
   image and Task Environment. Updating a binary on the controller does not
   update existing task images or Task Environments.

For local worker scratch, do not mount NFS over `/tmp`. A fleet's configured disk
size is not a guarantee of free container space. Validate available storage and
initialization on the selected fleet. For shared scratch, validate its mount,
identity and cleanup separately.

Go is needed to build the agent, not to execute the static Linux release binary.
