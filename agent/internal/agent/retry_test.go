// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestRetryEventuallySucceeds(t *testing.T) {
	count := 0
	policy := RetryPolicy{Attempts: 3, Base: time.Microsecond, Max: time.Microsecond}
	err := policy.Do(context.Background(), "test", func() error {
		count++
		if count < 3 {
			return errors.New("transient")
		}
		return nil
	})
	if err != nil || count != 3 {
		t.Fatalf("got error=%v count=%d", err, count)
	}
}

func TestRetryIsBounded(t *testing.T) {
	count := 0
	policy := RetryPolicy{Attempts: 2, Base: time.Microsecond, Max: time.Microsecond}
	err := policy.Do(context.Background(), "test", func() error {
		count++
		return errors.New("still broken")
	})
	if err == nil || count != 2 {
		t.Fatalf("got error=%v count=%d", err, count)
	}
}

func TestRetryDoesNotStartWorkAfterCancellation(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	count := 0
	err := DefaultRetryPolicy().Do(ctx, "canceled download", func() error { count++; return nil })
	if !errors.Is(err, context.Canceled) || count != 0 {
		t.Fatalf("canceled retry started work: count=%d err=%v", count, err)
	}
}
