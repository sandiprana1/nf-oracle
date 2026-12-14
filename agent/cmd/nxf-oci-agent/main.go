// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"syscall"

	"github.com/nextflow-io/nextflow/plugins/nf-oracle/agent/internal/agent"
)

var version = "dev"

func main() {
	os.Exit(run(os.Args[1:]))
}

func run(args []string) int {
	if len(args) == 0 {
		usage()
		return 64
	}
	if args[0] == "version" || args[0] == "--version" {
		if len(args) == 2 && args[1] == "--json" {
			_ = json.NewEncoder(os.Stdout).Encode(map[string]any{"schema_version": 1, "agent_version": version,
				"manifest_schemas": []int{1, 2}, "completion_schemas": []int{1},
				"features": []string{"agent-command-deadline-v1", "structured-failure-v1"}})
			return 0
		}
		fmt.Println(version)
		return 0
	}
	ctx := context.Background()
	store, err := agent.NewResourcePrincipalStore(ctx)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 70
	}
	switch args[0] {
	case "run":
		flags := flag.NewFlagSet("run", flag.ContinueOnError)
		manifest := flags.String("manifest", "", "oci:// URI of task manifest")
		if err := flags.Parse(args[1:]); err != nil || *manifest == "" {
			fmt.Fprintln(os.Stderr, "usage: nxf-oci-agent run --manifest oci://bucket/key")
			return 64
		}
		runner := agent.NewRunner(store)
		if value, err := strconv.Atoi(os.Getenv("NXF_OCI_AGENT_TRANSFERS")); err == nil && value > 0 {
			runner.Transfers = value
		}
		if value, err := strconv.Atoi(os.Getenv("NXF_OCI_AGENT_MAX_ATTEMPTS")); err == nil && value > 0 {
			runner.Retry.Attempts = value
		}
		signals := make(chan os.Signal, 1)
		signal.Notify(signals, syscall.SIGINT, syscall.SIGTERM)
		defer signal.Stop(signals)
		return runner.Run(ctx, *manifest, signals)
	case "get":
		if len(args) != 3 {
			fmt.Fprintln(os.Stderr, "usage: nxf-oci-agent get oci://bucket/key local-file")
			return 64
		}
		return get(ctx, store, args[1], args[2])
	case "put":
		if len(args) != 3 {
			fmt.Fprintln(os.Stderr, "usage: nxf-oci-agent put local-file oci://bucket/key")
			return 64
		}
		return put(ctx, store, args[1], args[2])
	default:
		usage()
		return 64
	}
}

func get(ctx context.Context, store agent.ObjectStore, source, target string) int {
	location, err := agent.ParseObjectURI(source)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 64
	}
	body, err := store.Get(ctx, location)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 74
	}
	defer body.Close()
	if err := os.MkdirAll(filepath.Dir(target), 0o700); err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 74
	}
	file, err := os.Create(target)
	if err == nil {
		_, err = io.Copy(file, body)
		if closeErr := file.Close(); err == nil {
			err = closeErr
		}
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 74
	}
	return 0
}

func put(ctx context.Context, store agent.ObjectStore, source, target string) int {
	location, err := agent.ParseObjectURI(target)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 64
	}
	file, err := os.Open(source)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 74
	}
	info, err := file.Stat()
	if err == nil {
		err = store.Put(ctx, location, file, info.Size(), "application/octet-stream")
	} else {
		_ = file.Close()
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 74
	}
	return 0
}

func usage() {
	fmt.Fprintln(os.Stderr, "usage: nxf-oci-agent {run|get|put|version} ...")
}
