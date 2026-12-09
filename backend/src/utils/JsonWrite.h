#pragma once
#include <drogon/HttpResponse.h>
#include <json/json.h>
#include <array>
#include <charconv>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <string_view>
#include <vector>
namespace utils
{
namespace detail
{
inline constexpr std::array<bool, 256> makeEscapeTable()
{
    std::array<bool, 256> t{};
    for (int i = 0; i < 0x20; ++i)
        t[static_cast<size_t>(i)] = true;
    t[static_cast<size_t>('"')] = true;
    t[static_cast<size_t>('\\')] = true;
    t[static_cast<size_t>('\b')] = true;
    t[static_cast<size_t>('\f')] = true;
    t[static_cast<size_t>('\n')] = true;
    t[static_cast<size_t>('\r')] = true;
    t[static_cast<size_t>('\t')] = true;
    return t;
}
inline constexpr std::array<bool, 256> kNeedEscape = makeEscapeTable();
inline void appendEscaped(std::string &out, const char *p, size_t n)
{
    out.push_back('"');
    size_t run = 0;
    for (size_t i = 0; i < n; ++i)
    {
        const unsigned char c = static_cast<unsigned char>(p[i]);
        if (!kNeedEscape[c])
            continue;
        if (i > run)
            out.append(p + run, i - run);
        switch (c)
        {
            case '"':
                out.append("\\\"", 2);
                break;
            case '\\':
                out.append("\\\\", 2);
                break;
            case '\b':
                out.append("\\b", 2);
                break;
            case '\f':
                out.append("\\f", 2);
                break;
            case '\n':
                out.append("\\n", 2);
                break;
            case '\r':
                out.append("\\r", 2);
                break;
            case '\t':
                out.append("\\t", 2);
                break;
            default:
            {
                char buf[7];
                std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(c));
                out.append(buf, 6);
                break;
            }
        }
        run = i + 1;
    }
    if (n > run)
        out.append(p + run, n - run);
    out.push_back('"');
}
inline void appendNumber(std::string &out, double d)
{
    if (!std::isfinite(d))
    {
        out.append("null", 4);
        return;
    }

    // Preserve the JSON spelling of negative zero. It compares equal to +0,
    // but some clients use its sign when later performing floating-point math.
    if (d == 0.0)
    {
        if (std::signbit(d))
            out.append("-0", 2);
        else
            out.push_back('0');
        return;
    }

    // Keep integer-looking values compact, but check the conversion range
    // BEFORE casting. A finite double can still be far outside int64_t and
    // converting it first invokes undefined/implementation-defined behavior.
    if (d > -1e15 && d < 1e15)
    {
        const auto integer = static_cast<long long>(d);
        if (static_cast<double>(integer) == d)
        {
            char intBuf[24];
            const auto intResult = std::to_chars(intBuf, intBuf + sizeof(intBuf), integer);
            if (intResult.ec == std::errc())
            {
                out.append(intBuf, static_cast<size_t>(intResult.ptr - intBuf));
                return;
            }
            // Fall through to floating to_chars as a safe fallback.
        }
    }

    // C++20 floating-point to_chars emits a shortest round-trippable decimal
    // without allocating a locale-aware stream or doing snprintf + strtod
    // round-trip probes for every numeric field in every response.
    char buf[128];
    const auto result = std::to_chars(
        buf, buf + sizeof(buf), d, std::chars_format::general);
    if (result.ec == std::errc())
    {
        out.append(buf, static_cast<size_t>(result.ptr - buf));
        return;
    }

    // Defensive fallback for standard libraries with an incomplete floating
    // to_chars implementation. The buffer is ample for a finite double.
    const int n = std::snprintf(buf, sizeof(buf), "%.17g", d);
    if (n > 0 && static_cast<size_t>(n) < sizeof(buf))
        out.append(buf, static_cast<size_t>(n));
}
template <typename T>
inline void appendInteger(std::string &out, T v)
{
    char buf[24];
    const auto res = std::to_chars(buf, buf + sizeof(buf), v);
    if (res.ec == std::errc())
        out.append(buf, static_cast<size_t>(res.ptr - buf));
    else
        appendNumber(out, static_cast<double>(v));
}
inline void appendAny(std::string &out, const Json::Value &v)
{
    switch (v.type())
    {
        case Json::nullValue:
            out.append("null", 4);
            return;
        case Json::stringValue:
        {
            const char *s = v.asCString();
            appendEscaped(out, s, std::strlen(s));
            return;
        }
        case Json::booleanValue:
            if (v.asBool())
                out.append("true", 4);
            else
                out.append("false", 5);
            return;
        case Json::intValue:
            appendInteger<decltype(v.asLargestInt())>(out, v.asLargestInt());
            return;
        case Json::uintValue:
            appendInteger<decltype(v.asLargestUInt())>(out, v.asLargestUInt());
            return;
        case Json::realValue:
            appendNumber(out, v.asDouble());
            return;
        case Json::arrayValue:
        {
            out.push_back('[');
            auto it = v.begin();
            auto end = v.end();
            if (it != end)
            {
                appendAny(out, *it);
                ++it;
                while (it != end)
                {
                    out.push_back(',');
                    appendAny(out, *it);
                    ++it;
                }
            }
            out.push_back(']');
            return;
        }
        case Json::objectValue:
        {
            out.push_back('{');
            auto it = v.begin();
            auto end = v.end();
            if (it != end)
            {
                char const *nameEnd = nullptr;
                char const *name = it.memberName(&nameEnd);
                appendEscaped(out, name, static_cast<size_t>(nameEnd - name));
                out.push_back(':');
                appendAny(out, *it);
                ++it;
                while (it != end)
                {
                    out.push_back(',');
                    nameEnd = nullptr;
                    name = it.memberName(&nameEnd);
                    appendEscaped(out, name, static_cast<size_t>(nameEnd - name));
                    out.push_back(':');
                    appendAny(out, *it);
                    ++it;
                }
            }
            out.push_back('}');
            return;
        }
        default:
            out.append("null", 4);
            return;
    }
}
}
inline void appendJson(std::string &out, const Json::Value &v)
{
    detail::appendAny(out, v);
}
// Rough size estimate for a JSON value, used to size the output buffer up
// front. Reserving 512 bytes for an object or an array forced the buffer to
// be reallocated and copied a dozen times for a 50-item product page.
inline std::size_t jsonSizeHint(const Json::Value &v)
{
    if (!v.isObject() && !v.isArray())
        return 64;
    const auto n = v.size();
    if (n == 0)
        return 256;
    // ~128 bytes per element covers a typical product/reel/card object.
    std::size_t hint = 256 + static_cast<std::size_t>(n) * 128;
    if (hint > (4u * 1024u * 1024u))
        hint = 4u * 1024u * 1024u;
    return hint;
}
inline std::string jsonString(const Json::Value &v)
{
    std::string out;
    out.reserve(jsonSizeHint(v));
    detail::appendAny(out, v);
    return out;
}

