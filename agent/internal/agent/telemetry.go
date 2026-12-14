// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

// Telemetry deliberately reads accounting files only. It never creates cgroups,
// inspects arguments/environment, requires root, or changes task resources.
import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const telemetrySamples = 2048

type TelemetryConfig struct {
	Enabled    bool
	Interval   time.Duration
	Checkpoint time.Duration
}

func TelemetryFromEnv() TelemetryConfig {
	c := TelemetryConfig{Enabled: true, Interval: 10 * time.Second, Checkpoint: time.Minute}
	if v, err := strconv.ParseBool(os.Getenv("NXF_OCI_TELEMETRY")); err == nil {
		c.Enabled = v
	}
	if v, err := time.ParseDuration(os.Getenv("NXF_OCI_TELEMETRY_INTERVAL")); err == nil && v >= time.Second && v <= time.Minute {
		c.Interval = v
	}
	if v, err := time.ParseDuration(os.Getenv("NXF_OCI_TELEMETRY_CHECKPOINT")); err == nil && v >= time.Minute && v <= time.Hour {
		c.Checkpoint = v
	}
	return c
}

type telemetrySample struct {
	Time    string             `json:"time"`
	Elapsed float64            `json:"elapsed_seconds"`
	Phase   string             `json:"phase"`
	Values  map[string]float64 `json:"values"`
}

type phaseUsage struct {
	Seconds            float64            `json:"seconds"`
	Samples            int                `json:"samples"`
	CPUSeconds         float64            `json:"cpu_seconds"`
	AccountedSeconds   float64            `json:"accounted_seconds"`
	CPUCapacitySeconds float64            `json:"cpu_capacity_seconds"`
	PeakMemory         float64            `json:"peak_memory_bytes"`
	MemorySamples      int                `json:"memory_samples"`
	Counters           map[string]float64 `json:"counter_deltas"`
}

type transferUsage struct {
	Attempts int     `json:"attempts"`
	Failures int     `json:"failures"`
	Bytes    int64   `json:"bytes"`
	Seconds  float64 `json:"attempt_seconds"`
}

type taskTelemetry struct {
	mu                        sync.Mutex
	runner                    *Runner
	manifest                  Manifest
	root, cgroup, cgroupMount string
	config                    TelemetryConfig
	started, phaseStarted     time.Time
	phase                     string
	previous                  telemetrySample
	phases                    map[string]*phaseUsage
	transfers                 map[string]*transferUsage
	samples                   []telemetrySample
	totalSamples              int
	stop, done                chan struct{}
	stopped                   bool
	uploadErrors              int
	scratchMinimumAvailable   *float64
	cgroupScope               string
	scratchType               string
	exitCode                  *int
	requestTimings            map[string]*requestTiming
	requestCounts             map[string]int
	executionID               string
}

type requestTiming struct {
	Count      int     `json:"count"`
	Seconds    float64 `json:"seconds"`
	MaxSeconds float64 `json:"max_seconds"`
}

func startTelemetry(r *Runner, manifest Manifest, root string) *taskTelemetry {
	if !r.Telemetry.Enabled {
		return nil
	}
	c := r.Telemetry
	if c.Interval < time.Second || c.Interval > time.Minute {
		c.Interval = 10 * time.Second
	}
	if c.Checkpoint < time.Minute || c.Checkpoint > time.Hour {
		c.Checkpoint = time.Minute
	}
	now := time.Now()
	t := &taskTelemetry{runner: r, manifest: manifest, root: root, config: c, started: now, phaseStarted: now,
		phase: "stage_in", phases: map[string]*phaseUsage{}, transfers: map[string]*transferUsage{}, stop: make(chan struct{}), done: make(chan struct{})}
	t.cgroup, t.cgroupMount = discoverCgroup("/proc/self/cgroup", "/proc/self/mountinfo")
	t.cgroupScope = "unavailable"
	if t.cgroup != "" {
		t.cgroupScope = "self_cgroup"
	}
	t.scratchType = scratchFilesystem(root, readBounded("/proc/self/mountinfo"))
	t.requestTimings = map[string]*requestTiming{}
	t.requestCounts = map[string]int{}
	var identifier [16]byte
	if _, err := rand.Read(identifier[:]); err != nil {
		return nil
	}
	t.executionID = hex.EncodeToString(identifier[:])
	if store, ok := r.Store.(*OCIStore); ok {
		store.setRequestObserver(t.observeRequest)
	}
	t.takeSample()
	go func() {
		defer close(t.done)
		sample := time.NewTicker(c.Interval)
		defer sample.Stop()
		checkpoint := time.NewTicker(c.Checkpoint)
		defer checkpoint.Stop()
		for {
			select {
			case <-sample.C:
				t.takeSample()
			case <-checkpoint.C:
				t.publish(false)
			case <-t.stop:
				return
			}
		}
	}()
	return t
}

