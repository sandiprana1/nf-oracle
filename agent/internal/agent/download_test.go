// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/oracle/oci-go-sdk/v65/common"
	"github.com/oracle/oci-go-sdk/v65/objectstorage"
)

type unsignedTestRequest struct{}

func (unsignedTestRequest) Sign(*http.Request) error { return nil }

// Exercise the real OCI SDK and HTTP framing, including responses that end
// before Content-Length. No cloud credentials or live service are required.
type rangeFixture struct {
	mu       sync.Mutex
	data     []byte
	ranges   []string
	heads    int
	etag     string
	version  string
	store    *OCIStore
	response func(http.ResponseWriter, *http.Request, int64, int64, int) bool
}

func newRangeFixture(t *testing.T) *rangeFixture {
	t.Helper()
	f := &rangeFixture{data: []byte("abcdefghijklmnopqrstuvw"), etag: "etag-1", version: "version-1"}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, request *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		w.Header().Set("ETag", f.etag)
		if f.version != "" {
			w.Header().Set("version-id", f.version)
		}
		if request.Method == http.MethodHead {
			f.heads++
			w.Header().Set("Content-Length", strconv.Itoa(len(f.data)))
			return
		}
		f.ranges = append(f.ranges, request.Header.Get("Range"))
		if request.Header.Get("If-Match") != f.etag || request.URL.Query().Get("versionId") != f.version {
			w.WriteHeader(http.StatusPreconditionFailed)
			return
		}
		var start, end int64
		if n, _ := fmt.Sscanf(request.Header.Get("Range"), "bytes=%d-%d", &start, &end); n != 2 || start < 0 || end >= int64(len(f.data)) || end < start {
			w.WriteHeader(http.StatusRequestedRangeNotSatisfiable)
			return
		}
		w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, len(f.data)))
		w.Header().Set("Content-Length", strconv.FormatInt(end-start+1, 10))
		if f.response != nil && f.response(w, request, start, end, len(f.ranges)) {
			return
		}
		w.WriteHeader(http.StatusPartialContent)
		_, _ = w.Write(f.data[start : end+1])
	}))
	t.Cleanup(server.Close)
	f.store = &OCIStore{namespace: "namespace", client: objectstorage.ObjectStorageClient{BaseClient: common.BaseClient{
		HTTPClient: server.Client(), Signer: unsignedTestRequest{}, Host: server.URL, UserAgent: "agent-range-test",
	}}}
	return f
}

func (f *rangeFixture) object() Object {
	sum := sha256.Sum256(f.data)
	return Object{URI: "oci://bucket/index/SA", Size: int64(len(f.data)), Checksum: "sha256:" + hex.EncodeToString(sum[:])}
}

func rangeRunner(store ObjectStore) *Runner {
	return &Runner{Store: store, Retry: RetryPolicy{Attempts: 3, Base: time.Microsecond, Max: time.Microsecond}}
}

func TestDownloadRangesRetainsCompletedRangesAfterTruncatedResponse(t *testing.T) {
	f := newRangeFixture(t)
	f.response = func(w http.ResponseWriter, _ *http.Request, start, _ int64, call int) bool {
		if start == 8 && call == 2 {
			w.WriteHeader(http.StatusPartialContent)
			_, _ = w.Write(f.data[8:11]) // Real unexpected EOF from the HTTP client.
			return true
		}
		return false
	}
	r := rangeRunner(f.store)
	r.telemetry = &taskTelemetry{transfers: map[string]*transferUsage{}}
	path := filepath.Join(t.TempDir(), "SA")
	if err := r.downloadRanges(context.Background(), f.store, f.object(), ObjectURI{Bucket: "bucket", Key: "index/SA"}, path, 8); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(path)
	if err != nil || string(data) != string(f.data) {
		t.Fatalf("incorrect resumed bytes: %q, %v", data, err)
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if want := []string{"bytes=0-7", "bytes=8-15", "bytes=8-15", "bytes=16-22"}; !reflect.DeepEqual(f.ranges, want) || f.heads != 1 {
		t.Fatalf("completed ranges were fetched again or identity was repinned: %v, heads %d", f.ranges, f.heads)
	}
	info, _ := os.Stat(path)
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("download is not private: %v", info.Mode())
	}
	usage := r.telemetry.transfers["download"]
	if usage.Attempts != 4 || usage.Failures != 1 || usage.Bytes != int64(len(f.data)+3) {
		t.Fatalf("range retry telemetry is inaccurate: %+v", usage)
	}
}

