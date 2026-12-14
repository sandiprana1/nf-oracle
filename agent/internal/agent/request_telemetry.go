// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"crypto/tls"
	"net/http"
	"net/http/httptrace"
	"sync"
	"time"

	"github.com/oracle/oci-go-sdk/v65/common"
)

type telemetryRequestKey struct{}
type requestObserver func(map[string]float64, int, bool)

type observedHTTPClient struct {
	base     common.HTTPRequestDispatcher
	observer func() requestObserver
}

func (s *OCIStore) setRequestObserver(observer requestObserver) {
	s.observerMu.Lock()
	defer s.observerMu.Unlock()
	s.requestObserver = observer
}

func (s *OCIStore) getRequestObserver() requestObserver {
	s.observerMu.RLock()
	defer s.observerMu.RUnlock()
	return s.requestObserver
}

// These are client timings to response headers, not server-side latency, TCP
// RTT, disk latency or end-to-end body duration. URLs/headers are never recorded.
func (c observedHTTPClient) Do(request *http.Request) (*http.Response, error) {
	observer := c.observer()
	if observer == nil || request.Context().Value(telemetryRequestKey{}) != nil {
		return c.base.Do(request)
	}
	started := time.Now()
	var mu sync.Mutex
	values := map[string]float64{}
	var dns, tlsStart time.Time
	connects := map[string]time.Time{}
	trace := &httptrace.ClientTrace{
		DNSStart: func(httptrace.DNSStartInfo) { mu.Lock(); defer mu.Unlock(); dns = time.Now() },
		DNSDone: func(httptrace.DNSDoneInfo) {
			mu.Lock()
			defer mu.Unlock()
			if !dns.IsZero() {
				values["dns_seconds"] += time.Since(dns).Seconds()
			}
		},
		ConnectStart: func(network, address string) { mu.Lock(); defer mu.Unlock(); connects[network+address] = time.Now() },
		ConnectDone: func(network, address string, _ error) {
			mu.Lock()
			defer mu.Unlock()
			if start, ok := connects[network+address]; ok {
				values["connect_seconds"] += time.Since(start).Seconds()
			}
		},
		TLSHandshakeStart: func() { mu.Lock(); defer mu.Unlock(); tlsStart = time.Now() },
		TLSHandshakeDone: func(tls.ConnectionState, error) {
			mu.Lock()
			defer mu.Unlock()
			if !tlsStart.IsZero() {
				values["tls_seconds"] += time.Since(tlsStart).Seconds()
			}
		},
		GotFirstResponseByte: func() {
			mu.Lock()
			defer mu.Unlock()
			values["time_to_first_byte_seconds"] = time.Since(started).Seconds()
		},
	}
	response, err := c.base.Do(request.WithContext(httptrace.WithClientTrace(request.Context(), trace)))
	mu.Lock()
	values["response_headers_seconds"] = time.Since(started).Seconds()
	copy := map[string]float64{}
	for key, value := range values {
		copy[key] = value
	}
	mu.Unlock()
	status := 0
	if response != nil {
		status = response.StatusCode
	}
	observer(copy, status, err != nil)
	return response, err
}
