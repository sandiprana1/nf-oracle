// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"context"
	"io"
)

// ObjectStore deliberately exposes only streaming primitives required by the agent.
type ObjectStore interface {
	Get(context.Context, ObjectURI) (io.ReadCloser, error)
	Put(context.Context, ObjectURI, io.ReadCloser, int64, string) error
}

// ObjectIdentity pins a download to one immutable representation. ETag is
// required; VersionID additionally selects that version in versioned buckets.
type ObjectIdentity struct {
	Size      int64
	ETag      string
	VersionID string
}

// RangeObjectStore is an optional extension for large input downloads. GetRange
// must enforce identity and validate the response status, byte range and size
// before returning a body. It must never fall back to an unconditional GET.
type RangeObjectStore interface {
	Stat(context.Context, ObjectURI) (ObjectIdentity, error)
	GetRange(context.Context, ObjectURI, ObjectIdentity, int64, int64) (io.ReadCloser, error)
}