func TestDownloadRangesExhaustedRetryRemovesPartialFile(t *testing.T) {
	f := newRangeFixture(t)
	f.response = func(w http.ResponseWriter, _ *http.Request, start, _ int64, _ int) bool {
		if start == 8 {
			w.WriteHeader(http.StatusPartialContent)
			_, _ = w.Write(f.data[8:11])
			return true
		}
		return false
	}
	path := filepath.Join(t.TempDir(), "SA")
	err := rangeRunner(f.store).downloadRanges(context.Background(), f.store, f.object(), ObjectURI{Bucket: "bucket", Key: "index/SA"}, path, 8)
	if err == nil || !strings.Contains(err.Error(), "bytes 8-15 failed after 3 attempts") {
		t.Fatalf("missing actionable range/retry context: %v", err)
	}
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatal("failed download left a partial input")
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if want := []string{"bytes=0-7", "bytes=8-15", "bytes=8-15", "bytes=8-15"}; !reflect.DeepEqual(f.ranges, want) {
		t.Fatalf("unexpected retry ranges: %v", f.ranges)
	}
}

func TestDownloadRangesNeverMixesChangedObject(t *testing.T) {
	f := newRangeFixture(t)
	f.version = "" // Unversioned buckets must also be safe.
	f.response = func(w http.ResponseWriter, _ *http.Request, start, end int64, _ int) bool {
		w.WriteHeader(http.StatusPartialContent)
		_, _ = w.Write(f.data[start : end+1])
		f.etag = "replacement-etag"
		return true
	}
	path := filepath.Join(t.TempDir(), "SA")
	err := rangeRunner(f.store).downloadRanges(context.Background(), f.store, f.object(), ObjectURI{Bucket: "bucket", Key: "index/SA"}, path, 8)
	f.mu.Lock()
	defer f.mu.Unlock()
	if err == nil || f.heads != 1 || !reflect.DeepEqual(f.ranges, []string{"bytes=0-7", "bytes=8-15", "bytes=8-15", "bytes=8-15"}) {
		t.Fatalf("changed object was accepted or repinned: %v, heads %d", err, f.heads)
	}
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatal("changed-object failure left a partial input")
	}
}

type failingRangeStore struct {
	*memoryStore
	stats, ranges int
}

func (s *failingRangeStore) Stat(context.Context, ObjectURI) (ObjectIdentity, error) {
	s.stats++
	return ObjectIdentity{Size: downloadRangeSize + 1, ETag: "large-input-etag"}, nil
}

func (s *failingRangeStore) GetRange(context.Context, ObjectURI, ObjectIdentity, int64, int64) (io.ReadCloser, error) {
	s.ranges++
	return nil, io.ErrUnexpectedEOF
}

func TestRunnerLargeInputUsesRangesAndPublishesStageInFailure(t *testing.T) {
	memory, manifestURI := taskFixture(t, "#!/bin/bash\necho should-not-run > result.txt\n")
	var manifest Manifest
	if err := json.Unmarshal(memory.objects["bucket/work/task.json"], &manifest); err != nil {
		t.Fatal(err)
	}
	manifest.Inputs[0].Size = downloadRangeSize + 1
	manifest.Inputs[0].Checksum = ""
	memory.objects["bucket/work/task.json"], _ = json.Marshal(manifest)
	store := &failingRangeStore{memoryStore: memory}
	runner := testRunner(t, memory)
	runner.Store = store
	if exit := runner.Run(context.Background(), manifestURI, nil); exit != 70 {
		t.Fatalf("expected agent stage-in exit 70, got %d", exit)
	}
	if store.stats != 1 || store.ranges != 2 {
		t.Fatalf("large download bypassed bounded range retries: stats=%d ranges=%d", store.stats, store.ranges)
	}
	assertCompletion(t, memory, "FAILED", "STAGE_IN_FAILED", 125)
	if _, exists := memory.objects["bucket/work/result.txt"]; exists {
		t.Fatal("scientific command ran with an incomplete input")
	}
}

