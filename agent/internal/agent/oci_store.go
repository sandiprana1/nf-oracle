// Copyright 2013-2026, Seqera Labs
// Licensed under the Apache License, Version 2.0.
package agent

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync"

	"github.com/oracle/oci-go-sdk/v65/common"
	"github.com/oracle/oci-go-sdk/v65/common/auth"
	"github.com/oracle/oci-go-sdk/v65/objectstorage"
	"github.com/oracle/oci-go-sdk/v65/objectstorage/transfer"
)

type OCIStore struct {
	client             objectstorage.ObjectStorageClient
	namespace          string
	mu                 sync.Mutex
	multipartThreshold int64
	partSize           int64
	partConcurrency    int
	requestObserver    requestObserver
	observerMu         sync.RWMutex
}

func NewResourcePrincipalStore(ctx context.Context) (*OCIStore, error) {
	if err := applyBatchRegionFallback(); err != nil {
		return nil, err
	}
	if err := applyDNSResolverOverride(); err != nil {
		return nil, err
	}
	provider, err := auth.ResourcePrincipalConfigurationProvider()
	if err != nil {
		return nil, fmt.Errorf("initialize OCI Batch resource principal: %w", err)
	}
	client, err := objectstorage.NewObjectStorageClientWithConfigurationProvider(provider)
	if err != nil {
		return nil, fmt.Errorf("initialize OCI Object Storage client: %w", err)
	}
	store := &OCIStore{
		client:             client,
		multipartThreshold: envInt64("NXF_OCI_AGENT_MULTIPART_THRESHOLD", 128<<20),
		partSize:           envInt64("NXF_OCI_AGENT_PART_SIZE", 64<<20),
		partConcurrency:    envInt("NXF_OCI_AGENT_TRANSFERS", 4),
	}
	store.client.HTTPClient = observedHTTPClient{base: client.HTTPClient, observer: store.getRequestObserver}
	return store, nil
}

func applyDNSResolverOverride() error {
	value := strings.TrimSpace(os.Getenv("NXF_OCI_DNS_SERVER"))
	if value == "" {
		return nil
	}
	address, err := normalizeDNSServer(value)
	if err != nil {
		return fmt.Errorf("configure OCI task DNS resolver: %w", err)
	}
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			return (&net.Dialer{}).DialContext(ctx, network, address)
		},
	}
	return nil
}

func normalizeDNSServer(value string) (string, error) {
	value = strings.TrimSpace(value)
	if ip := net.ParseIP(value); ip != nil {
		return net.JoinHostPort(ip.String(), "53"), nil
	}
	host, port, err := net.SplitHostPort(value)
	ip := net.ParseIP(host)
	if err != nil || ip == nil {
		return "", fmt.Errorf("NXF_OCI_DNS_SERVER must be an IP literal with an optional port")
	}
	portNumber, err := strconv.Atoi(port)
	if err != nil || portNumber < 1 || portNumber > 65535 {
		return "", fmt.Errorf("NXF_OCI_DNS_SERVER port must be between 1 and 65535")
	}
	return net.JoinHostPort(ip.String(), port), nil
}

func applyBatchRegionFallback() error {
	if strings.TrimSpace(os.Getenv(auth.ResourcePrincipalRegionEnvVar)) != "" {
		return nil
	}
	region := strings.TrimSpace(os.Getenv("NXF_OCI_REGION"))
	if region == "" {
		return nil
	}
	if err := os.Setenv(auth.ResourcePrincipalRegionEnvVar, region); err != nil {
		return fmt.Errorf("configure OCI Batch resource principal region: %w", err)
	}
	return nil
}

func (s *OCIStore) namespaceName(ctx context.Context) (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.namespace != "" {
		return s.namespace, nil
	}
	response, err := s.client.GetNamespace(ctx, objectstorage.GetNamespaceRequest{})
	if err != nil {
		return "", fmt.Errorf("discover Object Storage namespace: %w", err)
	}
	if response.Value == nil || *response.Value == "" {
		return "", fmt.Errorf("Object Storage GetNamespace returned an empty namespace")
	}
	s.namespace = *response.Value
	return s.namespace, nil
}

func (s *OCIStore) Get(ctx context.Context, location ObjectURI) (io.ReadCloser, error) {
	namespace, err := s.namespaceName(ctx)
	if err != nil {
		return nil, err
	}
	response, err := s.client.GetObject(ctx, objectstorage.GetObjectRequest{
		NamespaceName: common.String(namespace),
		BucketName:    common.String(location.Bucket),
		ObjectName:    common.String(location.Key),
	})
	if err != nil {
		return nil, err
	}
	return response.Content, nil
}

