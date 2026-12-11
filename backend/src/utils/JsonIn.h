#pragma once
// JsonIn: a read-only, simdjson-backed view with the subset of the old
// jsoncpp value API that the request handlers actually use.
//
// Why: every POST/PATCH handler used to call req->getJsonObject(), which parses
// the body with jsoncpp and materialises a full value tree (one heap
// allocation per object member, per array element and per string). JsonIn
// parses once with simdjson (SIMD tokenizer, no per-field allocation) and then
// answers field reads straight out of the parsed document.
//
// The conversions intentionally mirror jsoncpp's Value semantics so that
// replacing getJsonObject() with JsonIn::parseBody(req) cannot change behaviour
// for missing keys, wrong types, numeric strings, booleans, etc.
#include <drogon/HttpRequest.h>
#include <simdjson.h>
#include <cstddef>
#include <cstdint>
#include <cmath>
#include <iterator>
#include <limits>
#include <memory>
#include <stdexcept>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "JsonWrite.h"

namespace utils
{
// Thrown by JsonIn conversions on type mismatch (mirrors the old jsoncpp
// LogicError behaviour callers caught); keeps jsoncpp out of the API.
class JsonInTypeError : public std::runtime_error
{
  public:
    explicit JsonInTypeError(const char *msg) : std::runtime_error(msg) {}
};
struct JsonDoc;  // defined in JsonIn.cc (owns the padded buffer + parser)

class JsonIn
{
  public:
    JsonIn() = default;  // null value

    // Parses `text`. Returns nullptr for empty/invalid input, exactly like
    // HttpRequest::getJsonObject() returns an empty shared_ptr.
    static std::shared_ptr<JsonIn> parse(std::string_view text);
    // Parses a request body behind a size gate (default 1MB, env
    // JSON_BODY_MAX_BYTES): over-limit bodies return nullptr and handlers
    // answer invalid_json. Handler-entry order: Governor ticket first,
    // then utils::requestBodyTooLarge(req) Content-Length pre-check, then
    // bearerUid, then parseBody (see ApiUtil.h).
    static std::shared_ptr<JsonIn> parseBody(const drogon::HttpRequestPtr &req);

    // --- type queries (jsoncpp Value::is* semantics) ---------------------
    bool isNull() const;
    bool isObject() const;
    bool isArray() const;
    bool isString() const;
    bool isBool() const;
    bool isInt64() const;
    bool isUInt64() const;
    bool isIntegral() const;  // jsoncpp: int or uint
    bool isDouble() const;
    bool isNumeric() const;   // jsoncpp: int, uint or real
    bool isMember(const char *key) const;

    // --- conversions (jsoncpp Value::as* semantics) ----------------------
    std::string asString() const;
    long long asInt64() const;
    int asInt() const;
    unsigned long long asUInt64() const;
    double asDouble() const;
    bool asBool() const;
    // Non-throwing variants for I/O-thread parse sites (e.g. WS frames):
    // return ""/0/false instead of throwing JsonInTypeError on
    // object/array values. The throwing APIs above are unchanged.
    std::string asStringSafe() const;
    // NOTE(m3): asInt64Safe/asDoubleSafe/asBoolSafe were removed — grep showed
    // zero callers (only asStringSafe is used). Callers needing those should
    // use asInt64/asDouble/asBool guarded by isNumeric/isBool, or re-add.
    // Serializes this value straight from the simdjson document (insertion
    // key order) with no intermediate value tree.
    std::string toJsonString() const;
    // Object members as (key, value) pairs in document order (empty for
    // non-objects): the tree-free replacement for getMemberNames()+[].
    std::vector<std::pair<std::string, JsonIn>> members() const;

    // --- container access ------------------------------------------------
    JsonIn operator[](const char *key) const;
    // O(index) via simdjson array::at (no random access in DOM API); for
    // whole-array walks prefer range-for / begin() which are O(1) amortized.
    JsonIn operator[](int index) const;
    JsonIn get(const char *key) const;
    JsonIn get(const char *key, const JsonIn &def) const;
    JsonIn get(const char *key, const char *def) const;
    JsonIn get(const char *key, const std::string &def) const;
    JsonIn get(const char *key, int def) const;
    JsonIn get(const char *key, long long def) const;
    JsonIn get(const char *key, double def) const;
    JsonIn get(const char *key, bool def) const;
    std::size_t size() const;
    bool empty() const;

    // Range-for over an array (elements) or an object (member values), like
    // jsoncpp's Value iterators. Dereference returns a JsonIn by value; every
    // range-for in the codebase binds it to `const auto&`, which extends the
    // temporary's lifetime to the end of the loop body.
    class iterator
    {
      public:
        using iterator_category = std::forward_iterator_tag;
        using value_type = JsonIn;
        using difference_type = std::ptrdiff_t;
        iterator() = default;
        JsonIn operator*() const;
        iterator &operator++()
        {
            ++i_;
            // Advance the cached simdjson iterator in lockstep (see below).
            if (hasIt_ && doc_ && i_ <= n_)
            {
                if (isObject_) ++objIt_;
                else ++arrIt_;
            }
            return *this;
        }
        iterator operator++(int)
        {
            iterator tmp = *this;
            ++(*this);
            return tmp;
        }
        bool operator==(const iterator &o) const { return i_ == o.i_ && n_ == o.n_; }
        bool operator!=(const iterator &o) const { return !(*this == o); }