func TestOCIStoreStatRejectsMissingIdentity(t *testing.T) {
	for _, etag := range []string{"", "*"} {
		t.Run("ETag="+etag, func(t *testing.T) {
			f := newRangeFixture(t)
			f.etag = etag
			if _, err := f.store.Stat(context.Background(), ObjectURI{Bucket: "bucket", Key: "index/SA"}); err == nil {
				t.Fatal("metadata accepted without a pinned identity")
			}
		})
	}
}

func TestOCIStoreRejectsInvalidRangeResponses(t *testing.T) {
	cases := map[string]func(http.ResponseWriter){
		"ignored Range": func(w http.ResponseWriter) { w.WriteHeader(http.StatusOK) },
		"wrong offset": func(w http.ResponseWriter) {
			w.Header().Set("Content-Range", "bytes 0-7/23")
			w.WriteHeader(http.StatusPartialContent)
		},
		"wrong total": func(w http.ResponseWriter) {
			w.Header().Set("Content-Range", "bytes 8-15/24")
			w.WriteHeader(http.StatusPartialContent)
		},
		"wrong length": func(w http.ResponseWriter) {
			w.Header().Set("Content-Length", "7")
			w.WriteHeader(http.StatusPartialContent)
		},
		"wrong ETag": func(w http.ResponseWriter) {
			w.Header().Set("ETag", "different")
			w.WriteHeader(http.StatusPartialContent)
		},
		"wrong version": func(w http.ResponseWriter) {
			w.Header().Set("version-id", "different")
			w.WriteHeader(http.StatusPartialContent)
		},
		"missing range": func(w http.ResponseWriter) { w.Header().Del("Content-Range"); w.WriteHeader(http.StatusPartialContent) },
	}
	for name, respond := range cases {
		t.Run(name, func(t *testing.T) {
			f := newRangeFixture(t)
			f.response = func(w http.ResponseWriter, _ *http.Request, _, _ int64, _ int) bool { respond(w); return true }
			body, err := f.store.GetRange(context.Background(), ObjectURI{Bucket: "bucket", Key: "index/SA"}, ObjectIdentity{Size: 23, ETag: "etag-1", VersionID: "version-1"}, 8, 15)
			f.mu.Lock()
			defer f.mu.Unlock()
			if err == nil || body != nil || len(f.ranges) != 1 {
				t.Fatalf("invalid range response was accepted: %v", err)
			}
		})
	}
}

func TestDownloadRangesRejectsManifestSizeAndChecksumMismatch(t *testing.T) {
	for _, mismatch := range []string{"size", "checksum"} {
		t.Run(mismatch, func(t *testing.T) {
			f := newRangeFixture(t)
			object := f.object()
			if mismatch == "size" {
				object.Size++
			} else {
				object.Checksum = strings.Repeat("0", 64)
			}
			path := filepath.Join(t.TempDir(), "SA")
			if err := rangeRunner(f.store).downloadRanges(context.Background(), f.store, object, ObjectURI{Bucket: "bucket", Key: "index/SA"}, path, 8); err == nil {
				t.Fatal("inconsistent input was accepted")
			}
			if _, err := os.Stat(path); !os.IsNotExist(err) {
				t.Fatal("inconsistent input was left on disk")
			}
			if mismatch == "size" && len(f.ranges) != 0 {
				t.Fatal("size mismatch downloaded input bytes")
			}
		})
	}
}

func TestOCIStoreRangeCancellation(t *testing.T) {
	f := newRangeFixture(t)
	f.response = func(w http.ResponseWriter, request *http.Request, _, _ int64, _ int) bool {
		w.WriteHeader(http.StatusPartialContent)
		w.(http.Flusher).Flush()
		<-request.Context().Done()
		return true
	}
	ctx, cancel := context.WithTimeout(context.Background(), 50*time.Millisecond)
	defer cancel()
	body, err := f.store.GetRange(ctx, ObjectURI{Bucket: "bucket", Key: "index/SA"}, ObjectIdentity{Size: 23, ETag: "etag-1", VersionID: "version-1"}, 8, 15)
	if err != nil {
		t.Fatal(err)
	}
	defer body.Close()
	if _, err := io.ReadAll(body); err == nil {
		t.Fatal("stalled response ignored cancellation")
	}
}
