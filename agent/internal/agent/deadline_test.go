package agent

import (
	"context"
	"encoding/json"
	"testing"
	"time"
)

func TestCommandDeadlineStagesDiagnosticsAndPublishesFailure(t *testing.T) {
	store, uri := taskFixture(t, "#!/bin/bash\ntrap '' TERM\necho started > .command.out\nsleep 60\n")
	location, _ := ParseObjectURI(uri)
	var manifest Manifest
	if err := json.Unmarshal(store.objects[objectKey(location)], &manifest); err != nil {
		t.Fatal(err)
	}
	manifest.SchemaVersion = 2
	manifest.Execution = &ExecutionPolicy{MaxCommandSeconds: 1, TerminationGraceSeconds: 1, StageTimeoutSeconds: 10}
	data, _ := json.Marshal(manifest)
	store.objects[objectKey(location)] = data
	start := time.Now()
	if code := testRunner(t, store).Run(context.Background(), uri, nil); code != 124 {
		t.Fatalf("expected timeout 124, got %d", code)
	}
	if time.Since(start) > 8*time.Second {
		t.Fatal("command process group was not terminated promptly")
	}
	assertCompletion(t, store, "COMPLETE", "EXECUTION_TIMEOUT", 124)
}

func TestDeadlineCannotBeSilentlyEnabledOnLegacyManifest(t *testing.T) {
	store, uri := taskFixture(t, "#!/bin/bash\nexit 0\n")
	location, _ := ParseObjectURI(uri)
	var m Manifest
	_ = json.Unmarshal(store.objects[objectKey(location)], &m)
	m.Execution = &ExecutionPolicy{MaxCommandSeconds: 1, TerminationGraceSeconds: 1}
	if m.Validate() == nil {
		t.Fatal("schema 1 must reject execution policy")
	}
	m.SchemaVersion = 2
	if err := m.Validate(); err != nil {
		t.Fatal(err)
	}
	m.Execution.MaxCommandSeconds = 0
	if m.Validate() == nil {
		t.Fatal("schema 2 must reject unbounded command time")
	}
}