// Streaming JSON writer: builds the response body directly into one string
// with NO Json::Value tree (no per-field std::string copies, no map nodes).
// This is the write-side counterpart of the simdjson request parser
// (JsonIn/FastDoc): simdjson itself is parse-only, so outbound JSON is
// produced here with the same table-driven escaping + to_chars numbers as
// appendAny above. Usage:
//   JsonBuilder b;
//   b.beginObj().strField("id", row.id).intField("price", 99).endObj();
//   auto resp = jsonResponseStr(b.take());
// Arrays: b.beginArr(); ...items...; b.endArr();
class JsonBuilder
{
public:
    JsonBuilder() { out_.reserve(1024); }
    explicit JsonBuilder(std::size_t reserveBytes) { out_.reserve(reserveBytes); }

    JsonBuilder &beginObj()
    {
        beforeValue();
        out_.push_back('{');
        stack_.push_back(Ctx{true, true, false});
        return *this;
    }
    JsonBuilder &endObj()
    {
        out_.push_back('}');
        if (!stack_.empty()) stack_.pop_back();
        return *this;
    }
    JsonBuilder &beginArr()
    {
        beforeValue();
        out_.push_back('[');
        stack_.push_back(Ctx{false, true, false});
        return *this;
    }
    JsonBuilder &endArr()
    {
        out_.push_back(']');
        if (!stack_.empty()) stack_.pop_back();
        return *this;
    }
    JsonBuilder &key(std::string_view k)
    {
        beforeValue();
        detail::appendEscaped(out_, k.data(), k.size());
        out_.push_back(':');
        if (!stack_.empty()) stack_.back().afterKey = true;
        return *this;
    }
    JsonBuilder &str(std::string_view v)
    {
        beforeValue();
        detail::appendEscaped(out_, v.data(), v.size());
        return *this;
    }
    JsonBuilder &num(double d)
    {
        beforeValue();
        detail::appendNumber(out_, d);
        return *this;
    }
    JsonBuilder &integer(long long v)
    {
        beforeValue();
        detail::appendInteger(out_, v);
        return *this;
    }
    JsonBuilder &uinteger(unsigned long long v)
    {
        beforeValue();
        detail::appendInteger(out_, v);
        return *this;
    }
    JsonBuilder &boolean(bool v)
    {
        beforeValue();
        out_.append(v ? "true" : "false", v ? 4 : 5);
        return *this;
    }
    JsonBuilder &nullval()
    {
        beforeValue();
        out_.append("null", 4);
        return *this;
    }
    // Append a pre-serialized JSON fragment (array element or field value).
    JsonBuilder &raw(std::string_view json)
    {
        beforeValue();
        out_.append(json);
        return *this;
    }
    JsonBuilder &valueless(std::string_view json)
    {
        out_.append(json);
        return *this;
    }
    // Named field shortcuts (object context).
    JsonBuilder &strField(std::string_view k, std::string_view v) { key(k); return str(v); }
    JsonBuilder &intField(std::string_view k, long long v) { key(k); return integer(v); }
    JsonBuilder &uintField(std::string_view k, unsigned long long v) { key(k); return uinteger(v); }
    JsonBuilder &numField(std::string_view k, double v) { key(k); return num(v); }
    JsonBuilder &boolField(std::string_view k, bool v) { key(k); return boolean(v); }
    JsonBuilder &nullField(std::string_view k) { key(k); return nullval(); }
    JsonBuilder &rawField(std::string_view k, std::string_view json) { key(k); return valueless(json); }

