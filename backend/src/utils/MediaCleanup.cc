#include "MediaCleanup.h"
#include "Globals.h"
#include "JsonWrite.h"
#include "HttpClient.h"
#include <drogon/drogon.h>
#include <trantor/utils/Logger.h>
#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <vector>
namespace utils {
namespace {
const char* const kProductsPrefix = "/uploads/products/";
const char* const kPrivatePrefix = "/api/v1/media/private/";
constexpr int kMaxPurgeAttempts = 5;
struct ExtMime { const char* ext; const char* mime; };
const ExtMime kMimeTable[] = {
    {".jpg", "image/jpeg"}, {".jpeg", "image/jpeg"}, {".png", "image/png"},
    {".webp", "image/webp"}, {".gif", "image/gif"}, {".pdf", "application/pdf"}, {".mp4", "video/mp4"},
    {".m4v", "video/mp4"}, {".3gp", "video/3gpp"}, {".3g2", "video/3g2"},
    {".mp3", "audio/mpeg"}, {".aac", "audio/aac"}, {".m4a", "audio/mp4"},
    {".ogg", "audio/ogg"}, {".oga", "audio/ogg"}, {".opus", "audio/opus"},
    {".wav", "audio/wav"}, {".webm", "video/webm"}, {".mov", "video/quicktime"},
    {".mkv", "video/x-matroska"},
};
std::string lowerAscii(std::string s) {
    for (auto& c : s) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return s;
}
std::string trimSlashRight(std::string s) {
    while (!s.empty() && s.back() == '/') s.pop_back();
    return s;
}
std::string formEncode(const std::string& value) {
    static constexpr char hex[] = "0123456789ABCDEF";
    std::string out;
    out.reserve(value.size() * 3);
    for (unsigned char c : value) {
        const bool safe = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                          (c >= '0' && c <= '9') || c == '-' || c == '_' ||
                          c == '.' || c == '~';
        if (safe) out.push_back(static_cast<char>(c));
        else {
            out.push_back('%');
            out.push_back(hex[(c >> 4) & 0x0F]);
            out.push_back(hex[c & 0x0F]);
        }
    }
    return out;
}
bool cloudinaryResourceDetails(const std::string& url, std::string& cloudName, std::string& resourceType) {
    const std::string prefix = "https://res.cloudinary.com/";
    if (url.rfind(prefix, 0) != 0) return false;
    const std::string rest = url.substr(prefix.size());
    const auto firstSlash = rest.find('/');
    if (firstSlash == std::string::npos) return false;
    cloudName = rest.substr(0, firstSlash);
    if (cloudName.empty() || cloudName.size() > 128) return false;
    for (unsigned char c : cloudName) {
        if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
              (c >= '0' && c <= '9') || c == '-' || c == '_')) return false;
    }
    const std::string path = rest.substr(firstSlash + 1);
    const auto typeSlash = path.find('/');
    if (typeSlash == std::string::npos) return false;
    resourceType = path.substr(0, typeSlash);
    if (resourceType != "image" && resourceType != "video" && resourceType != "raw") return false;
    if (path.find("/upload/") == std::string::npos) return false;
    return true;
}
bool startsWith(const std::string& s, const char* p) {
    const std::size_t n = std::strlen(p);
    return s.size() >= n && s.compare(0, n, p) == 0;
}
bool isSafeSegment(const std::string& s) {
    if (s.empty() || s.size() > 128) return false;
    if (s == "." || s == "..") return false;
    for (unsigned char c : s) {
        const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                        (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.';
        if (!ok) return false;
    }
    return true;
}
bool readHeader(const std::string& path, std::vector<unsigned char>& out, std::size_t want) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    out.resize(want);
    in.read(reinterpret_cast<char*>(out.data()), static_cast<std::streamsize>(want));
    const std::streamsize got = in.gcount();
    if (got <= 0) return false;
    out.resize(static_cast<std::size_t>(got));
    return out.size() >= 4;
}
bool hasFtyp(const std::vector<unsigned char>& h) {
    if (h.size() >= 8 &&
        h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') return true;
    for (std::size_t i = 0; i + 4 <= h.size(); ++i) {
        if (h[i] == 'f' && h[i + 1] == 't' && h[i + 2] == 'y' && h[i + 3] == 'p') return true;
    }
    return false;
}
bool fileSizeOfPath(const std::string& p, long long& out) {
    try {
        std::error_code ec;
        const auto sz = std::filesystem::file_size(p, ec);
        if (ec) return false;
        out = static_cast<long long>(sz);
        return true;
    } catch (...) {
        return false;
    }
}
}
std::string MediaCleanup::storageMode() {
    const char* m = std::getenv("STORAGE_MODE");
    if (m && *m) return m;
    return "local";
}
std::string MediaCleanup::uploadBase() {
    try {
        std::error_code ec;
        if (std::filesystem::is_directory("/app/uploads", ec) && !ec) return "/app/uploads";
    } catch (...) {}
    return "./uploads";
}
std::string MediaCleanup::publicBaseUrl() {
    const char* cdn = std::getenv("CDN_BASE_URL");
    if (cdn && *cdn) {
        const std::string b = trimSlashRight(cdn);
        if (!b.empty() && b != "http://" && b != "https://") return b;
    }
    const char* base = std::getenv("BASE_URL");
    if (base && *base) {
        const std::string b = trimSlashRight(base);
        if (!b.empty() && b != "http://" && b != "https://") return b;
    }
    return "";
}
std::string MediaCleanup::publicUrlFor(const std::string& filename) {
    const std::string local = std::string(kProductsPrefix) + filename;
    const std::string base = publicBaseUrl();
    if (base.empty()) return local;
    return base + local;
}
std::string MediaCleanup::privateUrlFor(const std::string& filename) {
    return std::string(kPrivatePrefix) + filename;
}
const char* MediaCleanup::assetKindName(AssetKind k) {
    switch (k) {
        case AssetKind::Product: return "product";
        case AssetKind::Reel: return "reel";
        case AssetKind::Private: return "private";
        case AssetKind::Comment: return "comment";
        case AssetKind::Avatar: return "avatar";
        case AssetKind::Chat: return "chat";
    }
    return "private";
}
const char* MediaCleanup::storageKindName(StorageKind k) {
    switch (k) {
        case StorageKind::Local: return "local";
        case StorageKind::Cloudinary: return "cloudinary";
        case StorageKind::Object: return "object";
    }
    return "local";
}
std::string MediaCleanup::mimeForExtension(const std::string& ext) {
    const std::string e = lowerAscii(ext);
    for (const auto& row : kMimeTable) if (e == row.ext) return row.mime;
    return "application/octet-stream";
}
std::string MediaCleanup::extensionOf(const std::string& url) {
    std::string path = url;
    const auto q = path.find_first_of("?#");
    if (q != std::string::npos) path = path.substr(0, q);
    const auto slash = path.rfind('/');
    if (slash != std::string::npos) path = path.substr(slash + 1);
    const auto dot = path.rfind('.');
    if (dot == std::string::npos || dot + 1 >= path.size()) return "";
    const std::string ext = lowerAscii(path.substr(dot));
    if (ext.size() < 2 || ext.size() > 6) return "";
    if (ext[0] != '.') return "";
    for (std::size_t i = 1; i < ext.size(); ++i) {
        const char c = ext[i];
        if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) return "";
    }
    return ext;
}
std::string MediaCleanup::localRelativePath(const std::string& url) {
    if (url.empty() || url.size() > 2048) return {};
    std::string leaf;
    if (url.find('/') == std::string::npos) {
        leaf = url;
    } else if (startsWith(url, kProductsPrefix)) {
        leaf = url.substr(std::strlen(kProductsPrefix));
    } else if (startsWith(url, kPrivatePrefix)) {
        leaf = url.substr(std::strlen(kPrivatePrefix));
    } else {
        const std::string base = publicBaseUrl();
        if (base.empty()) return {};
        const std::string pubP = base + kProductsPrefix;
        const std::string pubQ = base + kPrivatePrefix;
        if (startsWith(url, pubP.c_str())) leaf = url.substr(pubP.size());
        else if (startsWith(url, pubQ.c_str())) leaf = url.substr(pubQ.size());
        else return {};
    }
    if (!isSafeSegment(leaf)) return {};
    return leaf;
}
long long MediaCleanup::fileSizeOf(const std::string& url) {
    const std::string leaf = localRelativePath(url);
    if (leaf.empty()) return 0;
    const std::string base = uploadBase();
    long long sz = 0;
    if (fileSizeOfPath(base + "/products/" + leaf, sz)) return sz;
    if (fileSizeOfPath(base + "/private/" + leaf, sz)) return sz;
    return 0;
}
std::string MediaCleanup::objectKeyOf(const std::string& url) {
    if (url.empty()) return {};
    // Only the URL prefix of the configured object store is accepted, so a
    // URL that merely looks like a storage URL is never mistaken for one.
    return ::utils::Presigner::instance().keyFromPublicUrl(url);
}
bool MediaCleanup::deleteLocalFile(const std::string& urlOrPath) {
    if (urlOrPath.empty() || urlOrPath.size() > 2048) return false;
    std::string full;
    const std::string leaf = localRelativePath(urlOrPath);
    if (!leaf.empty()) {
        const std::string base = uploadBase();
        const std::string p = base + "/products/" + leaf;
        const std::string q = base + "/private/" + leaf;
        std::error_code ec1, ec2;
        const bool hasP = std::filesystem::exists(p, ec1) && !ec1;
        const bool hasQ = std::filesystem::exists(q, ec2) && !ec2;
        if (hasP) full = p;
        else if (hasQ) full = q;
        else return true;
    } else {
        std::error_code ec;
        const std::string canon = std::filesystem::weakly_canonical(urlOrPath, ec);
        if (ec || canon.empty()) return false;
        const std::string base = std::filesystem::weakly_canonical(uploadBase(), ec);
        if (ec || base.empty()) return false;
        if (canon.size() <= base.size() + 1) return false;
        if (canon.compare(0, base.size(), base) != 0) return false;
        if (canon[base.size()] != '/') return false;
        if (canon.find("..") != std::string::npos) return false;
        full = canon;
    }
    if (full.empty()) return false;
    try {
        std::error_code ec;
        if (!std::filesystem::exists(full, ec) || ec) return true;
        std::filesystem::remove(full, ec);
        return !ec;
    } catch (...) {
        return false;
    }
}
std::string MediaCleanup::cloudinaryPublicId(const std::string& url) {
    const std::string marker = "res.cloudinary.com";
    const auto m = url.find(marker);
    if (m == std::string::npos) return {};
    std::string rest = url.substr(m + marker.size());
    const auto slash = rest.find('/');
    if (slash == std::string::npos) return {};
    rest = rest.substr(slash + 1);
    const auto up = rest.find("/upload/");
    if (up == std::string::npos) return {};
    rest = rest.substr(up + 8);
    if (rest.empty() || rest.size() > 512) return {};
    if (rest[0] == '/') return {};
    if (rest.find("..") != std::string::npos) return {};
    std::string pub = rest;
    if (!pub.empty() && pub[0] == 'v') {
        bool digits = pub.size() > 1;
        for (std::size_t i = 1; i < pub.size() && digits; ++i) {
            if (pub[i] < '0' || pub[i] > '9') digits = false;
        }
        const auto sl = pub.find('/');
        if (digits && sl != std::string::npos && sl < 24) pub = pub.substr(sl + 1);
    }
    const auto dot = pub.rfind('.');
    if (dot != std::string::npos && pub.find('/', dot) == std::string::npos) pub = pub.substr(0, dot);
    if (pub.empty() || pub.size() > 255) return {};
    for (unsigned char c : pub) {
        if (c <= 0x20 || c == 0x7f) return {};
    }
    return pub;
}
bool MediaCleanup::isAllowedMediaUrl(const std::string& u, bool allowEmpty) {
    if (u.empty()) return allowEmpty;
    if (u.size() > 2048) return false;
    for (char c : u) {
        const unsigned char uc = static_cast<unsigned char>(c);
        if (uc < 0x20 || c == 0x7f) return false;
        if (c == ' ' || c == '"' || c == '\\' || c == '<') return false;
    }
    if (u.rfind(kProductsPrefix, 0) == 0) return true;
    if (u.rfind(kPrivatePrefix, 0) == 0) return true;
    if (u.rfind("https://", 0) != 0) return false;
    std::string host = u.substr(8);
    const auto authorityEnd = host.find_first_of("/?#");
    if (authorityEnd != std::string::npos) host = host.substr(0, authorityEnd);
    // Public media URLs must not contain credentials. Besides being unnecessary
    // for public assets, userinfo can confuse naive host parsing (for example,
    // "trusted.example:443@attacker.example") and bypass an allowlist.
    if (host.find('@') != std::string::npos) return false;
    if (host.empty() || host.size() > 253) return false;
    for (auto& c : host) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    const auto colon = host.find(':');
    if (colon != std::string::npos) host = host.substr(0, colon);
    auto endsWith = [&](const std::string& suffix) {
        if (host.size() < suffix.size()) return false;
        if (host.compare(host.size() - suffix.size(), suffix.size(), suffix) != 0) return false;
        return host.size() == suffix.size() || host[host.size() - suffix.size() - 1] == '.';
    };
    if (host == "firebasestorage.googleapis.com") return true;
    if (endsWith("oraclecloud.com")) return true;
    if (endsWith("supabase.co") || endsWith("supabase.in")) return true;
    if (endsWith("r2.cloudflarestorage.com")) return true;
    if (endsWith("cloudinary.com")) return true;
    if (host == "res.cloudinary.com") return true;
    auto hostOfBase = [](const std::string& raw) {
        std::string hh = raw;
        const auto p = hh.find("://");
        hh = (p == std::string::npos) ? hh : hh.substr(p + 3);
        const auto s2 = hh.find('/');
        if (s2 != std::string::npos) hh = hh.substr(0, s2);
        const auto cp = hh.find(':');
        if (cp != std::string::npos) hh = hh.substr(0, cp);
        for (auto& c : hh) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        return hh;
    };
    const std::string base = publicBaseUrl();
    if (!base.empty()) {
        const std::string hh = hostOfBase(base);
        if (!hh.empty() && (host == hh || endsWith("." + hh))) return true;
    }
    // The object store serves the public media from its own domain or from
    // a CDN in front of it. Both have to be accepted, otherwise a product
    // created with a direct upload would be rejected by its own URL check.
    const std::string uploadPublicBase = ::utils::Presigner::instance().config().publicBase;
    if (!uploadPublicBase.empty()) {
        const std::string hh = hostOfBase(uploadPublicBase);
        if (!hh.empty() && (host == hh || endsWith("." + hh))) return true;
    }
    const std::string uploadEndpoint = ::utils::Presigner::instance().config().endpoint;
    if (!uploadEndpoint.empty()) {
        const std::string hh = hostOfBase(uploadEndpoint);
        if (!hh.empty() && (host == hh || endsWith("." + hh))) return true;
    }
    if (const char* extra = std::getenv("STORAGE_PUBLIC_HOSTS")) {
        const std::string list = extra;
        size_t i = 0;
        while (i < list.size()) {
            size_t j = list.find(',', i);
            std::string one = list.substr(i, j == std::string::npos ? std::string::npos : j - i);
            const size_t a = one.find_first_not_of(" \t\r\n");
            const size_t b2 = one.find_last_not_of(" \t\r\n");
            if (a != std::string::npos) {
                one = one.substr(a, b2 - a + 1);
                for (auto& c : one) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
                if (!one.empty() && (host == one || endsWith("." + one))) return true;
            }
            if (j == std::string::npos) break;
            i = j + 1;
        }
    }
    return false;
}
bool MediaCleanup::isSafePublicMediaPath(const std::string& u) {
    if (u.empty() || u.size() > 2048) return false;

    const auto schemeEnd = u.find("://");
    const auto pathStart = schemeEnd == std::string::npos ? std::size_t{0}
                                                           : u.find('/', schemeEnd + 3);
    // An absolute URL with no path has no local route to escape.
    if (pathStart == std::string::npos) return true;

    const auto pathEnd = u.find_first_of("?#", pathStart);
    const std::string rawPath = u.substr(
        pathStart, pathEnd == std::string::npos ? std::string::npos : pathEnd - pathStart);

    // Decode percent-encoded bytes before checking route prefixes and path
    // segments. Proxies such as Nginx normalize these escapes before routing.
    // Reject malformed escapes, encoded separators only if they form a dot
    // segment, and backslashes/control bytes which can change path parsing.
    auto hexValue = [](char c) -> int {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    };
    std::string decoded;
    decoded.reserve(rawPath.size());
    for (std::size_t i = 0; i < rawPath.size(); ++i) {
        unsigned char value = static_cast<unsigned char>(rawPath[i]);
        if (rawPath[i] == '%') {
            if (i + 2 >= rawPath.size()) return false;
            const int hi = hexValue(rawPath[i + 1]);
            const int lo = hexValue(rawPath[i + 2]);
            if (hi < 0 || lo < 0) return false;
            value = static_cast<unsigned char>((hi << 4) | lo);
            i += 2;
        }
        if (value < 0x20 || value == 0x7f || value == '\\') return false;
        decoded.push_back(static_cast<char>(value));
    }
    // Nginx may merge repeated URI slashes before route matching. Canonicalize
    // them before checking for protected route prefixes to avoid a //api or
    // encoded-slash bypass.
    std::string normalized;
    normalized.reserve(decoded.size());
    for (char c : decoded) {
        if (c == '/' && !normalized.empty() && normalized.back() == '/') continue;
        normalized.push_back(c);
    }
    decoded.swap(normalized);

    auto matchesPrivatePrefix = [&](const char* prefix) {
        const std::string p(prefix);
        const std::string withoutSlash = p.empty() || p.back() != '/' ? p : p.substr(0, p.size() - 1);
        return decoded == withoutSlash || decoded.rfind(p, 0) == 0;
    };
    if (matchesPrivatePrefix("/api/v1/media/private/") ||
        matchesPrivatePrefix("/uploads/private/") ||
        matchesPrivatePrefix("/uploads/tmp/")) return false;

    std::size_t start = 0;
    while (start <= decoded.size()) {
        const std::size_t slash = decoded.find('/', start);
        const std::string segment = decoded.substr(
            start, slash == std::string::npos ? std::string::npos : slash - start);
        if (segment == "." || segment == "..") return false;
        if (slash == std::string::npos) break;
        start = slash + 1;
    }
    return true;
}
bool MediaCleanup::isAllowedPublicMediaUrl(const std::string& u, bool allowEmpty) {
    if (u.empty()) return allowEmpty;
    return isAllowedMediaUrl(u, false) && isSafePublicMediaPath(u);
}
bool MediaCleanup::validateRemoteFileSignature(const std::string& ext, long long fileSize,
                                               const std::string& headerBytes,
                                               const std::string& tailBytes) {
    if (fileSize <= 0 || headerBytes.size() < 4) return false;
    const std::string e = lowerAscii(ext);
    const bool isAudio = (e == ".mp3" || e == ".aac" || e == ".m4a" || e == ".ogg" ||
                          e == ".oga" || e == ".opus" || e == ".wav");
    const bool isVideo = (e == ".mp4" || e == ".3gp" || e == ".3g2" || e == ".m4v" || e == ".mov");
    if (isAudio && fileSize < 1024) return false;
    if (isVideo && fileSize < 4096) return false;
    const std::vector<unsigned char> h(headerBytes.begin(), headerBytes.end());
    if (e == ".jpg" || e == ".jpeg")
        return h.size() >= 3 && h[0] == 0xFF && h[1] == 0xD8 && h[2] == 0xFF &&
               tailBytes.size() >= 2 &&
               static_cast<unsigned char>(tailBytes[tailBytes.size() - 2]) == 0xFF &&
               static_cast<unsigned char>(tailBytes.back()) == 0xD9;
    if (e == ".png") {
        static const unsigned char sig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        if (h.size() < 16) return false;
        for (int i = 0; i < 8; ++i) if (h[i] != sig[i]) return false;
        return h[12] == 'I' && h[13] == 'H' && h[14] == 'D' && h[15] == 'R';
    }
    if (e == ".webp")
        return h.size() >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' &&
               h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P';
    if (e == ".pdf")
        return headerBytes.rfind("%PDF-", 0) == 0 && tailBytes.find("%%EOF") != std::string::npos;
    if (isVideo) return hasFtyp(h);
    if (e == ".webm" || e == ".mkv")
        return fileSize >= 1024 && h.size() >= 4 && h[0] == 0x1A && h[1] == 0x45 && h[2] == 0xDF && h[3] == 0xA3;
    if (e == ".gif")
        return h.size() >= 6 && h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8' &&
               (h[4] == '7' || h[4] == '9') && h[5] == 'a';
    if (e == ".mp3")
        return (h[0] == 'I' && h[1] == 'D' && h[2] == '3') ||
               (h[0] == 0xFF && (h[1] & 0xE0) == 0xE0);
    if (e == ".aac") return h[0] == 0xFF && (h[1] & 0xF6) == 0xF0;
    if (e == ".m4a") return hasFtyp(h);
    if (e == ".ogg" || e == ".oga" || e == ".opus")
        return h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S';
    if (e == ".wav")
        return h.size() >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' &&
               h[8] == 'W' && h[9] == 'A' && h[10] == 'V' && h[11] == 'E';
    return false;
}

