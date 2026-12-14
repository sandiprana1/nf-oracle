// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"fmt"
	"net/url"
	"path"
	"strings"
)

type ObjectURI struct {
	Bucket string
	Key    string
}

func (u ObjectURI) String() string {
	return (&url.URL{Scheme: "oci", Host: u.Bucket, Path: "/" + u.Key}).String()
}

func ParseObjectURI(value string) (ObjectURI, error) {
	parsed, err := url.Parse(value)
	if err != nil {
		return ObjectURI{}, fmt.Errorf("invalid OCI Object Storage URI %q: %w", value, err)
	}
	if parsed.Scheme != "oci" || parsed.Host == "" || parsed.User != nil || parsed.RawQuery != "" || parsed.Fragment != "" {
		return ObjectURI{}, fmt.Errorf("invalid OCI Object Storage URI %q; expected oci://bucket/key", value)
	}
	key, err := url.PathUnescape(strings.TrimPrefix(parsed.EscapedPath(), "/"))
	if err != nil || key == "" {
		return ObjectURI{}, fmt.Errorf("OCI Object Storage URI must include an object key: %q", value)
	}
	return ObjectURI{Bucket: parsed.Host, Key: key}, nil
}

func JoinObjectURI(base, relative string) (string, error) {
	root, err := ParseObjectURI(base)
	if err != nil {
		return "", err
	}
	root.Key = path.Join(root.Key, relative)
	if strings.HasSuffix(relative, "/") {
		root.Key += "/"
	}
	return root.String(), nil
}
