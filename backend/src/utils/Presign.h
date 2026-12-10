#pragma once
#include <memory>
#include <mutex>
#include <string>

namespace utils
{
// Presigned direct uploads.
//
// The problem this solves
// ----------------------
// Today every byte of every reel, photo and voice note is uploaded to the
// backend, buffered by the backend and written to the backend's disk. That
// is the single most expensive thing the service does:
//
//   * the request body is buffered in memory (up to 1 MB per request) and
//     the rest spills to a temporary file on the backend's disk,
//   * the file is read back, hashed, validated and copied again,
//   * the backend's outbound bandwidth is spent on bytes that have no
//     business being there, and the same bytes are served back to every
//     viewer out of the same container.
//
// With a presigned upload the backend only signs a URL. The device uploads
// the file straight to the object store, and the backend only ever handles
// the metadata, which lives in Postgres. The backend stops being a file
// server, and the reels feature stops being the thing that takes the
// instance down.
//
// The signature is AWS Signature Version 4, which is what Cloudflare R2,
// Amazon S3, MinIO and the S3 compatible API of Oracle Cloud Object
// Storage all speak. It is implemented here with OpenSSL only, so no new
// dependency and no vendor SDK has to be built into the image.
//
// Configuration (all optional, the feature is off when they are missing):
//   STORAGE_UPLOAD_ENDPOINT  https://<account>.r2.cloudflarestorage.com
//   STORAGE_UPLOAD_BUCKET    videos
//   STORAGE_UPLOAD_REGION    auto            (R2 uses "auto")
//   STORAGE_UPLOAD_ACCESS_KEY_ID
//   STORAGE_UPLOAD_SECRET_ACCESS_KEY
//   STORAGE_UPLOAD_PUBLIC_BASE  https://cdn.example.com  (optional)
//   STORAGE_UPLOAD_EXPIRES   900             (seconds)
//   STORAGE_UPLOAD_MAX_BYTES 67108864        (64 MB)
//   STORAGE_UPLOAD_SERVICE   s3
//
// When the feature is off the backend keeps serving the media through its
// own upload endpoint, so nothing breaks and the device can fall back.
struct PresignConfig
{
    bool enabled{false};
    std::string endpoint;
    std::string bucket;
    std::string region{"auto"};
    std::string accessKeyId;
    std::string secretAccessKey;
    std::string publicBase;
    int expiresSeconds{900};
    long long maxBytes{64LL * 1024 * 1024};
    std::string service{"s3"};
};

struct PresignedUpload
{
    std::string uploadUrl;
    std::string objectKey;
    std::string publicUrl;
    std::string contentType;
    int expiresIn{0};
    long long maxBytes{0};
};

class Presigner
{
  public:
    static Presigner& instance();

    // Reads the configuration from the environment. Safe to call more than
    // once; the last call wins.
    void configureFromEnv();

    bool enabled() const
    {
        return snapshot()->enabled;
    }

    // Copy of the current configuration (snapshot; safe to hold across a
    // concurrent configureFromEnv()).
    PresignConfig config() const
    {
        return *snapshot();
    }

    // Builds a presigned PUT URL for the given object key. Returns false and
    // fills `error` when the presigner is not configured or the key is not
    // acceptable.
    bool presignPut(const std::string& objectKey,
                    const std::string& contentType,
                    long long maxBytes,
                    PresignedUpload& out,
                    std::string& error) const;

    // Builds a presigned DELETE URL for the given object key. The object
    // store needs a signed DELETE before it removes an object, so the
    // device cannot delete an upload with a plain request.
    bool presignDelete(const std::string& objectKey,
                       std::string& url,
                       std::string& error) const;
    bool presignHead(const std::string& objectKey,
                     std::string& url,
                     std::string& error) const;
    bool presignGet(const std::string& objectKey,
                    std::string& url,
                    std::string& error) const;

    // The public URL of an object, used to store in the database.
    std::string publicUrl(const std::string& objectKey) const;

    // The object key of a public URL that this presigner produced. Returns
    // an empty string when the URL does not belong to this bucket.
    std::string keyFromPublicUrl(const std::string& url) const;

  private:
    std::shared_ptr<const PresignConfig> snapshot() const;
    mutable std::mutex configMtx_;
    std::shared_ptr<const PresignConfig> config_{std::make_shared<const PresignConfig>()};
};
}  // namespace utils
