#pragma once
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
class JsonInTypeError : public std::runtime_error
{
  public:
    explicit JsonInTypeError(const char *msg) : std::runtime_error(msg) {}
};
struct JsonDoc;

class JsonIn
{
  public:
    JsonIn() = default;
    static std::shared_ptr<JsonIn> parse(std::string_view text);
    static std::shared_ptr<JsonIn> parseBody(const drogon::HttpRequestPtr &req);
    bool isNull() const;
    bool isObject() const;
    bool isArray() const;
    bool isString() const;
    bool isBool() const;
    bool isInt64() const;
    bool isUInt64() const;
    bool isIntegral() const;
    bool isDouble() const;
    bool isNumeric() const;
    bool isMember(const char *key) const;
    std::string asString() const;
    long long asInt64() const;
    int asInt() const;
    unsigned long long asUInt64() const;
    double asDouble() const;
    bool asBool() const;
    std::string asStringSafe() const;
    std::string toJsonString() const;
    std::vector<std::pair<std::string, JsonIn>> members() const;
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
    std::size_t size() const;
    bool empty() const;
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
    if (!std::isfinite(d) || d < static_cast<double>(lo) || d > static_cast<double>(hi) ||
        d >= 9223372036854775808.0)
    {
        valid = false;
        return fallback;
    }
    return static_cast<long long>(d);
}
inline JsonIn firstOf(const JsonIn &obj, const char *k1, const char *k2)
{
    if (obj.isMember(k1)) return obj[k1];
    if (obj.isMember(k2)) return obj[k2];
    return JsonIn{};
}
}
