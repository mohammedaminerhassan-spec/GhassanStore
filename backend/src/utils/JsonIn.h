#pragma once
// JsonIn: a read-only, simdjson-backed view with the subset of the jsoncpp
// Json::Value API that the request handlers actually use.
//
// Why: every POST/PATCH handler used to call req->getJsonObject(), which parses
// the body with jsoncpp and materialises a full Json::Value tree (one heap
// allocation per object member, per array element and per string). JsonIn
// parses once with simdjson (SIMD tokenizer, no per-field allocation) and then
// answers field reads straight out of the parsed document.
//
// The conversions intentionally mirror jsoncpp's Value semantics so that
// replacing getJsonObject() with JsonIn::parseBody(req) cannot change behaviour
// for missing keys, wrong types, numeric strings, booleans, etc.
#include <drogon/HttpRequest.h>
#include <json/json.h>
#include <simdjson.h>
#include <cstddef>
#include <cstdint>
#include <iterator>
#include <memory>
#include <string>
#include <string_view>

#include "JsonWrite.h"

namespace utils
{
struct JsonDoc;  // defined in JsonIn.cc (owns the padded buffer + parser)

class JsonIn
{
  public:
    JsonIn() = default;  // null value

    // Parses `text`. Returns nullptr for empty/invalid input, exactly like
    // HttpRequest::getJsonObject() returns an empty shared_ptr.
    static std::shared_ptr<JsonIn> parse(std::string_view text);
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
    // Materialises this value as a Json::Value. Used only where the existing
    // code really needs a jsoncpp tree (e.g. a default argument).
    Json::Value toValue() const;

    // --- container access ------------------------------------------------
    JsonIn operator[](const char *key) const;
    JsonIn operator[](int index) const;
    JsonIn get(const char *key) const;
    JsonIn get(const char *key, const JsonIn &def) const;
    JsonIn get(const char *key, const char *def) const;
    JsonIn get(const char *key, const std::string &def) const;
    JsonIn get(const char *key, int def) const;
    JsonIn get(const char *key, long long def) const;
    JsonIn get(const char *key, double def) const;
    JsonIn get(const char *key, bool def) const;
    Json::Value get(const char *key, const Json::Value &def) const;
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
    // allocating a simdjson document for a constant.
    bool hasFallback_ = false;
    Json::Value fallback_;
};

// ── JsonWrite numeric helpers, for values read straight out of a request ──
// Same clamping/validation rules as the Json::Value overloads in JsonWrite.h.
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
    if (!std::isfinite(d) || d < static_cast<double>(lo) || d > static_cast<double>(hi))
    {
        valid = false;
        return fallback;
    }
    return static_cast<long long>(d);
}
}  // namespace utils