func readBounded(path string) string {
	f, err := os.Open(path)
	if err != nil {
		return ""
	}
	defer f.Close()
	b, err := io.ReadAll(io.LimitReader(f, 128<<10))
	if err != nil {
		return ""
	}
	return string(b)
}

// Resolve the process's v2 membership against mountinfo (including cgroup
// namespaces). Never substitute the host root or an arbitrary cgroup directory.
func discoverCgroup(membership, mountinfo string) (string, string) {
	member := ""
	for _, line := range strings.Split(readBounded(membership), "\n") {
		if strings.HasPrefix(line, "0::") {
			member = strings.TrimPrefix(line, "0::")
		}
	}
	if !strings.HasPrefix(member, "/") || filepath.Clean(member) != member {
		return "", ""
	}
	for _, line := range strings.Split(readBounded(mountinfo), "\n") {
		parts := strings.SplitN(line, " - ", 2)
		if len(parts) != 2 || !strings.HasPrefix(parts[1], "cgroup2 ") {
			continue
		}
		fields := strings.Fields(parts[0])
		if len(fields) < 5 {
			continue
		}
		root, mount := fields[3], fields[4]
		if strings.ContainsAny(root+mount, "\\") {
			continue
		} // fail closed on escaped paths
		rel, err := filepath.Rel(root, member)
		if err != nil || rel == ".." || strings.HasPrefix(rel, "../") {
			continue
		}
		candidate := filepath.Join(mount, rel)
		// These files are absent on the host root cgroup. Require own membership.
		if readBounded(filepath.Join(candidate, "memory.current")) == "" {
			continue
		}
		pid := strconv.Itoa(os.Getpid())
		own := false
		for _, p := range strings.Fields(readBounded(filepath.Join(candidate, "cgroup.procs"))) {
			if p == pid {
				own = true
			}
		}
		if own {
			return candidate, mount
		}
	}
	return "", ""
}

func numericFile(path string) (float64, bool) {
	v, err := strconv.ParseFloat(strings.TrimSpace(readBounded(path)), 64)
	return v, err == nil && v >= 0 && !math.IsNaN(v) && !math.IsInf(v, 0)
}

func keyed(data string) map[string]float64 {
	result := map[string]float64{}
	for _, line := range strings.Split(data, "\n") {
		f := strings.Fields(line)
		if len(f) == 2 {
			if v, e := strconv.ParseFloat(f[1], 64); e == nil && v >= 0 && !math.IsInf(v, 0) && !math.IsNaN(v) {
				result[f[0]] = v
			}
		}
	}
	return result
}

func cpuSetCount(text string) float64 {
	count := 0
	for _, part := range strings.Split(strings.TrimSpace(text), ",") {
		p := strings.Split(part, "-")
		if len(p) > 2 {
			return 0
		}
		a, e := strconv.Atoi(p[0])
		if e != nil || a < 0 {
			return 0
		}
		b := a
		if len(p) == 2 {
			b, e = strconv.Atoi(p[1])
			if e != nil || b < a {
				return 0
			}
		}
		if b > 1<<20 || count > 1<<20 {
			return 0
		}
		count += b - a + 1
	}
	return float64(count)
}