      private:
        friend class JsonIn;
        std::shared_ptr<JsonDoc> doc_;
        simdjson::dom::array arr_{};
        simdjson::dom::object obj_{};
        // Cached simdjson iterators, set by begin(): operator* used to
        // re-advance from begin() on every dereference, making range-for
        // over an array O(n^2) -- an attacker-sized array iterated on a
        // worker thread could pin it indefinitely.
        simdjson::dom::array::iterator arrIt_{};
        simdjson::dom::object::iterator objIt_{};
        bool hasIt_ = false;
        std::size_t i_ = 0;
        std::size_t n_ = 0;
        bool isObject_ = false;
    };
    iterator begin() const;
    iterator end() const;

  private:
    std::shared_ptr<JsonDoc> doc_;
    simdjson::dom::element el_{};
    bool has_ = false;
    // Default-argument fallback: get(key, literal) keeps the exact jsoncpp
    // behaviour (including isString()/asBool() on the default) without
    // allocating a simdjson document for a constant. Fallbacks are only
    // ever scalar literals (string/int/uint/double/bool/null) supplied by
    // the get(key, literal) overloads, so a small tagged struct replaces
    // what used to be a heap value member.
    struct Fallback {
        enum class Type { Null, String, Int, UInt, Double, Bool };
        Type type{Type::Null};
        std::string str;
        long long i64{0};
        unsigned long long u64{0};
        double dbl{0.0};
        bool b{false};
    };
    bool hasFallback_ = false;
    Fallback fallback_;
    std::string fallbackAsString() const;
    long long fallbackAsInt64() const;
    unsigned long long fallbackAsUInt64() const;
    double fallbackAsDouble() const;
    bool fallbackAsBool() const;
};

// ── JsonWrite numeric helpers, for values read straight out of a request ──
// Same clamping/validation rules as the former tree-based overloads.
inline int asIntClamped(const JsonIn &v, int fallback, int lo, int hi)
{
    if (v.isNull() || !v.isNumeric())
        return fallback;
    const double d = v.asDouble();
    if (!(d >= static_cast<double>(lo)))
        return fallback;
    if (d >= static_cast<double>(hi))
        return hi;
    if (d <= static_cast<double>(lo))
        return lo;
    return static_cast<int>(d);
}
inline int asIntStrict(const JsonIn &v, int fallback, int lo, int hi, bool &valid)
{
    valid = true;
    if (v.isNull())
        return fallback;
    if (!v.isNumeric())
    {
        valid = false;
        return fallback;
    }
    const double d = v.asDouble();
    if (!std::isfinite(d))
    {
        valid = false;
        return fallback;
    }
    if (d >= static_cast<double>(hi))
        return hi;
    if (d <= static_cast<double>(lo))
        return lo;
    return static_cast<int>(d);
}
inline long long asInt64Clamped(const JsonIn &v, long long fallback, long long lo, long long hi)
{
    if (v.isNull() || !v.isNumeric())
        return fallback;
    if (v.isIntegral())
    {
        const long long n = v.asInt64();
        return n < lo ? lo : (n > hi ? hi : n);
    }
    const double d = v.asDouble();
    if (!(d >= static_cast<double>(lo)))
        return fallback;
    if (d >= static_cast<double>(hi))
        return hi;
    if (d <= static_cast<double>(lo))
        return lo;
    return static_cast<long long>(d);
}
inline long long asInt64Strict(const JsonIn &v, long long fallback, long long lo, long long hi,
                              bool &valid)
{
    valid = true;
    if (v.isNull())
        return fallback;
    if (!v.isNumeric())
    {
        valid = false;
        return fallback;
    }
    if (v.isIntegral())
    {
        const long long n = v.asInt64();
        return n < lo ? lo : (n > hi ? hi : n);
    }
    const double d = v.asDouble();
    if (!std::isfinite(d))
    {
        valid = false;
        return fallback;
    }
    if (d >= static_cast<double>(hi))
        return hi;
    if (d <= static_cast<double>(lo))
        return lo;
    return static_cast<long long>(d);
}
inline long long asInt64Exact(const JsonIn &v, long long fallback, long long lo, long long hi,
                             bool &valid)
{
    valid = true;
    if (v.isNull())
        return fallback;
    if (!v.isNumeric())
    {
        valid = false;
        return fallback;
    }
    if (v.isIntegral())
    {
        const long long n = v.asInt64();
        if (n < lo || n > hi)
        {
            valid = false;
            return fallback;
        }
        return n;
    }
    const double d = v.asDouble();
    // (double)LLONG_MAX rounds up to 2^63, so hi=LLONG_MAX needs the explicit
    // upper-bound check: casting 2^63 to long long would be UB.
    if (!std::isfinite(d) || d < static_cast<double>(lo) || d > static_cast<double>(hi) ||
        d >= 9223372036854775808.0)
    {
        valid = false;
        return fallback;
    }
    return static_cast<long long>(d);
}

// First present of two aliased keys (camelCase/snake_case), mirroring
// nested get(k1, get(k2, null)) without materializing a tree:
// returns k1's value when k1 is a member (even if JSON null), else k2's
// when present, else a null JsonIn.
inline JsonIn firstOf(const JsonIn &obj, const char *k1, const char *k2)
{
    if (obj.isMember(k1)) return obj[k1];
    if (obj.isMember(k2)) return obj[k2];
    return JsonIn{};
}
}  // namespace utils
