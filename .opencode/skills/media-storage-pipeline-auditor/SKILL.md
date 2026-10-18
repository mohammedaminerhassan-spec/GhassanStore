---
name: media-storage-pipeline-auditor
description: Audit GhassanStore media uploads, local disk usage, CDN URLs, private asset authorization and image/video processing paths.
compatibility: opencode
---

# Media and Storage Pipeline Auditor

## Trace the whole byte path
For each media workflow, trace source → Android multipart/presigned request → Nginx buffering/body limit → Drogon parser/worker → signature/MIME validation → quota → physical storage/object bucket → DB metadata/ownership → returned URL → public CDN/read auth → cleanup/deletion. Verify every hop; a field named `cdn_url` is not evidence of object storage.

## GhassanStore initial observation
`MediaController.cc` calls `saveAs` under `MediaCleanup::uploadBase()` and registers `StorageKind::Local`; `MediaCleanup::publicUrlFor()` prefixes with `CDN_BASE_URL`/`BASE_URL` but doesn't itself upload bytes. Compose mounts `./uploads` into backend and Nginx. Reverify before changes.

## Rules
- Do not switch storage providers without a migration plan and tests for existing files, URL compatibility, access controls, cleanup, retries and rollback.
- Prefer direct signed uploads to object storage for large media when security/architecture allow, so the application server handles auth/metadata rather than relaying every byte.
- Enforce content-signature validation, size limits, private/public separation, SSRF controls for remote image URLs, quotas and cleanup idempotency.
- Streaming must be genuinely bounded; avoid reading entire media into RAM, copying base64 blobs between layers, or placing payload bytes into large task closures.
- Test near-full disk, inode exhaustion, partial uploads, client disconnect, DB outage, duplicate retries and deletion cleanup.
- Treat private media, signed URLs and CDN cache rules as authorization-sensitive. Avoid exposing private uploads through a static path.

## Metrics and acceptance
Measure upload/download latency at multiple sizes, RSS per concurrent upload, temporary disk use, disk queue/IOPS, failure rates, storage provider latency, CDN cache status and post-redeploy persistence. Confirm bytes can be read externally only as intended.
