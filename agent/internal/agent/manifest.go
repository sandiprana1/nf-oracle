// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"path/filepath"
	"strings"
)

const SchemaVersion = 1

type Object struct {
	URI      string `json:"uri"`
	Path     string `json:"path,omitempty"`
	Size     int64  `json:"size"`
	Checksum string `json:"checksum,omitempty"`
}

type Manifest struct {
	SchemaVersion int      `json:"schemaVersion"`
	RunID         string   `json:"runId"`
	TaskHash      string   `json:"taskHash"`
	AttemptID     string   `json:"attemptId"`
	WorkURI       string   `json:"workUri"`
	CompletionURI string   `json:"completionUri"`
	Bootstrap     Object   `json:"bootstrap"`
	Inputs        []Object `json:"inputs"`
	Outputs       struct {
		Include []string `json:"include"`
	} `json:"outputs"`
	Execution *ExecutionPolicy `json:"execution,omitempty"`
}

// Schema 2 is opt-in so old agents reject, rather than ignore, deadlines.
type ExecutionPolicy struct {
	MaxCommandSeconds       int64 `json:"maxCommandSeconds"`
	TerminationGraceSeconds int64 `json:"terminationGraceSeconds"`
	StageTimeoutSeconds     int64 `json:"stageTimeoutSeconds"`
}

type Completion struct {
	SchemaVersion   int      `json:"schemaVersion"`
	RunID           string   `json:"runId"`
	TaskHash        string   `json:"taskHash"`
	AttemptID       string   `json:"attemptId"`
	ProcessExitCode int      `json:"processExitCode"`
	StagingStatus   string   `json:"stagingStatus"`
	FailureType     string   `json:"failureType,omitempty"`
	Message         string   `json:"message,omitempty"`
	Outputs         []Object `json:"outputs"`
}

func ParseManifest(data []byte) (Manifest, error) {
	var manifest Manifest
	if err := json.Unmarshal(data, &manifest); err != nil {
		return Manifest{}, fmt.Errorf("decode task manifest: %w", err)
	}
	if err := manifest.Validate(); err != nil {
		return Manifest{}, err
	}
	return manifest, nil
}

func (m Manifest) Validate() error {
	if m.SchemaVersion != SchemaVersion && m.SchemaVersion != 2 {
		return fmt.Errorf("unsupported manifest schemaVersion %d; expected %d", m.SchemaVersion, SchemaVersion)
	}
	if m.SchemaVersion == 2 && (m.Execution == nil || m.Execution.MaxCommandSeconds < 1 || m.Execution.TerminationGraceSeconds < 1 || m.Execution.TerminationGraceSeconds > 300 || m.Execution.StageTimeoutSeconds < 0 || m.Execution.MaxCommandSeconds > 31536000 || m.Execution.StageTimeoutSeconds > 31536000) {
		return fmt.Errorf("invalid schema 2 execution deadlines (positive command limit, grace 1-300 seconds, maximum one year)")
	}
	if m.SchemaVersion == 1 && m.Execution != nil {
		return fmt.Errorf("execution policy requires manifest schema 2")
	}
	for name, value := range map[string]string{
		"runId": m.RunID, "taskHash": m.TaskHash, "attemptId": m.AttemptID,
		"workUri": m.WorkURI, "completionUri": m.CompletionURI, "bootstrap.uri": m.Bootstrap.URI,
	} {
		if strings.TrimSpace(value) == "" {
			return fmt.Errorf("manifest field %s is required", name)
		}
	}
	for name, value := range map[string]string{
		"workUri": m.WorkURI, "completionUri": m.CompletionURI, "bootstrap.uri": m.Bootstrap.URI,
	} {
		if _, err := ParseObjectURI(value); err != nil {
			return fmt.Errorf("manifest field %s: %w", name, err)
		}
	}
	if m.Bootstrap.Size < 0 {
		return fmt.Errorf("bootstrap size cannot be negative")
	}
	if err := validateChecksum(m.Bootstrap.Checksum, true); err != nil {
		return fmt.Errorf("bootstrap checksum: %w", err)
	}
	seen := make(map[string]struct{}, len(m.Inputs))
	for i, input := range m.Inputs {
		if _, err := ParseObjectURI(input.URI); err != nil {
			return fmt.Errorf("input %d URI: %w", i, err)
		}
		if !safeRelative(input.Path) {
			return fmt.Errorf("input %d path is not safe and relative: %q", i, input.Path)
		}
		if input.Size < 0 {
			return fmt.Errorf("input %d size cannot be negative", i)
		}
		if err := validateChecksum(input.Checksum, false); err != nil {
			return fmt.Errorf("input %d checksum: %w", i, err)
		}
		if _, ok := seen[input.Path]; ok {
			return fmt.Errorf("duplicate input path %q", input.Path)
		}
		seen[input.Path] = struct{}{}
	}
	return nil
}

func validateChecksum(value string, required bool) error {
	if value == "" && !required {
		return nil
	}
	if !strings.HasPrefix(value, "sha256:") {
		return fmt.Errorf("expected sha256:<64 lowercase-or-uppercase hex characters>")
	}
	digest := strings.TrimPrefix(value, "sha256:")
	decoded, err := hex.DecodeString(digest)
	if err != nil || len(decoded) != sha256.Size {
		return fmt.Errorf("expected sha256:<64 lowercase-or-uppercase hex characters>")
	}
	return nil
}

func safeRelative(value string) bool {
	if value == "" || filepath.IsAbs(value) || strings.Contains(value, "\\") {
		return false
	}
	clean := filepath.Clean(value)
	return clean == value && clean != "." && clean != ".." && !strings.HasPrefix(clean, ".."+string(filepath.Separator))
}
