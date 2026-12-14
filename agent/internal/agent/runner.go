// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/bmatcuk/doublestar/v4"
)

var diagnostics = []string{
	".command.out", ".command.err", ".command.log", ".command.trace",
	".command.env", ".command.exit", ".exitcode", ".nf-oci-scratch-capacity.json",
}

type collectedOutput struct {
	path      string
	directory bool
}

type Runner struct {
	Scratch      ScratchPolicy
	scratchError error
	Store        ObjectStore
	Retry        RetryPolicy
	Transfers    int
	WorkRoot     string
	BeforePut    func(ObjectURI)
	Telemetry    TelemetryConfig
	telemetry    *taskTelemetry
}

func NewRunner(store ObjectStore) *Runner {
	policy, err := scratchFromEnv()
	return &Runner{Store: store, Retry: DefaultRetryPolicy(), Transfers: 4, Telemetry: TelemetryFromEnv(), Scratch: policy, scratchError: err}
}

func (r *Runner) Run(ctx context.Context, manifestURI string, signals <-chan os.Signal) int {
	location, err := ParseObjectURI(manifestURI)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 64
	}
	data, err := r.getBytes(ctx, location)
	if err != nil {
		fmt.Fprintf(os.Stderr, "fetch task manifest: %v\n", err)
		return 70
	}
	manifest, err := ParseManifest(data)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 65
	}
	completion := Completion{
		SchemaVersion: SchemaVersion, RunID: manifest.RunID, TaskHash: manifest.TaskHash,
		AttemptID: manifest.AttemptID, ProcessExitCode: 125, StagingStatus: "FAILED",
		Outputs: make([]Object, 0),
	}

	root, cleanup, err := r.createWorkDir()
	if err != nil {
		return r.fail(ctx, manifest, &completion, "STAGE_IN_FAILED", err, 70)
	}
	defer cleanup()
	// Recovery cleanup can identify only this run's ephemeral directory after a
	// hard container termination. Durable work/results remain in Object Storage.
	identity, _ := json.Marshal(map[string]any{"schema_version": 1, "run_id": manifest.RunID,
		"task_hash": manifest.TaskHash, "attempt_id": manifest.AttemptID})
	if err := os.WriteFile(filepath.Join(root, ".nf-oci-scratch.json"), identity, 0o600); err != nil {
		return r.fail(ctx, manifest, &completion, "STAGE_IN_FAILED", err, 70)
	}
	r.telemetry = startTelemetry(r, manifest, root)
	defer r.finishTelemetry()

	if err := r.checkScratch(root, manifest); err != nil {
		return r.fail(ctx, manifest, &completion, "STAGE_IN_FAILED", err, 73)
	}

	stageContext, cancelStage := stageDeadline(ctx, manifest)
	stageErr := r.stageIn(stageContext, root, manifest)
	cancelStage()
	if stageErr != nil {
		return r.fail(ctx, manifest, &completion, "STAGE_IN_FAILED", stageErr, 70)
	}
	r.telemetry.setPhase("execute")
	exitCode, runErr := executeWrapperPolicy(root, signals, manifest.Execution)
	completion.ProcessExitCode = exitCode
	r.telemetry.processResult(exitCode)
	if runErr != nil && exitCode == 0 {
		completion.ProcessExitCode = 127
	}
	r.telemetry.setPhase("stage_out")
	stageContext, cancelStage = stageDeadline(ctx, manifest)
	outputs, stageErr := r.stageOut(stageContext, root, manifest)
	cancelStage()
	completion.Outputs = outputs
	if stageErr != nil {
		return r.fail(ctx, manifest, &completion, "STAGE_OUT_FAILED", stageErr, 74)
	}
	completion.StagingStatus = "COMPLETE"
	if completion.ProcessExitCode != 0 {
		completion.FailureType = "PROCESS_FAILED"
		if errors.Is(runErr, ErrCommandDeadline) {
			completion.FailureType = "EXECUTION_TIMEOUT"
		}
		if runErr != nil {
			completion.Message = runErr.Error()
		}
	}
	r.finishTelemetry()
	if err := r.publishCompletion(ctx, manifest, completion); err != nil {
		fmt.Fprintf(os.Stderr, "publish completion manifest: %v\n", err)
		return 74
	}
	return completion.ProcessExitCode
}