func cgroupValues(dir, mount string) map[string]float64 {
	values := map[string]float64{}
	if dir == "" {
		return values
	}
	for k, v := range keyed(readBounded(filepath.Join(dir, "cpu.stat"))) {
		if k == "usage_usec" || k == "throttled_usec" || k == "nr_throttled" {
			values["cpu_"+k] = v
		}
	}
	for _, name := range []string{"memory.current", "memory.peak", "memory.max"} {
		if v, ok := numericFile(filepath.Join(dir, name)); ok {
			values[strings.ReplaceAll(name, ".", "_")+"_bytes"] = v
		}
	}
	for k, v := range keyed(readBounded(filepath.Join(dir, "memory.stat"))) {
		if k == "anon" || k == "file" {
			values["memory_"+k+"_bytes"] = v
		}
	}
	for k, v := range keyed(readBounded(filepath.Join(dir, "memory.events"))) {
		if k == "oom" || k == "oom_kill" || k == "high" {
			values["memory_event_"+k] = v
		}
	}
	for _, kind := range []string{"cpu", "memory", "io"} {
		for _, line := range strings.Split(readBounded(filepath.Join(dir, kind+".pressure")), "\n") {
			fields := strings.Fields(line)
			if len(fields) < 2 || (fields[0] != "some" && fields[0] != "full") {
				continue
			}
			for _, f := range fields[1:] {
				if strings.HasPrefix(f, "total=") {
					if v, e := strconv.ParseFloat(strings.TrimPrefix(f, "total="), 64); e == nil && v >= 0 && !math.IsInf(v, 0) {
						values[kind+"_pressure_"+fields[0]+"_usec"] = v
					}
				}
			}
		}
	}
	for _, line := range strings.Split(readBounded(filepath.Join(dir, "io.stat")), "\n") {
		f := strings.Fields(line)
		if len(f) < 2 {
			continue
		}
		for _, p := range f[1:] {
			kv := strings.SplitN(p, "=", 2)
			if len(kv) != 2 {
				continue
			}
			if kv[0] != "rbytes" && kv[0] != "wbytes" && kv[0] != "rios" && kv[0] != "wios" {
				continue
			}
			if v, e := strconv.ParseFloat(kv[1], 64); e == nil && v >= 0 && !math.IsInf(v, 0) {
				values["block_io_"+kv[0]] += v
			}
		}
	}
	// Include visible ancestor quotas; inaccessible ancestors remain a known limit.
	limit := cpuSetCount(readBounded(filepath.Join(dir, "cpuset.cpus.effective")))
	for current, n := dir, 0; n < 64; n++ {
		f := strings.Fields(readBounded(filepath.Join(current, "cpu.max")))
		if len(f) == 2 && f[0] != "max" {
			a, e1 := strconv.ParseFloat(f[0], 64)
			b, e2 := strconv.ParseFloat(f[1], 64)
			if e1 == nil && e2 == nil && a > 0 && b > 0 {
				v := a / b
				if limit == 0 || v < limit {
					limit = v
				}
			}
		}
		if current == mount || current == "/" {
			break
		}
		current = filepath.Dir(current)
	}
	if limit > 0 {
		values["effective_cpu_limit"] = limit
	}
	return values
}

func scratchFilesystem(root, mounts string) string {
	longest, kind := "", "unavailable"
	for _, line := range strings.Split(mounts, "\n") {
		p := strings.SplitN(line, " - ", 2)
		if len(p) != 2 {
			continue
		}
		f, b := strings.Fields(p[0]), strings.Fields(p[1])
		if len(f) < 5 || len(b) < 1 {
			continue
		}
		mount := f[4]
		if strings.Contains(mount, "\\") {
			continue
		}
		if (root == mount || strings.HasPrefix(root, strings.TrimRight(mount, "/")+"/")) && len(mount) > len(longest) {
			longest, kind = mount, b[0]
		}
	}
	return kind
}

