// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"context"
	"fmt"
	"math/rand/v2"
	"time"
)

type RetryPolicy struct {
	Attempts int
	Base     time.Duration
	Max      time.Duration
}

func DefaultRetryPolicy() RetryPolicy {
	return RetryPolicy{Attempts: 5, Base: 250 * time.Millisecond, Max: 8 * time.Second}
}

func (p RetryPolicy) Do(ctx context.Context, name string, operation func() error) error {
	attempts := p.Attempts
	if attempts < 1 {
		attempts = 1
	}
	var last error
	for attempt := 1; attempt <= attempts; attempt++ {
		if err := ctx.Err(); err != nil {
			return fmt.Errorf("%s canceled: %w", name, err)
		}
		if err := operation(); err == nil {
			return nil
		} else {
			last = err
		}
		if attempt == attempts {
			break
		}
		capDelay := p.Base << (attempt - 1)
		if capDelay > p.Max {
			capDelay = p.Max
		}
		delay := time.Duration(rand.Int64N(int64(capDelay) + 1))
		select {
		case <-ctx.Done():
			return fmt.Errorf("%s canceled: %w", name, ctx.Err())
		case <-time.After(delay):
		}
	}
	return fmt.Errorf("%s failed after %d attempts: %w", name, attempts, last)
}