bool MediaCleanup::validateFileSignature(const std::string& path, const std::string& ext, long long fileSize) {
    if (fileSize <= 0) return false;
    const std::string e = lowerAscii(ext);
    const bool isAudio = (e == ".mp3" || e == ".aac" || e == ".m4a" || e == ".ogg" ||
                          e == ".oga" || e == ".opus" || e == ".wav");
    const bool isVideo = (e == ".mp4" || e == ".3gp" || e == ".3g2" || e == ".m4v" || e == ".mov");
    if (isAudio && fileSize < 1024) return false;
    if (isVideo && fileSize < 4096) return false;
    std::vector<unsigned char> h;
    if (!readHeader(path, h, 128)) return false;
    if (h.size() < 4) return false;
    if (e == ".jpg" || e == ".jpeg") {
        if (!(h[0] == 0xFF && h[1] == 0xD8 && h[2] == 0xFF)) return false;
        std::ifstream tail(path, std::ios::binary | std::ios::ate);
        if (!tail) return false;
        const std::streamoff end = tail.tellg();
        if (end < 4) return false;
        tail.seekg(end - 2);
        unsigned char last[2] = {0, 0};
        tail.read(reinterpret_cast<char*>(last), 2);
        if (tail.gcount() != 2) return false;
        return last[0] == 0xFF && last[1] == 0xD9;
    }
    if (e == ".png") {
        static const unsigned char sig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        if (h.size() < 8) return false;
        for (int i = 0; i < 8; ++i) if (h[i] != sig[i]) return false;
        return h.size() >= 16 && h[12] == 'I' && h[13] == 'H' && h[14] == 'D' && h[15] == 'R';
    }
    if (e == ".webp") {
        return h.size() >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' &&
               h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P';
    }
    if (e == ".pdf") {
        if (!(h[0] == '%' && h[1] == 'P' && h[2] == 'D' && h[3] == 'F' && h[4] == '-')) return false;
        std::ifstream in(path, std::ios::binary);
        if (!in) return false;
        std::string content;
        std::vector<char> buf(8192);
        std::size_t total = 0;
        while (total < 2u * 1024u * 1024u) {
            in.read(buf.data(), static_cast<std::streamsize>(buf.size()));
            const std::streamsize got = in.gcount();
            if (got <= 0) break;
            content.append(buf.data(), static_cast<std::size_t>(got));
            total += static_cast<std::size_t>(got);
        }
        return content.find("%%EOF") != std::string::npos;
    }
    if (isVideo) return hasFtyp(h);
    if (e == ".webm" || e == ".mkv") {
        if (fileSize < 1024) return false;
        return h.size() >= 4 && h[0] == 0x1A && h[1] == 0x45 && h[2] == 0xDF && h[3] == 0xA3;
    }
    if (e == ".gif") {
        return h.size() >= 6 && h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8' &&
               (h[4] == '7' || h[4] == '9') && h[5] == 'a';
    }
    if (e == ".mp3") {
        const bool id3 = (h[0] == 'I' && h[1] == 'D' && h[2] == '3');
        const bool sync = (h[0] == 0xFF && (h[1] & 0xE0) == 0xE0);
        return id3 || sync;
    }
    if (e == ".aac") return h[0] == 0xFF && (h[1] & 0xF6) == 0xF0;
    if (e == ".m4a") return hasFtyp(h);
    if (e == ".ogg" || e == ".oga" || e == ".opus") {
        return h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S';
    }
    if (e == ".wav") {
        return h.size() >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' &&
               h[8] == 'W' && h[9] == 'A' && h[10] == 'V' && h[11] == 'E';
    }
    return false;
}
bool MediaCleanup::registerUpload(const drogon::orm::DbClientPtr& db,
                                  StorageKind storage,
                                  AssetKind kind,
                                  const std::string& ownerId,
                                  const std::string& localPath,
                                  const std::string& remotePublicId,
                                  long long byteSize,
                                  const std::string& mimeType) {
    if (!db) return false;
    if (storage == StorageKind::Local && localPath.empty()) return false;
    if (storage == StorageKind::Cloudinary && remotePublicId.empty()) return false;
    if (ownerId.empty() || ownerId.size() > 128) return false;
    try {
        db->execSqlSync(
            "INSERT INTO media_assets (storage_kind,local_path,remote_public_id,owner_id,kind,ref_table,ref_id,byte_size,mime_type) "
            "VALUES ($1,$2,$3,$4,$5,'','',$6::bigint,$7)",
            std::string(storageKindName(storage)), localPath, remotePublicId, ownerId,
            std::string(assetKindName(kind)), std::to_string(byteSize < 0 ? 0 : byteSize), mimeType);
        return true;
    } catch (const std::exception& e) {
        LOG_ERROR << "media: registerUpload failed for owner=" << ownerId << " path=" << localPath << " err=" << e.what();
        return false;
    }
}
void MediaCleanup::markDeletedByRef(const drogon::orm::DbClientPtr& db,
                                    const std::string& refTable,
                                    const std::string& refId) {
    if (!db || refTable.empty() || refId.empty()) return;
    if (refTable.size() > 64 || refId.size() > 128) return;
    try {
        db->execSqlSync(
            "UPDATE media_assets SET deleted_at = NOW(), purged_at = NULL "
            "WHERE ref_table=$1 AND ref_id=$2 AND deleted_at IS NULL",
            refTable, refId);
    } catch (...) {}
}
void MediaCleanup::sweepExpired(int retainDays, int orphanGraceDays, std::size_t batch) {
    const drogon::orm::DbClientPtr db = g_db ? g_db : drogon::app().getDbClient();
    if (!db) return;
    retainDays = std::clamp(retainDays, 1, 3650);
    orphanGraceDays = std::clamp(orphanGraceDays, 1, 3650);
    if (batch == 0) batch = 200;
    if (batch > 5000) batch = 5000;
    const std::string retain = std::to_string(retainDays);
    const std::string grace = std::to_string(orphanGraceDays);
    try {
        db->execSqlSync(
            "UPDATE media_assets SET deleted_at = created_at + make_interval(days => $1::int) "
            "WHERE deleted_at IS NULL AND purged_at IS NULL AND ref_table = '' AND ref_id = '' "
            "AND created_at < NOW() - make_interval(days => $2::int)",
            retain, grace);
    } catch (...) {}
    drogon::orm::Result rows{nullptr};
    try {
        rows = db->execSqlSync(
            "SELECT id, storage_kind, local_path, remote_public_id, object_key, public_url, purge_attempts FROM media_assets "
            "WHERE purged_at IS NULL AND deleted_at IS NOT NULL "
            "AND purge_attempts < " + std::to_string(kMaxPurgeAttempts) + " "
            "AND ( (ref_table = '' AND ref_id = '' "
            "        AND created_at < NOW() - make_interval(days => $2::int) ) "
            "   OR ( (ref_table <> '' OR ref_id <> '') "
            "        AND deleted_at < NOW() - make_interval(days => $1::int) ) ) "
            "ORDER BY (storage_kind = 'cloudinary') ASC, deleted_at ASC "
            "LIMIT " + std::to_string(batch),
            retain, grace);
    } catch (...) {
        return;
    }
    if (rows.empty()) return;
    int localRemoved = 0, objectRemoved = 0, cloudinaryRemoved = 0, remotePending = 0, failed = 0, abandoned = 0;
    // Object-store DELETEs are synchronous and this cleanup currently runs on
    // a worker pool also used by media operations. Bound remote calls per run
    // so a large backlog or a slow provider cannot occupy that worker for
    // minutes; the next scheduled sweep continues with the remaining rows.
    constexpr int kMaxObjectDeletesPerSweep = 4;
    constexpr int kMaxCloudinaryDeletesPerSweep = 4;
    int objectDeleteAttempts = 0;
    int cloudinaryDeleteAttempts = 0;
    for (const auto& row : rows) {
        const std::string id = row["id"].as<std::string>();
        const std::string storage = row["storage_kind"].isNull() ? "" : row["storage_kind"].as<std::string>();
        const std::string localPath = row["local_path"].isNull() ? "" : row["local_path"].as<std::string>();
        const std::string publicId = row["remote_public_id"].isNull() ? "" : row["remote_public_id"].as<std::string>();
        const std::string objectKey = row["object_key"].isNull() ? "" : row["object_key"].as<std::string>();
        const std::string publicUrl = row["public_url"].isNull() ? "" : row["public_url"].as<std::string>();
        const int attempts = row["purge_attempts"].isNull() ? 0 : row["purge_attempts"].as<int>();
        bool done = false;
        if (storage == "cloudinary") {
            if (publicId.empty()) {
                // Keep this row available for repair; marking it purged would hide
                // a remote object that we cannot identify or actually delete.
                ++remotePending;
                LOG_ERROR << "MediaCleanup: Cloudinary asset has no public_id; manual repair required, id=" << id;
                continue;
            } else {
                const char* apiKey = std::getenv("CLOUDINARY_API_KEY");
                const char* apiSecret = std::getenv("CLOUDINARY_API_SECRET");
                std::string cloudName, resourceType;
                const char* configuredCloud = std::getenv("CLOUDINARY_CLOUD_NAME");
                const bool urlKnown = cloudinaryResourceDetails(publicUrl, cloudName, resourceType);
                if (configuredCloud && *configuredCloud) {
                    const std::string candidate = configuredCloud;
                    const bool validCloudName = candidate.size() <= 128 &&
                        std::all_of(candidate.begin(), candidate.end(), [](unsigned char c) {
                            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                                   (c >= '0' && c <= '9') || c == '-' || c == '_';
                        });
                    if (validCloudName) cloudName = candidate;
                    else {
                        ++remotePending;
                        LOG_ERROR << "MediaCleanup: invalid CLOUDINARY_CLOUD_NAME configuration";
                        continue;
                    }
                }
                if (!apiKey || !*apiKey || !apiSecret || !*apiSecret ||
                    cloudName.empty() || !urlKnown || resourceType.empty()) {
                    ++remotePending;
                    // A missing credential/configuration is not a transient network
                    // failure; keep the row eligible so adding credentials can repair it.
                    continue;
                }
                if (cloudinaryDeleteAttempts >= kMaxCloudinaryDeletesPerSweep) {
                    // Defer remaining remote objects to a later sweep without
                    // charging a retry or monopolizing the media pool on a large backlog.
                    continue;
                }
                ++cloudinaryDeleteAttempts;
                const std::string endpoint = "https://api.cloudinary.com/v1_1/" +
                    cloudName + "/resources/" + resourceType + "/upload";
                const std::string body = "public_ids%5B%5D=" + formEncode(publicId);
                ::utils::HttpClient http;
                const auto response = http.deleteWithBasicAuthAndBody(endpoint, apiKey, apiSecret, body, 8);
                if ((response.code >= 200 && response.code < 300) || response.code == 404) {
                    done = true;
                    ++cloudinaryRemoved;
                } else if (response.code == 401 || response.code == 403) {
                    ++remotePending;
                    LOG_ERROR << "MediaCleanup: Cloudinary rejected configured credentials/permissions id=" << id
                              << " HTTP=" << response.code;
                    continue;
                } else {
                    LOG_WARN << "MediaCleanup: Cloudinary delete failed id=" << id
                             << " HTTP=" << response.code << " err=" << response.error;
                }
            }
        } else if (storage == "object") {
            if (objectDeleteAttempts >= kMaxObjectDeletesPerSweep) {
                // Do not age out or increment the retry counter for rows that
                // were simply deferred to the next sweep.
                continue;
            }
            ++objectDeleteAttempts;
            std::string deleteUrl;
            std::string signError;
            if (!objectKey.empty() &&
                ::utils::Presigner::instance().presignDelete(objectKey, deleteUrl, signError)) {
                ::utils::HttpClient http;
                const auto response = http.deleteObject(deleteUrl, 3);
                // S3-compatible DeleteObject is idempotent; 404 means the
                // object is already absent and the registry can be purged.
                if ((response.code >= 200 && response.code < 300) || response.code == 404) {
                    done = true;
                    ++objectRemoved;
                } else {
                    LOG_WARN << "MediaCleanup: object delete failed id=" << id
                             << " key=" << objectKey << " HTTP=" << response.code
                             << " err=" << response.error;
                }
            } else {
                LOG_WARN << "MediaCleanup: object delete unavailable id=" << id
                         << " key=" << objectKey << " err=" << signError;
            }
        } else if (!localPath.empty()) {
            done = deleteLocalFile(localPath);
            if (done) ++localRemoved;
        } else {
            done = true;
        }
        if (!done) {
            ++failed;
            try {
                db->execSqlSync("UPDATE media_assets SET purge_attempts = purge_attempts + 1 WHERE id=$1", id);
            } catch (...) {}
            if (attempts + 1 >= kMaxPurgeAttempts) {
                ++abandoned;
                LOG_ERROR << "MediaCleanup: giving up after " << kMaxPurgeAttempts
                          << " failed purge attempts; row remains unpurged for manual review, id="
                          << id << " storage=" << storage;
            }
            continue;
        }
        try {
            db->execSqlSync("UPDATE media_assets SET purged_at = NOW(), purge_attempts = 0 WHERE id=$1", id);
        } catch (...) { ++failed; }
    }
    if (localRemoved > 0 || objectRemoved > 0 || cloudinaryRemoved > 0 || remotePending > 0 || failed > 0 || abandoned > 0) {
        LOG_INFO << "MediaCleanup sweep: local_removed=" << localRemoved
                 << " object_removed=" << objectRemoved
                 << " cloudinary_removed=" << cloudinaryRemoved
                 << " cloudinary_pending=" << remotePending
                 << " abandoned=" << abandoned
                 << " failed=" << failed;
    }
}
}
