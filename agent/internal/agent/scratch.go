// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"encoding/json"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strconv"
	"syscall"
)

type ScratchPolicy struct {
	Backend                    string
	ReserveBytes, MinFreeBytes int64
}
type ScratchCapacity struct {
	Backend         string `json:"backend"`
	Filesystem      string `json:"filesystem"`
	TotalBytes      uint64 `json:"total_bytes"`
	AvailableBytes  uint64 `json:"available_bytes"`
	InodesAvailable uint64 `json:"inodes_available"`
	RequiredBytes   int64  `json:"required_bytes"`
}

func scratchFromEnv() (ScratchPolicy, error) {
	p := ScratchPolicy{Backend: os.Getenv("NXF_OCI_SCRATCH_BACKEND"), ReserveBytes: 5 << 30}
	if p.Backend == "" {
		p.Backend = "shared"
	}
	if p.Backend != "local" && p.Backend != "shared" {
		return p, fmt.Errorf("NXF_OCI_SCRATCH_BACKEND must be local or shared")
	}
	for key, target := range map[string]*int64{"NXF_OCI_SCRATCH_RESERVE_BYTES": &p.ReserveBytes, "NXF_OCI_SCRATCH_MIN_FREE_BYTES": &p.MinFreeBytes} {
		if raw := os.Getenv(key); raw != "" {
			v, e := strconv.ParseInt(raw, 10, 64)
			if e != nil || v < 0 {
				return p, fmt.Errorf("%s must be a nonnegative byte count", key)
			}
			*target = v
		}
	}
	return p, nil
}
func requiredScratchBytes(p ScratchPolicy, m Manifest) (int64, error) {
	n := p.ReserveBytes
	if n < 0 || p.MinFreeBytes < 0 {
		return 0, fmt.Errorf("negative scratch policy")
	}
	for _, obj := range append([]Object{m.Bootstrap}, m.Inputs...) {
		if obj.Size < 0 || obj.Size > math.MaxInt64-n {
			return 0, fmt.Errorf("staged input sizes exceed scratch accounting range")
		}
		n += obj.Size
	}
	if p.MinFreeBytes > n {
		n = p.MinFreeBytes
	}
	return n, nil
}
func evaluateScratch(p ScratchPolicy, m Manifest, c ScratchCapacity) (ScratchCapacity, error) {
	c.Backend = p.Backend
	required, err := requiredScratchBytes(p, m)
	if err != nil {
		return c, err
	}
	c.RequiredBytes = required
	switch c.Filesystem {
	case "overlay", "ext4", "xfs", "btrfs", "zfs", "f2fs":
	default:
		return c, fmt.Errorf("local scratch requires a disk-backed filesystem; observed %s. Remove shared/tmpfs mounts or choose the matching scratch backend", c.Filesystem)
	}
	if c.AvailableBytes < uint64(required) {
		return c, fmt.Errorf("insufficient local scratch: available=%d bytes, required-at-start=%d bytes (known staged inputs plus reserve, or configured minimum). Fleet disk is boot-volume size, not free scratch. Increase the fleet disk (maximum 1000 GB) or reduce the working set; host growth is managed outside this non-root container", c.AvailableBytes, required)
	}
	if c.InodesAvailable == 0 {
		return c, fmt.Errorf("local scratch has no available inodes")
	}
	return c, nil
}
func (r *Runner) checkScratch(root string, m Manifest) error {
	if r.scratchError != nil {
		return r.scratchError
	}
	if r.Scratch.Backend != "local" {
		return nil
	}
	kind := scratchFilesystem(root, readBounded("/proc/self/mountinfo"))
	// Reject a misconfigured shared mount before issuing a potentially blocking NFS statfs.
	switch kind {
	case "overlay", "ext4", "xfs", "btrfs", "zfs", "f2fs":
	default:
		_, err := evaluateScratch(r.Scratch, m, ScratchCapacity{Filesystem: kind})
		return err
	}
	var fs syscall.Statfs_t
	if err := syscall.Statfs(root, &fs); err != nil {
		return fmt.Errorf("inspect local scratch: %w", err)
	}
	c := ScratchCapacity{Filesystem: kind, TotalBytes: fs.Blocks * uint64(fs.Bsize), AvailableBytes: fs.Bavail * uint64(fs.Bsize), InodesAvailable: fs.Ffree}
	checked, err := evaluateScratch(r.Scratch, m, c)
	data, _ := json.Marshal(checked)
	if writeErr := os.WriteFile(filepath.Join(root, ".nf-oci-scratch-capacity.json"), data, 0o600); writeErr != nil {
		return writeErr
	}
	fmt.Fprintf(os.Stderr, "local scratch: filesystem=%s total=%d available=%d required-at-start=%d bytes; no host resize attempted\n", checked.Filesystem, checked.TotalBytes, checked.AvailableBytes, checked.RequiredBytes)
	return err
}
