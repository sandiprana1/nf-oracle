// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"os"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"
)

type memoryStore struct {
	mu       sync.Mutex
	objects  map[string][]byte
	puts     []string
	getFails map[string]int
	putFails map[string]int
}

func newMemoryStore() *memoryStore {
	return &memoryStore{objects: map[string][]byte{}, getFails: map[string]int{}, putFails: map[string]int{}}
}

func objectKey(location ObjectURI) string { return location.Bucket + "/" + location.Key }

func (s *memoryStore) Get(_ context.Context, location ObjectURI) (io.ReadCloser, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	key := objectKey(location)
	if s.getFails[key] > 0 {
		s.getFails[key]--
		return nil, errors.New("injected get failure")
	}
	data, ok := s.objects[key]
	if !ok {
		return nil, os.ErrNotExist
	}
	return io.NopCloser(bytes.NewReader(append([]byte(nil), data...))), nil
}

func (s *memoryStore) Put(_ context.Context, location ObjectURI, body io.ReadCloser, _ int64, _ string) error {
	defer body.Close()
	s.mu.Lock()
	defer s.mu.Unlock()
	key := objectKey(location)
	s.puts = append(s.puts, key)
	if s.putFails[key] > 0 {
		s.putFails[key]--
		return errors.New("injected put failure")
	}
	data, err := io.ReadAll(body)
	if err != nil {
		return err
	}
	s.objects[key] = data
	return nil
}

func TestRunnerSuccessPublishesCompletionLast(t *testing.T) {
	store, manifestURI := taskFixture(t, `#!/bin/bash
set -e
cat input/data.txt > result.txt
echo stdout > .command.out
echo stderr > .command.err
echo 0 > .exitcode
`)
	store.getFails["bucket/work/bootstrap.tar.gz"] = 1
	runner := testRunner(t, store)
	if code := runner.Run(context.Background(), manifestURI, nil); code != 0 {
		t.Fatalf("unexpected exit code %d", code)
	}
	if got := string(store.objects["bucket/work/result.txt"]); got != "input-data" {
		t.Fatalf("unexpected staged output %q", got)
	}
	assertCompletion(t, store, "COMPLETE", "", 0)
	if last := store.puts[len(store.puts)-1]; last != "bucket/work/attempts/a1/complete.json" {
		t.Fatalf("completion was not published last: %v", store.puts)
	}
}

func TestRunnerStagesDirectoryOutputsRecursively(t *testing.T) {
	store, manifestURI := taskFixture(t, `#!/bin/bash
set -e
mkdir -p salmon/nested empty
echo index > salmon/info.json
echo data > salmon/nested/data.bin
echo ignored > unrelated.txt
`)
	var manifest Manifest
	if err := json.Unmarshal(store.objects["bucket/work/task.json"], &manifest); err != nil {
		t.Fatal(err)
	}
	manifest.Outputs.Include = []string{"salmon", "empty"}
	store.objects["bucket/work/task.json"], _ = json.Marshal(manifest)

	runner := testRunner(t, store)
	if code := runner.Run(context.Background(), manifestURI, nil); code != 0 {
		t.Fatalf("unexpected exit code %d", code)
	}
	for _, key := range []string{
		"bucket/work/salmon/",
		"bucket/work/salmon/info.json",
		"bucket/work/salmon/nested/",
		"bucket/work/salmon/nested/data.bin",
		"bucket/work/empty/",
	} {
		if _, ok := store.objects[key]; !ok {
			t.Errorf("staged directory output is missing %q", key)
		}
	}
	if _, ok := store.objects["bucket/work/unrelated.txt"]; ok {
		t.Error("unmatched file was staged")
	}
	assertCompletion(t, store, "COMPLETE", "", 0)
}

func TestRunnerDereferencesSymlinkedFileOutputs(t *testing.T) {
	store, manifestURI := taskFixture(t, `#!/bin/bash
set -e
mkdir -p input_index star
echo chromosome-index > input_index/chrName.txt
ln -s "$(pwd)/input_index/chrName.txt" star/chrName.txt
`)
	var manifest Manifest
	if err := json.Unmarshal(store.objects["bucket/work/task.json"], &manifest); err != nil {
		t.Fatal(err)
	}
	manifest.Outputs.Include = []string{"star"}
	store.objects["bucket/work/task.json"], _ = json.Marshal(manifest)

	runner := testRunner(t, store)
	if code := runner.Run(context.Background(), manifestURI, nil); code != 0 {
		t.Fatalf("unexpected exit code %d", code)
	}
	if got := string(store.objects["bucket/work/star/chrName.txt"]); got != "chromosome-index\n" {
		t.Fatalf("unexpected staged symlink target %q", got)
	}
	assertCompletion(t, store, "COMPLETE", "", 0)
}

func TestRunnerPreservesProcessExit(t *testing.T) {
	store, manifestURI := taskFixture(t, `#!/bin/bash
echo bad > .command.err
echo 42 > .exitcode
exit 42
`)
	runner := testRunner(t, store)
	if code := runner.Run(context.Background(), manifestURI, nil); code != 42 {
		t.Fatalf("expected exit 42, got %d", code)
	}
	assertCompletion(t, store, "COMPLETE", "PROCESS_FAILED", 42)
}

