// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"math"
	"testing"
)

func TestScratchCapacityAndMinimum(t *testing.T) {
	p := ScratchPolicy{Backend: "local", ReserveBytes: 5 << 30}
	m := Manifest{Bootstrap: Object{Size: 1 << 20}, Inputs: []Object{{Size: 20 << 30}}}
	c := ScratchCapacity{Filesystem: "overlay", TotalBytes: 949 << 30, AvailableBytes: 896 << 30, InodesAvailable: 100}
	got, err := evaluateScratch(p, m, c)
	if err != nil || got.RequiredBytes != (25<<30)+(1<<20) {
		t.Fatalf("%+v %v", got, err)
	}
	c.AvailableBytes = 24 << 30
	if _, err = evaluateScratch(p, m, c); err == nil {
		t.Fatal("accepted insufficient staged-input headroom")
	}
	p.MinFreeBytes = 900 << 30
	c.AvailableBytes = 896 << 30
	if _, err = evaluateScratch(p, m, c); err == nil {
		t.Fatal("ignored absolute floor")
	}
}
func TestScratchRejectsSharedMemoryAndUnknownFilesystems(t *testing.T) {
	for _, fs := range []string{"nfs", "nfs4", "tmpfs", "unavailable"} {
		if _, err := evaluateScratch(ScratchPolicy{Backend: "local"}, Manifest{}, ScratchCapacity{Filesystem: fs, AvailableBytes: 100, InodesAvailable: 1}); err == nil {
			t.Fatalf("accepted %s", fs)
		}
	}
	if _, err := evaluateScratch(ScratchPolicy{}, Manifest{}, ScratchCapacity{Filesystem: "xfs", AvailableBytes: 100}); err == nil {
		t.Fatal("ignored exhausted inodes")
	}
}
func TestScratchAccountingOverflow(t *testing.T) {
	if _, err := requiredScratchBytes(ScratchPolicy{ReserveBytes: 1}, Manifest{Inputs: []Object{{Size: math.MaxInt64}}}); err == nil {
		t.Fatal("overflow accepted")
	}
	if _, err := requiredScratchBytes(ScratchPolicy{}, Manifest{Inputs: []Object{{Size: -1}}}); err == nil {
		t.Fatal("negative size accepted")
	}
}
func TestScratchEnvironment(t *testing.T) {
	t.Setenv("NXF_OCI_SCRATCH_BACKEND", "local")
	t.Setenv("NXF_OCI_SCRATCH_RESERVE_BYTES", "5368709120")
	t.Setenv("NXF_OCI_SCRATCH_MIN_FREE_BYTES", "0")
	if p, err := scratchFromEnv(); err != nil || p.ReserveBytes != 5<<30 {
		t.Fatalf("%+v %v", p, err)
	}
	t.Setenv("NXF_OCI_SCRATCH_MIN_FREE_BYTES", "-1")
	if _, err := scratchFromEnv(); err == nil {
		t.Fatal("negative free floor accepted")
	}
	t.Setenv("NXF_OCI_SCRATCH_MIN_FREE_BYTES", "0")
	t.Setenv("NXF_OCI_SCRATCH_BACKEND", "typo")
	if _, err := scratchFromEnv(); err == nil {
		t.Fatal("unknown backend accepted")
	}
}