func (r *Runner) createWorkDir() (string, func(), error) {
	root := r.WorkRoot
	if root == "" {
		root = os.TempDir()
	}
	dir, err := os.MkdirTemp(root, "nxf-oci-task-")
	return dir, func() {
		if err := os.RemoveAll(dir); err != nil {
			fmt.Fprintf(os.Stderr, "scratch cleanup incomplete for %s: %v\n", dir, err)
		}
	}, err
}

func (r *Runner) stageIn(ctx context.Context, root string, manifest Manifest) error {
	bootstrap := filepath.Join(root, "bootstrap.tar.gz")
	if err := r.download(ctx, manifest.Bootstrap, bootstrap); err != nil {
		return fmt.Errorf("download bootstrap: %w", err)
	}
	if err := extractBootstrap(bootstrap, root); err != nil {
		return fmt.Errorf("extract bootstrap: %w", err)
	}
	if err := os.Remove(bootstrap); err != nil {
		return err
	}
	if err := r.stageInputs(ctx, root, manifest.Inputs); err != nil {
		return err
	}
	if err := os.Chmod(filepath.Join(root, ".command.run"), 0o700); err != nil {
		return fmt.Errorf("make .command.run executable: %w", err)
	}
	return nil
}

func (r *Runner) stageInputs(ctx context.Context, root string, inputs []Object) error {
	limit := r.Transfers
	if limit < 1 {
		limit = 1
	}
	sem := make(chan struct{}, limit)
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	var wait sync.WaitGroup
	var first error
	var mu sync.Mutex
	for _, input := range inputs {
		input := input
		wait.Add(1)
		go func() {
			defer wait.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				return
			}
			destination := filepath.Join(root, input.Path)
			if err := r.download(ctx, input, destination); err != nil {
				mu.Lock()
				if first == nil {
					first = fmt.Errorf("stage input %q: %w", input.Path, err)
					cancel()
				}
				mu.Unlock()
			}
		}()
	}
	wait.Wait()
	return first
}

func executeWrapper(root string, signals <-chan os.Signal) (int, error) {
	return executeWrapperPolicy(root, signals, nil)
}

var ErrCommandDeadline = errors.New("command execution deadline exceeded")

func stageDeadline(ctx context.Context, manifest Manifest) (context.Context, context.CancelFunc) {
	if manifest.Execution != nil && manifest.Execution.StageTimeoutSeconds > 0 {
		return context.WithTimeout(ctx, time.Duration(manifest.Execution.StageTimeoutSeconds)*time.Second)
	}
	return context.WithCancel(ctx)
}

func executeWrapperPolicy(root string, signals <-chan os.Signal, policy *ExecutionPolicy) (int, error) {
	command := exec.Command("/bin/bash", ".command.run")
	command.Dir = root
	command.Stdout = os.Stdout
	command.Stderr = os.Stderr
	command.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	if err := command.Start(); err != nil {
		return 127, fmt.Errorf("start .command.run: %w", err)
	}
	waited := make(chan error, 1)
	go func() { waited <- command.Wait() }()
	var deadline <-chan time.Time
	grace := 10 * time.Second
	if policy != nil {
		timer := time.NewTimer(time.Duration(policy.MaxCommandSeconds) * time.Second)
		defer timer.Stop()
		deadline = timer.C
		grace = time.Duration(policy.TerminationGraceSeconds) * time.Second
	}
	var err error
	timedOut := false
	select {
	case err = <-waited:
		return wrapperExit(err)
	case <-deadline:
		timedOut = true
		_ = syscall.Kill(-command.Process.Pid, syscall.SIGTERM)
	case signal := <-signals:
		unixSignal, ok := signal.(syscall.Signal)
		if !ok {
			unixSignal = syscall.SIGTERM
		}
		_ = syscall.Kill(-command.Process.Pid, unixSignal)
	}
	timer := time.NewTimer(grace)
	defer timer.Stop()
	select {
	case err = <-waited:
	case <-timer.C:
		_ = syscall.Kill(-command.Process.Pid, syscall.SIGKILL)
		err = <-waited
	}
	if timedOut {
		return 124, ErrCommandDeadline
	}
	return wrapperExit(err)
}

func wrapperExit(err error) (int, error) {
	if err == nil {
		return 0, nil
	}
	var exitError *exec.ExitError
	if errors.As(err, &exitError) {
		if status, ok := exitError.Sys().(syscall.WaitStatus); ok && status.Signaled() {
			return 128 + int(status.Signal()), err
		}
		return exitError.ExitCode(), err
	}
	return 127, err
}