func TestRunnerClassifiesChecksumMismatch(t *testing.T) {
	store, manifestURI := taskFixture(t, "#!/bin/bash\nexit 0\n")
	var manifest Manifest
	if err := json.Unmarshal(store.objects["bucket/work/task.json"], &manifest); err != nil {
		t.Fatal(err)
	}
	manifest.Inputs[0].Checksum = "sha256:" + strings.Repeat("0", 64)
	store.objects["bucket/work/task.json"], _ = json.Marshal(manifest)
	runner := testRunner(t, store)
	if code := runner.Run(context.Background(), manifestURI, nil); code != 70 {
		t.Fatalf("expected stage-in failure, got %d", code)
	}
	assertCompletion(t, store, "FAILED", "STAGE_IN_FAILED", 125)
}

func TestRunnerClassifiesStageOutFailure(t *testing.T) {
	store, manifestURI := taskFixture(t, `#!/bin/bash
echo output > result.txt
exit 0
`)
	store.putFails["bucket/work/result.txt"] = 2
	runner := testRunner(t, store)
	if code := runner.Run(context.Background(), manifestURI, nil); code != 74 {
		t.Fatalf("expected stage-out failure, got %d", code)
	}
	assertCompletion(t, store, "FAILED", "STAGE_OUT_FAILED", 0)
	if last := store.puts[len(store.puts)-1]; last != "bucket/work/attempts/a1/complete.json" {
		t.Fatalf("failure completion was not last: %v", store.puts)
	}
}

func TestRunnerForwardsTerminationSignal(t *testing.T) {
	store, manifestURI := taskFixture(t, `#!/bin/bash
trap 'exit 143' TERM
while true; do sleep 0.05; done
`)
	runner := testRunner(t, store)
	signals := make(chan os.Signal, 1)
	go func() {
		time.Sleep(100 * time.Millisecond)
		signals <- os.Signal(syscall.SIGTERM)
	}()
	code := runner.Run(context.Background(), manifestURI, signals)
	if code == 0 {
		t.Fatal("expected signal to terminate the wrapper")
	}
	assertCompletion(t, store, "COMPLETE", "PROCESS_FAILED", code)
}

func testRunner(t *testing.T, store *memoryStore) *Runner {
	t.Helper()
	return &Runner{
		Store: store, Transfers: 2, WorkRoot: t.TempDir(),
		Retry: RetryPolicy{Attempts: 2, Base: time.Microsecond, Max: time.Microsecond},
	}
}

func TestScratchOwnershipAndCleanupAfterSuccessOrStagingFailure(t *testing.T) {
	for _, failStage := range []bool{false, true} {
		store, uri := taskFixture(t, "#!/bin/bash\nset -e\ntest -s .nf-oci-scratch.json\necho done > result.txt\n")
		if failStage {
			delete(store.objects, "inputs/data.txt")
		}
		runner := testRunner(t, store)
		code := runner.Run(context.Background(), uri, nil)
		if (code != 0) != failStage {
			t.Fatalf("unexpected result: exit %d, staging failure %v", code, failStage)
		}
		entries, err := os.ReadDir(runner.WorkRoot)
		if err != nil || len(entries) != 0 {
			t.Fatalf("task scratch was retained after agent exit: %v, %v", entries, err)
		}
	}
}

func taskFixture(t *testing.T, wrapper string) (*memoryStore, string) {
	t.Helper()
	store := newMemoryStore()
	bootstrap := makeBootstrap(t, wrapper)
	store.objects["bucket/work/bootstrap.tar.gz"] = bootstrap
	store.objects["inputs/data.txt"] = []byte("input-data")
	digest := sha256.Sum256(bootstrap)
	manifest := Manifest{
		SchemaVersion: SchemaVersion,
		RunID:         "run-1", TaskHash: "ab/cd", AttemptID: "a1",
		WorkURI:       "oci://bucket/work",
		CompletionURI: "oci://bucket/work/attempts/a1/complete.json",
		Bootstrap:     Object{URI: "oci://bucket/work/bootstrap.tar.gz", Size: int64(len(bootstrap)), Checksum: "sha256:" + hex.EncodeToString(digest[:])},
		Inputs:        []Object{{URI: "oci://inputs/data.txt", Path: "input/data.txt", Size: 10}},
	}
	manifest.Outputs.Include = []string{"result.txt"}
	data, err := json.Marshal(manifest)
	if err != nil {
		t.Fatal(err)
	}
	store.objects["bucket/work/task.json"] = data
	return store, "oci://bucket/work/task.json"
}

func makeBootstrap(t *testing.T, wrapper string) []byte {
	t.Helper()
	var result bytes.Buffer
	gzipWriter := gzip.NewWriter(&result)
	tarWriter := tar.NewWriter(gzipWriter)
	header := &tar.Header{Name: ".command.run", Mode: 0o700, Size: int64(len(wrapper)), Typeflag: tar.TypeReg}
	if err := tarWriter.WriteHeader(header); err != nil {
		t.Fatal(err)
	}
	if _, err := tarWriter.Write([]byte(wrapper)); err != nil {
		t.Fatal(err)
	}
	if err := tarWriter.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gzipWriter.Close(); err != nil {
		t.Fatal(err)
	}
	return result.Bytes()
}

func assertCompletion(t *testing.T, store *memoryStore, staging, failure string, exit int) Completion {
	t.Helper()
	data, ok := store.objects["bucket/work/attempts/a1/complete.json"]
	if !ok {
		t.Fatal("completion manifest missing")
	}
	var completion Completion
	if err := json.Unmarshal(data, &completion); err != nil {
		t.Fatal(err)
	}
	if completion.StagingStatus != staging || completion.FailureType != failure || completion.ProcessExitCode != exit {
		t.Fatalf("unexpected completion: %#v", completion)
	}
	return completion
}