func (s *OCIStore) Stat(ctx context.Context, location ObjectURI) (ObjectIdentity, error) {
	namespace, err := s.namespaceName(ctx)
	if err != nil {
		return ObjectIdentity{}, err
	}
	noRetry := common.NoRetryPolicy()
	response, err := s.client.HeadObject(ctx, objectstorage.HeadObjectRequest{
		NamespaceName: common.String(namespace), BucketName: common.String(location.Bucket),
		ObjectName:      common.String(location.Key),
		RequestMetadata: common.RequestMetadata{RetryPolicy: &noRetry},
	})
	if err != nil {
		return ObjectIdentity{}, err
	}
	if response.ContentLength == nil || *response.ContentLength < 0 || response.ETag == nil ||
		strings.TrimSpace(*response.ETag) == "" || strings.TrimSpace(*response.ETag) == "*" {
		return ObjectIdentity{}, fmt.Errorf("object metadata lacks a valid size or ETag")
	}
	identity := ObjectIdentity{Size: *response.ContentLength, ETag: *response.ETag}
	if response.VersionId != nil {
		identity.VersionID = *response.VersionId
	}
	return identity, nil
}

func (s *OCIStore) GetRange(ctx context.Context, location ObjectURI, identity ObjectIdentity, start, end int64) (io.ReadCloser, error) {
	if start < 0 || end < start || end >= identity.Size || strings.TrimSpace(identity.ETag) == "" || strings.TrimSpace(identity.ETag) == "*" {
		return nil, fmt.Errorf("invalid object identity or download range")
	}
	namespace, err := s.namespaceName(ctx)
	if err != nil {
		return nil, err
	}
	noRetry := common.NoRetryPolicy()
	request := objectstorage.GetObjectRequest{
		NamespaceName: common.String(namespace), BucketName: common.String(location.Bucket),
		ObjectName: common.String(location.Key), IfMatch: common.String(identity.ETag),
		Range:           common.String(fmt.Sprintf("bytes=%d-%d", start, end)),
		RequestMetadata: common.RequestMetadata{RetryPolicy: &noRetry},
	}
	if identity.VersionID != "" {
		request.VersionId = common.String(identity.VersionID)
	}
	response, err := s.client.GetObject(ctx, request)
	if err != nil {
		if response.Content != nil {
			_ = response.Content.Close()
		}
		return nil, err
	}
	expectedRange := fmt.Sprintf("bytes %d-%d/%d", start, end, identity.Size)
	if response.RawResponse == nil || response.RawResponse.StatusCode != http.StatusPartialContent ||
		response.Content == nil || response.ContentRange == nil || *response.ContentRange != expectedRange ||
		response.ContentLength == nil || *response.ContentLength != end-start+1 ||
		response.ETag == nil || *response.ETag != identity.ETag ||
		(identity.VersionID != "" && (response.VersionId == nil || *response.VersionId != identity.VersionID)) {
		if response.Content != nil {
			_ = response.Content.Close()
		}
		return nil, fmt.Errorf("object range response does not match the pinned identity, size or requested range %s", expectedRange)
	}
	return response.Content, nil
}

func (s *OCIStore) Put(ctx context.Context, location ObjectURI, body io.ReadCloser, size int64, contentType string) error {
	defer body.Close()
	namespace, err := s.namespaceName(ctx)
	if err != nil {
		return err
	}
	if size >= s.multipartThreshold && size > 0 {
		manager := transfer.NewUploadManager()
		response, uploadErr := manager.UploadStream(ctx, transfer.UploadStreamRequest{
			UploadRequest: transfer.UploadRequest{
				NamespaceName:                       common.String(namespace),
				BucketName:                          common.String(location.Bucket),
				ObjectName:                          common.String(location.Key),
				ContentType:                         common.String(contentType),
				PartSize:                            common.Int64(s.partSize),
				NumberOfGoroutines:                  common.Int(s.partConcurrency),
				EnableMultipartChecksumVerification: common.Bool(true),
				ObjectStorageClient:                 &s.client,
			},
			StreamReader: body,
		})
		if uploadErr != nil && response.MultipartUploadResponse != nil && response.UploadID != nil {
			_, abortErr := s.client.AbortMultipartUpload(ctx, objectstorage.AbortMultipartUploadRequest{
				NamespaceName: common.String(namespace),
				BucketName:    common.String(location.Bucket),
				ObjectName:    common.String(location.Key),
				UploadId:      response.UploadID,
			})
			if abortErr != nil {
				return fmt.Errorf("multipart upload failed: %w (cleanup also failed: %v)", uploadErr, abortErr)
			}
		}
		return uploadErr
	}
	_, err = s.client.PutObject(ctx, objectstorage.PutObjectRequest{
		NamespaceName: common.String(namespace),
		BucketName:    common.String(location.Bucket),
		ObjectName:    common.String(location.Key),
		ContentLength: common.Int64(size),
		ContentType:   common.String(contentType),
		PutObjectBody: body,
	})
	return err
}

func envInt64(name string, fallback int64) int64 {
	value, err := strconv.ParseInt(os.Getenv(name), 10, 64)
	if err != nil || value <= 0 {
		return fallback
	}
	return value
}

func envInt(name string, fallback int) int {
	value, err := strconv.Atoi(os.Getenv(name))
	if err != nil || value <= 0 {
		return fallback
	}
	return value
}