func (r *Runner) stageOut(ctx context.Context, root string, manifest Manifest) ([]Object, error) {
	paths, err := collectOutputs(root, append(append([]string{}, manifest.Outputs.Include...), diagnostics...))
	if err != nil {
		return nil, err
	}
	outputs := make([]Object, 0, len(paths))
	for _, item := range paths {
		relative := item.path
		local := filepath.Join(root, relative)
		objectPath := filepath.ToSlash(relative)
		if item.directory {
			objectPath += "/"
		}
		uri, err := JoinObjectURI(manifest.WorkURI, objectPath)
		if err != nil {
			return outputs, err
		}
		location, _ := ParseObjectURI(uri)
		if item.directory {
			if err := r.uploadDirectory(ctx, location); err != nil {
				return outputs, fmt.Errorf("upload directory %q: %w", relative, err)
			}
			outputs = append(outputs, Object{URI: uri, Path: filepath.ToSlash(relative), Size: 0})
			continue
		}
		info, err := os.Stat(local)
		if err != nil {
			return outputs, err
		}
		checksum, err := r.measuredChecksum(local)
		if err != nil {
			return outputs, err
		}
		if err := r.uploadFile(ctx, location, local, info.Size(), "application/octet-stream"); err != nil {
			return outputs, fmt.Errorf("upload %q: %w", relative, err)
		}
		outputs = append(outputs, Object{URI: uri, Path: filepath.ToSlash(relative), Size: info.Size(), Checksum: "sha256:" + checksum})
	}
	return outputs, nil
}

