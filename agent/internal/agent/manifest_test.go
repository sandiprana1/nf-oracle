// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"crypto/sha256"
	"encoding/hex"
	"strings"
	"testing"
)

func TestParseObjectURI(t *testing.T) {
	got, err := ParseObjectURI("oci://my-bucket/a%20b/file.txt")
	if err != nil {
		t.Fatal(err)
	}
	if got.Bucket != "my-bucket" || got.Key != "a b/file.txt" {
		t.Fatalf("unexpected URI: %#v", got)
	}
	for _, value := range []string{"s3://bucket/key", "oci:///key", "oci://bucket", "oci://user@bucket/key", "oci://bucket/key?x=1"} {
		if _, err := ParseObjectURI(value); err == nil {
			t.Errorf("expected %q to be rejected", value)
		}
	}
}

func TestManifestValidation(t *testing.T) {
	digest := sha256.Sum256([]byte("bootstrap"))
	valid := `{
      "schemaVersion":1,
      "runId":"run-1","taskHash":"ab/cd","attemptId":"1-current",
      "workUri":"oci://bucket/work/ab/cd",
      "completionUri":"oci://bucket/work/ab/cd/attempts/1-current/complete.json",
      "bootstrap":{"uri":"oci://bucket/work/bootstrap.tar.gz","size":12,"checksum":"sha256:` + hex.EncodeToString(digest[:]) + `"},
      "inputs":[{"uri":"oci://inputs/data.txt","path":"nested/data.txt","size":3}],
      "outputs":{"include":["*.txt"]}
    }`
	manifest, err := ParseManifest([]byte(valid))
	if err != nil {
		t.Fatal(err)
	}
	if manifest.AttemptID != "1-current" || len(manifest.Inputs) != 1 {
		t.Fatalf("unexpected manifest: %#v", manifest)
	}

	cases := map[string]string{
		"schema":      strings.Replace(valid, `"schemaVersion":1`, `"schemaVersion":2`, 1),
		"traversal":   strings.Replace(valid, `"path":"nested/data.txt"`, `"path":"../secret"`, 1),
		"duplicate":   strings.Replace(valid, `]`, `,{"uri":"oci://inputs/other","path":"nested/data.txt","size":1}]`, 1),
		"credentials": strings.Replace(valid, `oci://inputs/data.txt`, `oci://user:password@inputs/data.txt`, 1),
	}
	for name, document := range cases {
		t.Run(name, func(t *testing.T) {
			if _, err := ParseManifest([]byte(document)); err == nil {
				t.Fatal("expected invalid manifest")
			}
		})
	}
}

func TestJoinObjectURIEncodesPaths(t *testing.T) {
	got, err := JoinObjectURI("oci://bucket/work%20area", "nested/result file.txt")
	if err != nil {
		t.Fatal(err)
	}
	if got != "oci://bucket/work%20area/nested/result%20file.txt" {
		t.Fatalf("unexpected joined URI %q", got)
	}
}

func TestJoinObjectURIPreservesDirectoryMarker(t *testing.T) {
	got, err := JoinObjectURI("oci://bucket/work", "salmon/")
	if err != nil {
		t.Fatal(err)
	}
	if got != "oci://bucket/work/salmon/" {
		t.Fatalf("unexpected URI: %s", got)
	}
}
