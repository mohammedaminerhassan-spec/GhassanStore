#include "Presign.h"
#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <openssl/sha.h>
#include <cstdio>
#include <cstdlib>
#include <cctype>
#include <ctime>
#include <string>

namespace utils
{
namespace
{
std::string hexEncode(const unsigned char* data, std::size_t len)
{
    static const char* digits = "0123456789abcdef";
    std::string out;
    out.resize(len * 2);
    for (std::size_t i = 0; i < len; ++i) {
        out[i * 2] = digits[(data[i] >> 4) & 0x0f];
        out[i * 2 + 1] = digits[data[i] & 0x0f];
    }
    return out;
}

std::string sha256Hex(const std::string& data)
{
    unsigned char digest[SHA256_DIGEST_LENGTH];
    unsigned int len = 0;
    EVP_MD_CTX* ctx = EVP_MD_CTX_new();
    if (!ctx)
        return {};
    if (EVP_DigestInit_ex(ctx, EVP_sha256(), nullptr) != 1 ||
        EVP_DigestUpdate(ctx, data.data(), data.size()) != 1 ||
        EVP_DigestFinal_ex(ctx, digest, &len) != 1) {
        EVP_MD_CTX_free(ctx);
        return {};
    }
    EVP_MD_CTX_free(ctx);
    return hexEncode(digest, len);
}

std::string hmacSha256(const std::string& key, const std::string& data)
{
    unsigned char mac[EVP_MAX_MD_SIZE];
    unsigned int len = 0;
    // HMAC() tolerates a null key pointer, but the empty key is a valid
    // secret in the signing chain, so it is passed as a real buffer.
    const unsigned char* keyPtr = reinterpret_cast<const unsigned char*>(key.data());
    if (!HMAC(EVP_sha256(), keyPtr, static_cast<int>(key.size()),
              reinterpret_cast<const unsigned char*>(data.data()), data.size(), mac, &len)) {
        return {};
    }
    return std::string(reinterpret_cast<const char*>(mac), len);
}

// RFC 3986 encoding. AWS requires the unreserved set to stay as it is and
// everything else, including the slash, to be percent encoded. A space is
// %20 and never a plus.
std::string uriEncode(const std::string& in, bool keepSlash)
{
    static const char* digits = "0123456789ABCDEF";
    std::string out;
    out.reserve(in.size() * 3);
    for (unsigned char c : in) {
        const bool unreserved = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                                (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' ||
                                c == '~';
        if (unreserved || (keepSlash && c == '/')) {
            out.push_back(static_cast<char>(c));
        } else {
            out.push_back('%');
            out.push_back(digits[(c >> 4) & 0x0f]);
            out.push_back(digits[c & 0x0f]);
        }
    }
    return out;
}

std::string envOr(const char* name, const std::string& fallback)
{
    const char* v = std::getenv(name);
    if (!v)
        return fallback;
    std::string s(v);
    // A value that is only whitespace is treated as missing, so a blank
    // line in a .env file does not silently enable a half configured mode.
    if (s.find_first_not_of(" \t\r\n") == std::string::npos)
        return fallback;
    return s;
}

long long envLong(const char* name, long long fallback)
{
    const char* v = std::getenv(name);
    if (!v)
        return fallback;
    try {
        return std::stoll(v);
    } catch (...) {
        return fallback;
    }
}

std::string trimTrailingSlash(std::string s)
{
    while (!s.empty() && s.back() == '/')
        s.pop_back();
    return s;
}

// Splits the configured endpoint into its scheme, host and base path.
void splitEndpoint(const PresignConfig& config, std::string& scheme, std::string& host,
                   std::string& basePath)
{
    std::string endpoint = config.endpoint;
    scheme = "https";
    const auto schemePos = endpoint.find("://");
    if (schemePos != std::string::npos) {
        scheme = endpoint.substr(0, schemePos);
        endpoint = endpoint.substr(schemePos + 3);
    }
    const auto slashPos = endpoint.find('/');
    host = slashPos == std::string::npos ? endpoint : endpoint.substr(0, slashPos);
    // SigV4 signs the host exactly as the client sends it; HTTP host names are
    // case-insensitive and curl lowercases them, so an uppercase endpoint in
    // the env would otherwise produce a signature mismatch.
    for (char& ch : host)
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    basePath = slashPos == std::string::npos ? "" : endpoint.substr(slashPos);
}

// Builds the presigned URL for one method. The canonical request only
// differs by the method, so PUT and DELETE share the whole implementation.
bool presignForMethod(const PresignConfig& config,
                       const std::string& method,
                       const std::string& objectKey,
                       int expiresSeconds,
                       const std::string& contentType,
                       long long contentLength,
                       std::string& url,
                       std::string& error)
{
    std::string scheme;
    std::string host;
    std::string basePath;
    splitEndpoint(config, scheme, host, basePath);
    if (host.empty()) {
        error = "presigner_not_configured";
        return false;
    }

    const std::string canonicalUri = uriEncode(basePath + "/" + config.bucket + "/" + objectKey, true);

    // Time.
    const std::time_t now = std::time(nullptr);
    std::tm tmUtc{};
    gmtime_r(&now, &tmUtc);
    char amzDateBuf[32];
    char dateBuf[16];
    std::strftime(amzDateBuf, sizeof(amzDateBuf), "%Y%m%dT%H%M%SZ", &tmUtc);
    std::strftime(dateBuf, sizeof(dateBuf), "%Y%m%d", &tmUtc);
    const std::string amzDate(amzDateBuf);
    const std::string date(dateBuf);

    const std::string scope = date + "/" + config.region + "/" + config.service + "/aws4_request";
    const std::string credential = config.accessKeyId + "/" + scope;

    // Signed headers. PUTs are bound to the declared content length and
    // content type (header names sorted per SigV4) so the signature holder
    // cannot PUT a different size/type to the signed key; other methods
    // sign the host only. The client must send exactly these values.
    std::string canonicalHeaders;
    std::string signedHeaders;
    if (contentLength > 0) {
        canonicalHeaders = "content-length:" + std::to_string(contentLength) + "\n"
                         + "content-type:" + contentType + "\n"
                         + "host:" + host + "\n";
        signedHeaders = "content-length;content-type;host";
    } else {
        canonicalHeaders = "host:" + host + "\n";
        signedHeaders = "host";
    }

    // Canonical query string: the X-Amz parameters, sorted by name.
    // The first two parameters are one literal: "literal" + "literal" is
    // not a valid expression, only "literal" + std::string is.
    const std::string canonicalQuery =
        std::string("X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=") +
        uriEncode(credential, false) + "&" +
        "X-Amz-Date=" + amzDate + "&" +
        "X-Amz-Expires=" + std::to_string(expiresSeconds) + "&" +
        // Per SigV4 the canonical query value is percent-encoded (';'
        // becomes %3B). Signing the raw semicolons made S3/Neon reject
        // every multi-header PUT with SignatureDoesNotMatch (verified
        // live 2026-12-09) — host-only signing worked before P1-01
        // added content-length/content-type binding.
        "X-Amz-SignedHeaders=" + uriEncode(signedHeaders, false);

    const std::string canonicalRequest = method + "\n" + canonicalUri + "\n" + canonicalQuery + "\n" +
                                         canonicalHeaders + "\n" + signedHeaders + "\n" +
                                         "UNSIGNED-PAYLOAD";
    const std::string stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n" +
                                     sha256Hex(canonicalRequest);

    const std::string kDate = hmacSha256("AWS4" + config.secretAccessKey, date);
    const std::string kRegion = hmacSha256(kDate, config.region);
    const std::string kService = hmacSha256(kRegion, config.service);
    const std::string kSigning = hmacSha256(kService, "aws4_request");
    const std::string mac = hmacSha256(kSigning, stringToSign);
    const std::string signature =
        hexEncode(reinterpret_cast<const unsigned char*>(mac.data()), mac.size());

    url = scheme + "://" + host + canonicalUri + "?" + canonicalQuery +
          "&X-Amz-Signature=" + signature;
    return true;
}
}  // namespace

Presigner& Presigner::instance()
{
    static Presigner presigner;
    return presigner;
}

void Presigner::configureFromEnv()
{
    PresignConfig c;
    c.endpoint = trimTrailingSlash(envOr("STORAGE_UPLOAD_ENDPOINT", ""));
    c.bucket = envOr("STORAGE_UPLOAD_BUCKET", "");
    c.region = envOr("STORAGE_UPLOAD_REGION", "auto");
    c.accessKeyId = envOr("STORAGE_UPLOAD_ACCESS_KEY_ID", "");
    c.secretAccessKey = envOr("STORAGE_UPLOAD_SECRET_ACCESS_KEY", "");
    c.publicBase = trimTrailingSlash(envOr("STORAGE_UPLOAD_PUBLIC_BASE", ""));
    c.service = envOr("STORAGE_UPLOAD_SERVICE", "s3");
    c.expiresSeconds = static_cast<int>(envLong("STORAGE_UPLOAD_EXPIRES", 900));
    c.maxBytes = envLong("STORAGE_UPLOAD_MAX_BYTES", 64LL * 1024 * 1024);
    if (c.expiresSeconds < 60)
        c.expiresSeconds = 60;
    if (c.expiresSeconds > 3600)
        c.expiresSeconds = 3600;
    if (c.maxBytes < 1024)
        c.maxBytes = 1024;
    // media_assets.byte_size (and reels.file_size) are capped at 64 MB by the
    // database. Accepting a larger max here would sign an upload that the
    // asset registration later rejects with a 503.
    if (c.maxBytes > 64LL * 1024 * 1024)
        c.maxBytes = 64LL * 1024 * 1024;
    c.enabled = !c.endpoint.empty() && !c.bucket.empty() && !c.accessKeyId.empty() &&
                !c.secretAccessKey.empty();
    config_ = c;
}

bool Presigner::presignPut(const std::string& objectKey,
                           const std::string& contentType,
                           long long maxBytes,
                           PresignedUpload& out,
                           std::string& error) const
{
    if (!config_.enabled) {
        error = "presigner_not_configured";
        return false;
    }
    if (objectKey.empty() || objectKey.size() > 512) {
        error = "invalid_object_key";
        return false;
    }
    // The key must not be able to escape its prefix.
    if (objectKey.find("..") != std::string::npos || objectKey.find("//") != std::string::npos ||
        objectKey[0] == '/' || objectKey.find('\r') != std::string::npos ||
        objectKey.find('\n') != std::string::npos) {
        error = "invalid_object_key";
        return false;
    }
    if (maxBytes <= 0 || maxBytes > config_.maxBytes) {
        error = "file_too_large";
        return false;
    }
    if (contentType.empty() || contentType.size() > 128 ||
        contentType.find('\r') != std::string::npos || contentType.find('\n') != std::string::npos) {
        error = "invalid_content_type";
        return false;
    }
    // maxBytes is the exact declared size from the caller (the same value
    // reserved in the quota/DB row), so sign it as the binding length.
    if (!presignForMethod(config_, "PUT", objectKey, config_.expiresSeconds, contentType, maxBytes, out.uploadUrl, error))
        return false;
    out.objectKey = objectKey;
    out.publicUrl = publicUrl(objectKey);
    out.contentType = contentType;
    out.expiresIn = config_.expiresSeconds;
    out.maxBytes = maxBytes;
    return true;
}

bool Presigner::presignDelete(const std::string& objectKey, std::string& url, std::string& error) const
{
    if (!config_.enabled) {
        error = "presigner_not_configured";
        return false;
    }
    if (objectKey.empty() || objectKey.size() > 512) {
        error = "invalid_object_key";
        return false;
    }
    if (objectKey.find("..") != std::string::npos || objectKey.find("//") != std::string::npos ||
        objectKey[0] == '/' || objectKey.find('\r') != std::string::npos ||
        objectKey.find('\n') != std::string::npos) {
        error = "invalid_object_key";
        return false;
    }
    return presignForMethod(config_, "DELETE", objectKey, config_.expiresSeconds, "", -1, url, error);
}

bool Presigner::presignHead(const std::string& objectKey, std::string& url, std::string& error) const
{
    if (!config_.enabled) {
        error = "presigner_not_configured";
        return false;
    }
    if (objectKey.empty() || objectKey.size() > 512 ||
        objectKey.find("..") != std::string::npos || objectKey.find("//") != std::string::npos ||
        objectKey[0] == '/' || objectKey.find('\r') != std::string::npos ||
        objectKey.find('\n') != std::string::npos) {
        error = "invalid_object_key";
        return false;
    }
    return presignForMethod(config_, "HEAD", objectKey, config_.expiresSeconds, "", -1, url, error);
}

bool Presigner::presignGet(const std::string& objectKey, std::string& url, std::string& error) const
{
    if (!config_.enabled) {
        error = "presigner_not_configured";
        return false;
    }
    if (objectKey.empty() || objectKey.size() > 512 ||
        objectKey.find("..") != std::string::npos || objectKey.find("//") != std::string::npos ||
        objectKey[0] == '/' || objectKey.find('\r') != std::string::npos ||
        objectKey.find('\n') != std::string::npos) {
        error = "invalid_object_key";
        return false;
    }
    return presignForMethod(config_, "GET", objectKey, config_.expiresSeconds, "", -1, url, error);
}

std::string Presigner::publicUrl(const std::string& objectKey) const
{
    if (objectKey.empty())
        return {};
    if (!config_.publicBase.empty())
        return config_.publicBase + "/" + objectKey;
    // Without a public base the object is addressed through the storage
    // endpoint itself, which only works when the bucket is public.
    return config_.endpoint + "/" + config_.bucket + "/" + objectKey;
}

std::string Presigner::keyFromPublicUrl(const std::string& url) const
{
    if (url.empty())
        return {};
    std::string prefix = config_.publicBase;
    if (prefix.empty())
        prefix = config_.endpoint + "/" + config_.bucket;
    if (prefix.empty())
        return {};
    if (url.rfind(prefix, 0) != 0)
        return {};
    std::string key = url.substr(prefix.size());
    while (!key.empty() && key.front() == '/')
        key.erase(key.begin());
    return key;
}
}  // namespace utils