func (t *taskTelemetry) sampleLocked(now time.Time) {
	values := cgroupValues(t.cgroup, t.cgroupMount)
	var fs syscall.Statfs_t
	// Never issue a potentially blocking NFS statfs from a best-effort sampler.
	if t.scratchType == "ext4" || t.scratchType == "xfs" || t.scratchType == "overlay" || t.scratchType == "btrfs" || t.scratchType == "zfs" || t.scratchType == "f2fs" || t.scratchType == "tmpfs" {
		if syscall.Statfs(t.root, &fs) == nil {
			values["scratch_available_bytes"] = float64(fs.Bavail) * float64(fs.Bsize)
			values["scratch_total_bytes"] = float64(fs.Blocks) * float64(fs.Bsize)
			values["scratch_inodes_available"] = float64(fs.Ffree)
			v := values["scratch_available_bytes"]
			if t.scratchMinimumAvailable == nil || v < *t.scratchMinimumAvailable {
				t.scratchMinimumAvailable = &v
			}
		}
	}
	for _, line := range strings.Split(readBounded("/proc/self/net/dev"), "\n") {
		p := strings.SplitN(line, ":", 2)
		if len(p) != 2 || strings.TrimSpace(p[0]) == "lo" {
			continue
		}
		f := strings.Fields(p[1])
		if len(f) < 16 {
			continue
		}
		if v, e := strconv.ParseFloat(f[0], 64); e == nil && v >= 0 {
			values["network_namespace_rx_bytes"] += v
		}
		if v, e := strconv.ParseFloat(f[8], 64); e == nil && v >= 0 {
			values["network_namespace_tx_bytes"] += v
		}
	}
	s := telemetrySample{Time: now.UTC().Format(time.RFC3339Nano), Elapsed: now.Sub(t.started).Seconds(), Phase: t.phase, Values: values}
	u := t.phases[t.phase]
	if u == nil {
		u = &phaseUsage{Counters: map[string]float64{}}
		t.phases[t.phase] = u
	}
	u.Samples++
	if v, ok := values["memory_current_bytes"]; ok {
		u.MemorySamples++
		if v > u.PeakMemory {
			u.PeakMemory = v
		}
	}
	if t.previous.Phase == t.phase {
		dt := s.Elapsed - t.previous.Elapsed
		if dt > 0 {
			if a, ok := values["cpu_usage_usec"]; ok {
				if b, ok := t.previous.Values["cpu_usage_usec"]; ok && a >= b {
					u.CPUSeconds += (a - b) / 1e6
					u.AccountedSeconds += dt
					if cap, ok := values["effective_cpu_limit"]; ok {
						u.CPUCapacitySeconds += dt * cap
					}
				}
			}
		}
		for k, v := range values {
			if strings.HasSuffix(k, "_usec") || strings.HasPrefix(k, "block_io_") || strings.HasPrefix(k, "memory_event_") || strings.HasPrefix(k, "network_namespace_") {
				if prev, ok := t.previous.Values[k]; ok && v >= prev {
					u.Counters[k] += v - prev
				}
			}
		}
	}
	t.previous = s
	if len(t.samples) < telemetrySamples {
		t.samples = append(t.samples, s)
	} else {
		t.samples[t.totalSamples%telemetrySamples] = s
	}
	t.totalSamples++
}

func (t *taskTelemetry) takeSample() {
	if t == nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	t.sampleLocked(time.Now())
}

func (t *taskTelemetry) setPhase(phase string) {
	if t == nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	now := time.Now()
	t.sampleLocked(now)
	t.phases[t.phase].Seconds += now.Sub(t.phaseStarted).Seconds()
	t.phase = phase
	t.phaseStarted = now
	t.previous = telemetrySample{}
	t.sampleLocked(now)
}

func (t *taskTelemetry) transfer(kind string, count int64, duration time.Duration, failed bool) {
	if t == nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	v := t.transfers[kind]
	if v == nil {
		v = &transferUsage{}
		t.transfers[kind] = v
	}
	v.Attempts++
	v.Bytes += count
	v.Seconds += duration.Seconds()
	if failed {
		v.Failures++
	}
}

