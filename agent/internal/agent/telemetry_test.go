// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptrace"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func writeMetric(t *testing.T, dir, name, value string) {
	t.Helper()
	if err := os.WriteFile(filepath.Join(dir, name), []byte(value), 0600); err != nil {
		t.Fatal(err)
	}
}

func telemetryDocument(store *memoryStore) []byte {
	for key, data := range store.objects {
		if strings.Contains(key, "/telemetry-") && !strings.Contains(key, "/telemetry-series-") {
			return data
		}
	}
	return nil
}

type noTelemetryStore struct{ ObjectStore }

func (s noTelemetryStore) Put(ctx context.Context, loc ObjectURI, body io.ReadCloser, size int64, kind string) error {
	if strings.Contains(loc.Key, "/telemetry-") {
		body.Close()
		return fmt.Errorf("injected telemetry failure")
	}
	return s.ObjectStore.Put(ctx, loc, body, size, kind)
}

func TestTelemetryDefaultsAndBounds(t *testing.T) {
	t.Setenv("NXF_OCI_TELEMETRY", "")
	t.Setenv("NXF_OCI_TELEMETRY_INTERVAL", "0s")
	t.Setenv("NXF_OCI_TELEMETRY_CHECKPOINT", "-1s")
	c := TelemetryFromEnv()
	if !c.Enabled || c.Interval != 10*time.Second || c.Checkpoint != time.Minute {
		t.Fatal(c)
	}
	t.Setenv("NXF_OCI_TELEMETRY", "false")
	t.Setenv("NXF_OCI_TELEMETRY_INTERVAL", "2s")
	t.Setenv("NXF_OCI_TELEMETRY_CHECKPOINT", "2m")
	c = TelemetryFromEnv()
	if c.Enabled || c.Interval != 2*time.Second || c.Checkpoint != 2*time.Minute {
		t.Fatal(c)
	}
}

func TestCgroupNamespaceResolutionAndHostRootRejection(t *testing.T) {
	dir := t.TempDir()
	cg := filepath.Join(dir, "cg")
	if e := os.Mkdir(cg, 0700); e != nil {
		t.Fatal(e)
	}
	membership, mounts := filepath.Join(dir, "membership"), filepath.Join(dir, "mountinfo")
	writeMetric(t, dir, "membership", "0::/\n")
	writeMetric(t, dir, "mountinfo", fmt.Sprintf("1 2 0:1 / %s ro - cgroup2 cgroup rw\n", cg))
	writeMetric(t, cg, "memory.current", "123")
	writeMetric(t, cg, "cgroup.procs", fmt.Sprintf("%d\n", os.Getpid()))
	if got, _ := discoverCgroup(membership, mounts); got != cg {
		t.Fatalf("namespace root: %s", got)
	}
	if e := os.Remove(filepath.Join(cg, "memory.current")); e != nil {
		t.Fatal(e)
	}
	if got, _ := discoverCgroup(membership, mounts); got != "" {
		t.Fatal("host root accepted")
	}
	writeMetric(t, cg, "memory.current", "123")
	writeMetric(t, cg, "cgroup.procs", "99999999")
	if got, _ := discoverCgroup(membership, mounts); got != "" {
		t.Fatal("foreign cgroup accepted")
	}
	writeMetric(t, dir, "membership", "0::/../../host\n")
	if got, _ := discoverCgroup(membership, mounts); got != "" {
		t.Fatal("traversal accepted")
	}
}

func TestCgroupValuesRespectAncestorQuotaAndUnavailableMetrics(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "task")
	if e := os.Mkdir(dir, 0700); e != nil {
		t.Fatal(e)
	}
	writeMetric(t, dir, "cpu.stat", "usage_usec 1000000\nthrottled_usec 500\n")
	writeMetric(t, root, "cpu.max", "200000 100000")
	writeMetric(t, dir, "cpu.max", "800000 100000")
	writeMetric(t, dir, "cpuset.cpus.effective", "0-7")
	writeMetric(t, dir, "memory.current", "1024")
	writeMetric(t, dir, "memory.max", "max")
	writeMetric(t, dir, "io.stat", "8:0 rbytes=100 wbytes=200 rios=2 wios=4\n8:1 rbytes=50 wbytes=10 rios=1 wios=1")
	writeMetric(t, dir, "io.pressure", "some avg10=1 total=2000\nfull avg10=0 total=1000\n")
	v := cgroupValues(dir, root)
	if v["effective_cpu_limit"] != 2 || v["block_io_rbytes"] != 150 || v["io_pressure_some_usec"] != 2000 {
		t.Fatal(v)
	}
	if _, ok := v["memory_max_bytes"]; ok {
		t.Fatal("unlimited memory reported as zero")
	}
	if _, ok := v["memory_peak_bytes"]; ok {
		t.Fatal("missing memory peak fabricated")
	}
	if cpuSetCount("0-3,8,10-11") != 7 || cpuSetCount("3-1") != 0 {
		t.Fatal("cpuset parsing")
	}
}

