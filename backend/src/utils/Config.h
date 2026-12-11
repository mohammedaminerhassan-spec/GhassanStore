#pragma once
#include <string>
#include <algorithm>
#include <cstdlib>
#include <cctype>
#include <charconv>
#include <trantor/utils/Logger.h>
#include "ApiUtil.h"
namespace utils {
// Strict boolean environment parsing for safety escape hatches.
//
// Accepts only 1/true (case-insensitive) as true and 0/false as false.
// Unset, empty and whitespace-only values are treated as "not set" (false)
// without being reported. Any other non-empty value is rejected (false) and
// flagged through `ignored` so the caller can log a single warning that names
// the variable but never echoes the value. This fails closed: a stray API key pasted
// into a boolean variable can never enable a permissive mode.
inline bool strictEnvBool(const char* name, bool* ignored = nullptr) {
    if (ignored) *ignored = false;
    const char* v = std::getenv(name);
    if (!v || !*v) return false;
    std::string s(v);
    std::transform(s.begin(), s.end(), s.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    const auto first = s.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return false;
    const auto last = s.find_last_not_of(" \t\r\n");
    s = s.substr(first, last - first + 1);
    if (s == "1" || s == "true") return true;
    if (s == "0" || s == "false") return false;
    if (ignored) *ignored = true;
    return false;
}
// THE single strict integer env parser (H-8/H-10), reused by Config,
// Governor and WorkerPools. Whole-string std::from_chars parse after
// trimming: junk ("12abc"), negatives where lo>=0 would wrap under stoull,
// and out-of-range values never silently become a different number —
// unparsable -> fallback (invalid flag + WARN naming the variable, value
// never echoed), out-of-range -> clamped to [lo,hi] (WARN). Negative values
// parse fine but clamp to lo.
inline long long strictEnvInt(const char* name, long long fallback, long long lo, long long hi,
                              bool* clamped = nullptr, bool* invalid = nullptr) {
    if (clamped) *clamped = false;
    if (invalid) *invalid = false;
    const char* raw = std::getenv(name);
    if (!raw || !*raw) return fallback;
    std::string s(raw);
    const auto b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return fallback;
    const auto l = s.find_last_not_of(" \t\r\n");
    s = s.substr(b, l - b + 1);
    long long v = 0;
    const auto res = std::from_chars(s.data(), s.data() + s.size(), v);
    if (res.ec != std::errc() || res.ptr != s.data() + s.size()) {
        if (invalid) *invalid = true;
        LOG_WARN << "[Config] env " << name << " is not a valid integer; using fallback " << fallback;
        return fallback;
    }
    if (v < lo || v > hi) {
        if (clamped) *clamped = true;
        const long long c = v < lo ? lo : hi;
        LOG_WARN << "[Config] env " << name << "=" << v << " clamped to " << c;
        return c;
    }
    return v;
}
// H-8/H-10 single config source: AppConfig keeps ONLY the fields actually
// read via Config::get() (grep-verified across backend/src: main.cc reads
// database.maxConnections, jwt.issuer, jwt.audience, server.drogonThreads).
// Every other setting is read from the environment directly at its point of
// use (strictEnvInt / getenv); the former Redis/Fcm/Agora/PayPal/Media/
// WorkerPool/Governor/Logging config structs were dead and are deleted.
struct DatabaseConfig {
    int maxConnections = 16;
};
struct JwtConfig {
    std::string issuer = "ghassanstore";
    std::string audience = "ghassanstore-api";
};
struct ServerConfig {
    int drogonThreads = 2;
};
struct AppConfig {
    DatabaseConfig database;
    JwtConfig jwt;
    ServerConfig server;
};
class Config {
public:
    static Config& instance() {
        static Config cfg;
        return cfg;
    }
    const AppConfig& get() const { return config_; }
    void loadFromEnv();
    void validate() const;
private:
    Config() = default;
    AppConfig config_;
    static std::string getEnv(const std::string& key, const std::string& defaultValue = "");
};
} // namespace utils
