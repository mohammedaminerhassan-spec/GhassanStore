#pragma once
#include <memory>
#include <mutex>
#include <string>

namespace utils
{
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
    void configureFromEnv();

    bool enabled() const
    {
        return snapshot()->enabled;
    }
    PresignConfig config() const
    {
        return *snapshot();
    }
    bool presignPut(const std::string& objectKey,
                    const std::string& contentType,
                    long long maxBytes,
                    PresignedUpload& out,
                    std::string& error) const;
    bool presignDelete(const std::string& objectKey,
                       std::string& url,
                       std::string& error) const;
    bool presignHead(const std::string& objectKey,
                     std::string& url,
                     std::string& error) const;
    bool presignGet(const std::string& objectKey,
                    std::string& url,
                    std::string& error) const;
    std::string publicUrl(const std::string& objectKey) const;
    std::string keyFromPublicUrl(const std::string& url) const;

  private:
    std::shared_ptr<const PresignConfig> snapshot() const;
    mutable std::mutex configMtx_;
    std::shared_ptr<const PresignConfig> config_{std::make_shared<const PresignConfig>()};
};
}
