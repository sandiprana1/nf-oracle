// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"context"
	"fmt"
	"io"
	"os"
	"strings"
	"time"
)

const downloadRangeSize int64 = 64 << 20
const downloadRangeTimeout = 5 * time.Minute

// Download one range at a time per input, within the existing Transfers limit.
// Only the current range is rewound on failure; completed ranges are retained.
// The partial file is private to this task and removed if the download fails.
func (r *Runner) downloadRanges(ctx context.Context, store RangeObjectStore, object Object, location ObjectURI, destination string, partSize int64) (err error) {
	if partSize <= 0 {
		return fmt.Errorf("download range size must be positive")
	}
	var identity ObjectIdentity
	err = r.Retry.Do(ctx, "inspect download "+object.URI, func() error {
		attempt, cancel := context.WithTimeout(ctx, downloadRangeTimeout)
		defer cancel()
		var statErr error
		identity, statErr = store.Stat(attempt, location)
		return statErr
	})
	if err != nil {
		return err
	}
	if identity.Size != object.Size || strings.TrimSpace(identity.ETag) == "" || strings.TrimSpace(identity.ETag) == "*" {
		return fmt.Errorf("download metadata does not match the expected size %d or lacks a pinned ETag", object.Size)
	}
	file, err := os.OpenFile(destination, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	defer func() {
		closeErr := file.Close()
		if err == nil {
			err = closeErr
		}
		if err != nil {
			_ = os.Remove(destination)
		}
	}()
	for start := int64(0); start < object.Size; {
		length := min(partSize, object.Size-start)
		end := start + length - 1
		err = r.Retry.Do(ctx, fmt.Sprintf("download %s bytes %d-%d", object.URI, start, end), func() error {
			attempt, cancel := context.WithTimeout(ctx, downloadRangeTimeout)
			defer cancel()
			started := time.Now()
			var written int64
			succeeded := false
			defer func() { r.telemetry.transfer("download", written, time.Since(started), !succeeded) }()
			if err := file.Truncate(start); err != nil {
				return err
			}
			if _, err := file.Seek(start, io.SeekStart); err != nil {
				return err
			}
			body, err := store.GetRange(attempt, location, identity, start, end)
			if err != nil {
				return err
			}
			// Read one extra byte at most, so an oversized body is rejected without
			// allowing an ignored Range header to consume the entire object.
			written, err = io.Copy(file, io.LimitReader(body, length+1))
			closeErr := body.Close()
			if err != nil {
				return err
			}
			if closeErr != nil {
				return closeErr
			}
			if written != length {
				return fmt.Errorf("range size mismatch: expected %d, received %d", length, written)
			}
			succeeded = true
			return nil
		})
		if err != nil {
			return err
		}
		start += length
	}
	if object.Checksum != "" {
		actual, err := r.measuredChecksum(destination)
		if err != nil {
			return err
		}
		if expected := strings.TrimPrefix(object.Checksum, "sha256:"); !strings.EqualFold(expected, actual) {
			return fmt.Errorf("checksum mismatch: expected %s, received sha256:%s", object.Checksum, actual)
		}
	}
	return nil
}