func TestTelemetryNonRootLifecycleAndOptionalUploadFailure(t *testing.T) {
	for _, fail := range []bool{false, true} {
		t.Run(fmt.Sprint(fail), func(t *testing.T) {
			store, uri := taskFixture(t, "#!/bin/bash\necho result > result.txt\nexit 0\n")
			r := testRunner(t, store)
			if fail {
				r.Store = noTelemetryStore{store}
			}
			r.Telemetry = TelemetryConfig{Enabled: true, Interval: time.Second, Checkpoint: time.Minute}
			if code := r.Run(context.Background(), uri, nil); code != 0 {
				t.Fatalf("telemetry changed scientific exit: %d", code)
			}
			assertCompletion(t, store, "COMPLETE", "", 0)
			if store.puts[len(store.puts)-1] != "bucket/work/attempts/a1/complete.json" {
				t.Fatal("completion must be last")
			}
			if !fail {
				var doc map[string]any
				if e := json.Unmarshal(telemetryDocument(store), &doc); e != nil {
					t.Fatal(e)
				}
				if doc["final"] != true || doc["process_exit_code"] != float64(0) || doc["attempt_id"] != "a1" {
					t.Fatal(doc)
				}
				phases := doc["phases"].(map[string]any)
				for _, phase := range []string{"stage_in", "execute", "stage_out"} {
					if phases[phase] == nil {
						t.Fatal(phases)
					}
				}
				encoded := string(telemetryDocument(store))
				if strings.Contains(encoded, "input/data.txt") || strings.Contains(encoded, "input-data") {
					t.Fatal("input metadata/content leaked")
				}
			}
		})
	}
}

func TestTelemetryDisabledAndFailedStaging(t *testing.T) {
	store, uri := taskFixture(t, "#!/bin/bash\nexit 0\n")
	r := testRunner(t, store)
	r.Telemetry.Enabled = false
	if code := r.Run(context.Background(), uri, nil); code != 0 {
		t.Fatal(code)
	}
	for key := range store.objects {
		if strings.Contains(key, "/telemetry-") {
			t.Fatal("disabled telemetry uploaded")
		}
	}
	store, uri = taskFixture(t, "#!/bin/bash\nexit 0\n")
	store.getFails["bucket/work/bootstrap.tar.gz"] = 10
	r = testRunner(t, store)
	r.Telemetry.Enabled = true
	if code := r.Run(context.Background(), uri, nil); code != 70 {
		t.Fatal(code)
	}
	var doc map[string]any
	if e := json.Unmarshal(telemetryDocument(store), &doc); e != nil {
		t.Fatal(e)
	}
	if doc["final"] != true || doc["process_exit_code"] != nil {
		t.Fatal(doc)
	}
}

func TestObservedHTTPClientHasNoURLOrCredentials(t *testing.T) {
	base := testHTTPDispatcher(func(r *http.Request) (*http.Response, error) {
		if trace := httptrace.ContextClientTrace(r.Context()); trace != nil {
			trace.DNSStart(httptrace.DNSStartInfo{})
			trace.DNSDone(httptrace.DNSDoneInfo{})
			trace.GotFirstResponseByte()
		}
		return &http.Response{StatusCode: 503, Body: io.NopCloser(strings.NewReader("test"))}, nil
	})
	var metrics map[string]float64
	var status, count int
	client := observedHTTPClient{base: base, observer: func() requestObserver {
		return func(v map[string]float64, s int, _ bool) { metrics = v; status = s; count++ }
	}}
	req, _ := http.NewRequest("GET", "https://example.invalid/private?secret=never-record", nil)
	response, err := client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	io.Copy(io.Discard, response.Body)
	response.Body.Close()
	if status != 503 || count != 1 || metrics["response_headers_seconds"] <= 0 {
		t.Fatal(metrics, status, count)
	}
	for key := range metrics {
		if !strings.HasSuffix(key, "_seconds") {
			t.Fatal("unexpected metadata", key)
		}
	}
	req = req.WithContext(context.WithValue(req.Context(), telemetryRequestKey{}, true))
	response, err = client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	response.Body.Close()
	if count != 1 {
		t.Fatal("telemetry uploads observed recursively")
	}
}

type testHTTPDispatcher func(*http.Request) (*http.Response, error)

func (f testHTTPDispatcher) Do(r *http.Request) (*http.Response, error) { return f(r) }

func TestScratchMountScope(t *testing.T) {
	mounts := "1 2 0:1 / / rw - overlay overlay rw\n3 2 0:2 / /tmp rw - nfs4 server:/path rw\n"
	if scratchFilesystem("/tmp/task", mounts) != "nfs4" || scratchFilesystem("/other", mounts) != "overlay" {
		t.Fatal("wrong scratch filesystem")
	}
}

func TestPhaseAccountingAndSampleRing(t *testing.T) {
	root := t.TempDir()
	now := time.Now()
	writeMetric(t, root, "cpu.max", "200000 100000")
	writeMetric(t, root, "memory.current", "1024")
	writeMetric(t, root, "cpu.stat", "usage_usec 0")
	x := &taskTelemetry{started: now, root: root, cgroup: root, cgroupMount: root, phase: "execute", phases: map[string]*phaseUsage{}}
	x.sampleLocked(now)
	writeMetric(t, root, "cpu.stat", "usage_usec 20000000")
	x.sampleLocked(now.Add(10 * time.Second))
	u := x.phases["execute"]
	if u.CPUSeconds != 20 || u.AccountedSeconds != 10 || u.CPUCapacitySeconds != 20 || u.MemorySamples != 2 {
		t.Fatal(u)
	}
	// Reset counters cannot create negative work.
	writeMetric(t, root, "cpu.stat", "usage_usec 1")
	x.sampleLocked(now.Add(20 * time.Second))
	if u.CPUSeconds != 20 {
		t.Fatal(u)
	}
	x.samples = make([]telemetrySample, telemetrySamples)
	x.totalSamples = telemetrySamples
	x.sampleLocked(now.Add(30 * time.Second))
	if len(x.samples) != telemetrySamples || x.totalSamples != telemetrySamples+1 {
		t.Fatal("unbounded samples")
	}
}