    const std::string &str() const { return out_; }
    std::string take() { return std::move(out_); }
    std::size_t size() const { return out_.size(); }

private:
    struct Ctx
    {
        bool isObj;
        bool first;
        bool afterKey = false;
    };
    void beforeValue()
    {
        if (stack_.empty()) return;
        Ctx &c = stack_.back();
        if (c.isObj && c.afterKey)
        {
            c.afterKey = false;
            return;
        }
        if (!c.first) out_.push_back(',');
        c.first = false;
    }
    std::string out_;
    std::vector<Ctx> stack_;
};
inline int asIntClamped(const Json::Value &v, int fallback, int lo, int hi)
{
    if (v.isNull() || !v.isNumeric())
        return fallback;
    double d = v.asDouble();
    if (!(d >= static_cast<double>(lo)))
        return fallback;
    if (d >= static_cast<double>(hi))
        return hi;
    if (d <= static_cast<double>(lo))
        return lo;
    return static_cast<int>(d);
}
inline int asIntStrict(const Json::Value &v, int fallback, int lo, int hi, bool &valid)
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
inline long long asInt64Clamped(const Json::Value &v, long long fallback, long long lo, long long hi)
{
    if (v.isNull() || !v.isNumeric())
        return fallback;
    if (v.isIntegral())
    {
        const auto n = v.asLargestInt();
        if (n < lo)
            return lo;
        if (n > hi)
            return hi;
        return static_cast<long long>(n);
    }
    double d = v.asDouble();
    if (!(d >= static_cast<double>(lo)))
        return fallback;
    if (d >= static_cast<double>(hi))
        return hi;
    if (d <= static_cast<double>(lo))
        return lo;
    return static_cast<long long>(d);
}
inline long long asInt64Strict(const Json::Value &v, long long fallback, long long lo, long long hi,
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
        const auto n = v.asLargestInt();
        return n < lo ? lo : (n > hi ? hi : static_cast<long long>(n));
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
inline long long asInt64Exact(const Json::Value &v, long long fallback, long long lo, long long hi,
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
        const auto n = v.asLargestInt();
        if (n < lo || n > hi)
        {
            valid = false;
            return fallback;
        }
        return static_cast<long long>(n);
    }
    const double d = v.asDouble();
    if (!std::isfinite(d) || d < static_cast<double>(lo) || d > static_cast<double>(hi))
    {
        valid = false;
        return fallback;
    }
    return static_cast<long long>(d);
}
inline void setContentType(const drogon::HttpResponsePtr &resp, const std::string &mime)
{
    resp->removeHeader("content-type");
    resp->setContentTypeString(mime);
}
inline void markJson(const drogon::HttpResponsePtr &resp)
{
    setContentType(resp, "application/json");
}
inline drogon::HttpResponsePtr jsonResponse(const Json::Value &v)
{
    std::string body;
    body.reserve(jsonSizeHint(v));
    detail::appendAny(body, v);
    auto resp = drogon::HttpResponse::newHttpResponse();
    resp->setBody(std::move(body));
    markJson(resp);
    return resp;
}
// Streaming-builder counterpart: body is already serialized JSON text.
inline drogon::HttpResponsePtr jsonResponseStr(std::string body)
{
    auto resp = drogon::HttpResponse::newHttpResponse();
    resp->setBody(std::move(body));
    markJson(resp);
    return resp;
}
inline drogon::HttpResponsePtr jsonResponse(JsonBuilder &&b)
{
    return jsonResponseStr(b.take());
}
// {"error":"..."} response without building a Json::Value tree.
inline drogon::HttpResponsePtr jsonError(std::string_view msg)
{
    JsonBuilder b;
    b.beginObj().strField("error", msg).endObj();
    return jsonResponseStr(b.take());
}
}
