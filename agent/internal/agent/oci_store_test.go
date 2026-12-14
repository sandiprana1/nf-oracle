// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"net"
	"os"
	"testing"

	"github.com/oracle/oci-go-sdk/v65/common/auth"
)

func TestBatchRegionFallback(t *testing.T) {
	t.Setenv(auth.ResourcePrincipalRegionEnvVar, "")
	t.Setenv("NXF_OCI_REGION", "us-ashburn-1")

	if err := applyBatchRegionFallback(); err != nil {
		t.Fatal(err)
	}
	if got := os.Getenv(auth.ResourcePrincipalRegionEnvVar); got != "us-ashburn-1" {
		t.Fatalf("expected Batch region fallback, got %q", got)
	}
}

func TestNormalizeDNSServer(t *testing.T) {
	tests := map[string]string{
		"169.254.169.254":         "169.254.169.254:53",
		"169.254.169.254:54":      "169.254.169.254:54",
		"fd00:00c1::a9fe:a9fe":    "[fd00:c1::a9fe:a9fe]:53",
		"[fd00:c1::a9fe:a9fe]:54": "[fd00:c1::a9fe:a9fe]:54",
	}
	for input, expected := range tests {
		t.Run(input, func(t *testing.T) {
			actual, err := normalizeDNSServer(input)
			if err != nil {
				t.Fatal(err)
			}
			if actual != expected {
				t.Fatalf("expected %q, got %q", expected, actual)
			}
		})
	}
}

func TestNormalizeDNSServerRejectsInvalidValues(t *testing.T) {
	for _, value := range []string{"resolver.example.com", "169.254.169.254:0", "169.254.169.254:70000"} {
		t.Run(value, func(t *testing.T) {
			if _, err := normalizeDNSServer(value); err == nil {
				t.Fatalf("expected %q to be rejected", value)
			}
		})
	}
}

func TestApplyDNSResolverOverride(t *testing.T) {
	previous := net.DefaultResolver
	t.Cleanup(func() { net.DefaultResolver = previous })
	t.Setenv("NXF_OCI_DNS_SERVER", "169.254.169.254:53")

	if err := applyDNSResolverOverride(); err != nil {
		t.Fatal(err)
	}
	if !net.DefaultResolver.PreferGo || net.DefaultResolver.Dial == nil {
		t.Fatal("expected an explicit Go DNS resolver")
	}
}

func TestBatchRegionFallbackPreservesInjectedRegion(t *testing.T) {
	t.Setenv(auth.ResourcePrincipalRegionEnvVar, "us-phoenix-1")
	t.Setenv("NXF_OCI_REGION", "us-ashburn-1")

	if err := applyBatchRegionFallback(); err != nil {
		t.Fatal(err)
	}
	if got := os.Getenv(auth.ResourcePrincipalRegionEnvVar); got != "us-phoenix-1" {
		t.Fatalf("expected injected region to be preserved, got %q", got)
	}
}