func (t *taskTelemetry) document(final bool) []byte {
	t.mu.Lock()
	defer t.mu.Unlock()
	phases := map[string]phaseUsage{}
	for name, p := range t.phases {
		copy := *p
		if name == t.phase && !t.stopped {
			copy.Seconds += time.Since(t.phaseStarted).Seconds()
		}
		phases[name] = copy
	}
	data, _ := json.Marshal(map[string]any{"schema_version": 1, "run_id": t.manifest.RunID, "task_hash": t.manifest.TaskHash, "attempt_id": t.manifest.AttemptID,
		"agent_execution_id": t.executionID,
		"started_at":         t.started.UTC().Format(time.RFC3339Nano), "updated_at": time.Now().UTC().Format(time.RFC3339Nano), "final": final,
		"scope": t.cgroupScope, "scratch_filesystem": t.scratchType, "network_scope": "network_namespace_not_verified_task_exclusive", "sample_interval_seconds": t.config.Interval.Seconds(), "samples_total": t.totalSamples, "samples_retained": len(t.samples),
		"series_truncated": t.totalSamples > telemetrySamples, "upload_errors": t.uploadErrors, "phases": phases, "transfers": t.transfers,
		"process_exit_code": t.exitCode, "request_timings": t.requestTimings, "request_counts": t.requestCounts,
		"scratch": map[string]any{"total_bytes": t.previous.Values["scratch_total_bytes"], "available_bytes": t.previous.Values["scratch_available_bytes"], "inodes_available": t.previous.Values["scratch_inodes_available"], "minimum_available_bytes": t.scratchMinimumAvailable, "sampled": t.scratchMinimumAvailable != nil},
		"limits":  []string{"self cgroup membership does not prove exclusive container isolation; visible limits only", "scratch capacity is shared mount free space, not per-task disk consumption", "block IO counters exclude a complete NFS/FSS view and do not measure latency", "CPU units are logical CPU equivalents, not OCPUs", "transfer attempt durations overlap and include client/storage work; not pure network latency"}})
	return data
}

func (t *taskTelemetry) put(name string, data []byte) {
	location, err := ParseObjectURI(t.manifest.CompletionURI)
	if err != nil {
		return
	}
	location.Key = filepath.ToSlash(filepath.Join(filepath.Dir(location.Key), name))
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	ctx = context.WithValue(ctx, telemetryRequestKey{}, true)
	// No retries: telemetry must never hold the scientific task behind retry backoff.
	err = t.runner.Store.Put(ctx, location, io.NopCloser(bytes.NewReader(data)), int64(len(data)), "application/json")
	if err != nil {
		t.mu.Lock()
		t.uploadErrors++
		t.mu.Unlock()
		fmt.Fprintln(os.Stderr, "warning: optional task telemetry upload unavailable")
	}
}

func (t *taskTelemetry) publish(final bool) {
	if t != nil {
		t.put("telemetry-"+t.executionID+".json", t.document(final))
	}
}

func (t *taskTelemetry) finish() {
	if t == nil {
		return
	}
	close(t.stop)
	<-t.done
	t.mu.Lock()
	now := time.Now()
	t.sampleLocked(now)
	t.phases[t.phase].Seconds += now.Sub(t.phaseStarted).Seconds()
	t.stopped = true
	series := append([]telemetrySample(nil), t.samples...)
	if t.totalSamples > telemetrySamples {
		start := t.totalSamples % telemetrySamples
		series = append(series[start:], series[:start]...)
	}
	t.mu.Unlock()
	data, _ := json.Marshal(map[string]any{"schema_version": 1, "run_id": t.manifest.RunID, "task_hash": t.manifest.TaskHash, "attempt_id": t.manifest.AttemptID, "agent_execution_id": t.executionID, "samples": series})
	t.put("telemetry-series-"+t.executionID+".json", data)
	t.publish(true)
	if store, ok := t.runner.Store.(*OCIStore); ok {
		store.setRequestObserver(nil)
	}
}

func (t *taskTelemetry) processResult(code int) {
	if t == nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	t.exitCode = &code
}

func (t *taskTelemetry) observeRequest(values map[string]float64, status int, failed bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.requestCounts["attempts"]++
	if failed {
		t.requestCounts["transport_errors"]++
	}
	if status >= 400 {
		t.requestCounts[fmt.Sprintf("http_%dxx", status/100)]++
	}
	for key, v := range values {
		if v < 0 {
			continue
		}
		s := t.requestTimings[key]
		if s == nil {
			s = &requestTiming{}
			t.requestTimings[key] = s
		}
		s.Count++
		s.Seconds += v
		if v > s.MaxSeconds {
			s.MaxSeconds = v
		}
	}
}