func collectOutputs(root string, patterns []string) ([]collectedOutput, error) {
	matched := make(map[string]bool)
	err := filepath.WalkDir(root, func(path string, entry os.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if path == root {
			return nil
		}
		relative, err := filepath.Rel(root, path)
		if err != nil {
			return err
		}
		slashed := filepath.ToSlash(relative)
		ok, err := matchesOutput(patterns, slashed, true)
		if err != nil {
			return err
		}
		if ok {
			if entry.IsDir() {
				matched[relative] = true
				return nil
			}
			info, err := entry.Info()
			if err != nil {
				return err
			}
			if info.Mode().IsRegular() {
				matched[relative] = false
				return nil
			}
			if info.Mode()&os.ModeSymlink != 0 {
				// Nextflow modules commonly publish lightweight directory trees
				// whose files are symlinks to staged inputs. Object Storage has no
				// symlink representation, so upload the target bytes under the
				// declared output path. stageOut uses os.Stat and os.Open below,
				// which intentionally dereference the same link.
				target, err := os.Stat(path)
				if err != nil {
					return fmt.Errorf("resolve output symlink %q: %w", relative, err)
				}
				if target.Mode().IsRegular() {
					matched[relative] = false
					return nil
				}
				return fmt.Errorf(
					"output symlink %q must resolve to a regular file, got %s",
					relative,
					target.Mode(),
				)
			}
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	keys := make([]string, 0, len(matched))
	for path := range matched {
		keys = append(keys, path)
	}
	sort.Strings(keys)
	result := make([]collectedOutput, 0, len(keys))
	for _, path := range keys {
		result = append(result, collectedOutput{path: path, directory: matched[path]})
	}
	return result, nil
}

func matchesOutput(patterns []string, path string, includeAncestors bool) (bool, error) {
	candidate := path
	for {
		for _, pattern := range patterns {
			ok, err := doublestar.PathMatch(pattern, candidate)
			if err != nil {
				return false, fmt.Errorf("invalid output pattern %q: %w", pattern, err)
			}
			if ok {
				return true, nil
			}
		}
		if !includeAncestors {
			return false, nil
		}
		separator := strings.LastIndex(candidate, "/")
		if separator < 0 {
			return false, nil
		}
		candidate = candidate[:separator]
	}
}

func (r *Runner) download(ctx context.Context, object Object, destination string) error {
	location, err := ParseObjectURI(object.URI)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(destination), 0o700); err != nil {
		return err
	}
	if store, ok := r.Store.(RangeObjectStore); ok && object.Size > downloadRangeSize {
		return r.downloadRanges(ctx, store, object, location, destination, downloadRangeSize)
	}
	err = r.Retry.Do(ctx, "download "+object.URI, func() error {
		started := time.Now()
		var written int64
		succeeded := false
		defer func() { r.telemetry.transfer("download", written, time.Since(started), !succeeded) }()
		body, err := r.Store.Get(ctx, location)
		if err != nil {
			return err
		}
		defer body.Close()
		file, err := os.OpenFile(destination, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
		if err != nil {
			return err
		}
		var copyErr error
		written, copyErr = io.Copy(file, body)
		closeErr := file.Close()
		if copyErr != nil {
			return copyErr
		}
		if closeErr != nil {
			return closeErr
		}
		if written != object.Size {
			return fmt.Errorf("size mismatch: expected %d, received %d", object.Size, written)
		}
		if object.Checksum != "" {
			actual, err := r.measuredChecksum(destination)
			if err != nil {
				return err
			}
			expected := strings.TrimPrefix(object.Checksum, "sha256:")
			if !strings.EqualFold(expected, actual) {
				return fmt.Errorf("checksum mismatch: expected %s, received sha256:%s", object.Checksum, actual)
			}
		}
		succeeded = true
		return nil
	})
	if err != nil {
		_ = os.Remove(destination)
	}
	return err
}

func (r *Runner) uploadFile(ctx context.Context, location ObjectURI, path string, size int64, contentType string) error {
	return r.Retry.Do(ctx, "upload "+location.String(), func() error {
		file, err := os.Open(path)
		if err != nil {
			return err
		}
		if r.BeforePut != nil {
			r.BeforePut(location)
		}
		started := time.Now()
		err = r.Store.Put(ctx, location, file, size, contentType)
		var uploaded int64
		if err == nil {
			uploaded = size
		}
		r.telemetry.transfer("upload", uploaded, time.Since(started), err != nil)
		return err
	})
}

func (r *Runner) uploadDirectory(ctx context.Context, location ObjectURI) error {
	return r.Retry.Do(ctx, "upload "+location.String(), func() error {
		if r.BeforePut != nil {
			r.BeforePut(location)
		}
		return r.Store.Put(ctx, location, io.NopCloser(bytes.NewReader(nil)), 0, "application/x-directory")
	})
}

func (r *Runner) getBytes(ctx context.Context, location ObjectURI) ([]byte, error) {
	var result []byte
	err := r.Retry.Do(ctx, "download manifest", func() error {
		body, err := r.Store.Get(ctx, location)
		if err != nil {
			return err
		}
		defer body.Close()
		result, err = io.ReadAll(io.LimitReader(body, 16<<20))
		return err
	})
	return result, err
}

func (r *Runner) publishCompletion(ctx context.Context, manifest Manifest, completion Completion) error {
	data, err := json.Marshal(completion)
	if err != nil {
		return err
	}
	location, err := ParseObjectURI(manifest.CompletionURI)
	if err != nil {
		return err
	}
	return r.Retry.Do(ctx, "publish completion", func() error {
		if r.BeforePut != nil {
			r.BeforePut(location)
		}
		return r.Store.Put(ctx, location, io.NopCloser(bytes.NewReader(data)), int64(len(data)), "application/json")
	})
}

func (r *Runner) fail(ctx context.Context, manifest Manifest, completion *Completion, failureType string, cause error, code int) int {
	completion.FailureType = failureType
	completion.Message = cause.Error()
	r.finishTelemetry()
	if err := r.publishCompletion(ctx, manifest, *completion); err != nil {
		fmt.Fprintf(os.Stderr, "%s; additionally failed to publish completion: %v\n", cause, err)
	} else {
		fmt.Fprintln(os.Stderr, cause)
	}
	return code
}

func (r *Runner) finishTelemetry() {
	if r.telemetry != nil {
		r.telemetry.finish()
		r.telemetry = nil
	}
}

func (r *Runner) measuredChecksum(path string) (string, error) {
	started := time.Now()
	value, err := checksumFile(path)
	var count int64
	if err == nil {
		if info, e := os.Stat(path); e == nil {
			count = info.Size()
		}
	}
	r.telemetry.transfer("checksum", count, time.Since(started), err != nil)
	return value, err
}

func checksumFile(path string) (string, error) {
	file, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer file.Close()
	digest := sha256.New()
	if _, err := io.Copy(digest, file); err != nil {
		return "", err
	}
	return hex.EncodeToString(digest.Sum(nil)), nil
}
