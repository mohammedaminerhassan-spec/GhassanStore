#include "JsonIn.h"
#include <algorithm>
#include <charconv>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>

namespace utils
{
// Owns everything a parsed view points into: the padded copy of the body and
// the parser's internal tape/string buffers. Copies of JsonIn share it, so a
// parsed request stays valid when it is captured by a worker lambda and the
// original request object is gone.
struct JsonDoc
{
    // The document owns the parsed tape/string buffer. The parser that
    // produced it is a reused thread-local (see localParser), so a request no
    // longer pays for a fresh simdjson parser allocation.
    simdjson::dom::document document;
    simdjson::padded_string buf;
    simdjson::dom::element root{};
};

namespace
{
using ET = simdjson::dom::element_type;

simdjson::dom::parser &localParser()
{
    thread_local simdjson::dom::parser parser;
    return parser;
}

constexpr ET kNullType = ET::NULL_VALUE;

std::string_view stringOf(const simdjson::dom::element &el)
{
    const auto res = el.get_string();
    return res.error() ? std::string_view{} : res.value_unsafe();
}

// Serializes a dom element without materializing a value tree.
// Object keys keep document (insertion) order; numbers use the same
// JsonBuilder spelling as outbound responses.
void appendElementJson(std::string &out, const simdjson::dom::element &el)
{
    switch (el.type())
    {
        case ET::OBJECT: {
            simdjson::dom::object obj;
            if (el.get_object().get(obj) != simdjson::SUCCESS) { out.append("null", 4); return; }
            out.push_back('{');
            bool first = true;
            for (auto kv : obj)
            {
                if (!first) out.push_back(',');
                first = false;
                detail::appendEscaped(out, kv.key.data(), kv.key.size());
                out.push_back(':');
                appendElementJson(out, kv.value);
            }
            out.push_back('}');
            return;
        }
        case ET::ARRAY: {
            simdjson::dom::array arr;
            if (el.get_array().get(arr) != simdjson::SUCCESS) { out.append("null", 4); return; }
            out.push_back('[');
            bool first = true;
            for (auto v : arr)
            {
                if (!first) out.push_back(',');
                first = false;
                appendElementJson(out, v);
            }
            out.push_back(']');
            return;
        }
        case ET::STRING: {
            const std::string_view sv = stringOf(el);
            // appendEscaped already surrounds the value with quotes.
            detail::appendEscaped(out, sv.data(), sv.size());
            return;
        }
        case ET::INT64:
            detail::appendInteger(out, el.get_int64().value_unsafe());
            return;
        case ET::UINT64:
            detail::appendInteger(out, el.get_uint64().value_unsafe());
            return;
        case ET::DOUBLE:
            detail::appendNumber(out, el.get_double().value_unsafe());
            return;
        case ET::BOOL:
            out.append(el.get_bool().value_unsafe() ? "true" : "false",
                       el.get_bool().value_unsafe() ? 4 : 5);
            return;
        default:
            out.append("null", 4);
            return;
    }
}

// jsoncpp's valueToString(double): "%.17g".
std::string doubleToString(double d)
{
    char buf[64];
    const int n = std::snprintf(buf, sizeof(buf), "%.17g", d);
    return n > 0 ? std::string(buf, static_cast<std::size_t>(n)) : std::string{};
}

long long strToInt64(std::string_view sv)
{
    const std::string s(sv);
    errno = 0;
    const long long v = std::strtoll(s.c_str(), nullptr, 10);
    // Out-of-range strings used to wrap silently; clamp like a checked parse.
    if (errno == ERANGE)
        return v > 0 ? std::numeric_limits<long long>::max()
                     : std::numeric_limits<long long>::min();
    return v;
}

unsigned long long strToUInt64(std::string_view sv)
{
    const std::string s(sv);
    errno = 0;
    const unsigned long long v = std::strtoull(s.c_str(), nullptr, 10);
    if (errno == ERANGE)
        return std::numeric_limits<unsigned long long>::max();
    return v;
}

// A double outside the int64/uint64 range is undefined behaviour in a plain
// static_cast. Clamp instead: callers validate the result against their own
// bounds anyway, and an unrepresentable value must never become an arbitrary
// negative number.
long long doubleToInt64(double d)
{
    if (!std::isfinite(d))
        return 0;
    if (d >= static_cast<double>(std::numeric_limits<long long>::max()))
        return std::numeric_limits<long long>::max();
    if (d <= static_cast<double>(std::numeric_limits<long long>::min()))
        return std::numeric_limits<long long>::min();
    return static_cast<long long>(d);
}

unsigned long long doubleToUInt64(double d)
{
    if (!std::isfinite(d) || d <= 0.0)
        return 0;
    if (d >= static_cast<double>(std::numeric_limits<unsigned long long>::max()))
        return std::numeric_limits<unsigned long long>::max();
    return static_cast<unsigned long long>(d);
}

double strToDouble(std::string_view sv)
{
    const std::string s(sv);
    return std::strtod(s.c_str(), nullptr);
}

// Linear member lookup through the iterator API. simdjson's object::operator[]
// / at_key came and went between releases; begin()/end() + key_value_pair are
// stable across every version this project builds with, and request objects
// have a handful of fields, so the linear scan is free.
simdjson::dom::element findMember(const simdjson::dom::object &obj, const char *key,
                                 bool &found)
{
    found = false;
    if (!key)
        return {};
    const std::string_view wanted(key);
    // Return the LAST match: jsoncpp objects keep the last duplicate key,
    // and callers validate with JsonIn then serialize the same document, so
    // first-match here would let duplicate-key payloads smuggle a different
    // value past validation into the materialized tree.
    simdjson::dom::element last{};
    for (auto kv : obj)
    {
        if (kv.key == wanted)
        {
            found = true;
            last = kv.value;
        }
    }
    return last;
}
}  // namespace

std::shared_ptr<JsonIn> JsonIn::parse(std::string_view text)
{
    if (text.empty())
        return nullptr;
    auto doc = std::make_shared<JsonDoc>();
    doc->buf = simdjson::padded_string(text.data(), text.size());
    // parse_into_document(): the thread-local parser keeps its capacity across
    // requests, while the returned document owns the result and stays valid
    // after the parser is reused by the next request on this thread.
    const auto parsed = localParser().parse_into_document(doc->document, doc->buf.data(), doc->buf.size());
    if (parsed.error())
        return nullptr;
    doc->root = parsed.value_unsafe();
    auto in = std::make_shared<JsonIn>();
    in->doc_ = doc;
    in->el_ = doc->root;
    in->has_ = true;
    return in;
}

std::shared_ptr<JsonIn> JsonIn::parseBody(const drogon::HttpRequestPtr &req)
{
    if (!req)
        return nullptr;
    const auto &body = req->body();
    if (body.empty())
        return nullptr;
    // H-2 size gate: handlers parse on whatever thread calls this, so an
    // unbounded body (17MB nginx/Drogon cap) must not reach simdjson.
    // Default 1MB; JSON_BODY_MAX_BYTES (strict whole-string parse, clamped
    // [64KB, 17MB]) raises it for the rare legitimate large payload.
    // Handler-entry pattern for controller owners: (1) Governor ticket,
    // (2) utils::requestBodyTooLarge(req) Content-Length pre-check,
    // (3) bearerUid, (4) parseBody — see ApiUtil.h.
    static const std::size_t kMaxBodyBytes = [] {
        const char* e = std::getenv("JSON_BODY_MAX_BYTES");
        if (!e) return std::size_t{1024 * 1024};
        const std::string s(e);
        long long v = 0;
        const auto res = std::from_chars(s.data(), s.data() + s.size(), v);
        if (res.ec != std::errc() || res.ptr != s.data() + s.size() || v <= 0)
            return std::size_t{1024 * 1024};
        if (v < 64 * 1024) v = 64 * 1024;
        if (v > 17 * 1024 * 1024) v = 17 * 1024 * 1024;
        return static_cast<std::size_t>(v);
    }();
    if (body.size() > kMaxBodyBytes)
        return nullptr;
    return parse(std::string_view(body.data(), body.size()));
}

// ── type queries ─────────────────────────────────────────────────────────

bool JsonIn::isNull() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::Null;
    return !has_ || el_.type() == kNullType;
}

bool JsonIn::isObject() const
{
    if (hasFallback_)
        return false;  // fallbacks are scalars only
    return has_ && el_.type() == ET::OBJECT;
}

bool JsonIn::isArray() const
{
    if (hasFallback_)
        return false;  // fallbacks are scalars only
    return has_ && el_.type() == ET::ARRAY;
}

bool JsonIn::isString() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::String;
    return has_ && el_.type() == ET::STRING;
}

bool JsonIn::isBool() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::Bool;
    return has_ && el_.type() == ET::BOOL;
}

bool JsonIn::isInt64() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::Int;
    if (!has_)
        return false;
    if (el_.type() == ET::INT64)
        return true;
    if (el_.type() == ET::UINT64)
        return el_.get_uint64().value_unsafe() <=
               static_cast<unsigned long long>(std::numeric_limits<long long>::max());
    return false;
}

bool JsonIn::isUInt64() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::UInt ||
               (fallback_.type == Fallback::Type::Int && fallback_.i64 >= 0);
    if (!has_)
        return false;
    if (el_.type() == ET::UINT64)
        return true;
    if (el_.type() == ET::INT64)
        return el_.get_int64().value_unsafe() >= 0;
    return false;
}

bool JsonIn::isIntegral() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::Int || fallback_.type == Fallback::Type::UInt;
    if (!has_)
        return false;
    const auto t = el_.type();
    return t == ET::INT64 || t == ET::UINT64;
}

bool JsonIn::isDouble() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::Double;
    return has_ && el_.type() == ET::DOUBLE;
}

bool JsonIn::isNumeric() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::Int || fallback_.type == Fallback::Type::UInt ||
               fallback_.type == Fallback::Type::Double;
    if (!has_)
        return false;
    const auto t = el_.type();
    return t == ET::INT64 || t == ET::UINT64 || t == ET::DOUBLE;
}

bool JsonIn::isMember(const char *key) const
{
    if (hasFallback_)
    {
        (void)key;
        return false;  // scalar fallbacks have no members
    }
    if (!has_ || !key || el_.type() != ET::OBJECT)
        return false;
    simdjson::dom::object obj;
    if (el_.get_object().get(obj) != simdjson::SUCCESS)
        return false;
    bool found = false;
    (void)findMember(obj, key, found);
    return found;
}

// ── conversions ──────────────────────────────────────────────────────────

std::string JsonIn::asString() const
{
    if (hasFallback_)
        return fallbackAsString();
    if (!has_)
        return {};
    switch (el_.type())
    {
        case kNullType:
            return {};
        case ET::STRING:
            return std::string(stringOf(el_));
        case ET::INT64:
            return std::to_string(el_.get_int64().value_unsafe());
        case ET::UINT64:
            return std::to_string(el_.get_uint64().value_unsafe());
        case ET::DOUBLE:
            return doubleToString(el_.get_double().value_unsafe());
        case ET::BOOL:
            return el_.get_bool().value_unsafe() ? "true" : "false";
        default:
            throw JsonInTypeError("Type is not convertible to string");
    }
}

long long JsonIn::asInt64() const
{
    if (hasFallback_)
        return fallbackAsInt64();
    if (!has_)
        return 0;
    switch (el_.type())
    {
        case kNullType:
            return 0;
        case ET::INT64:
            return el_.get_int64().value_unsafe();
        case ET::UINT64: {
            const auto u = el_.get_uint64().value_unsafe();
            return u > static_cast<unsigned long long>(std::numeric_limits<long long>::max())
                       ? std::numeric_limits<long long>::max()
                       : static_cast<long long>(u);
        }
        case ET::DOUBLE:
            return doubleToInt64(el_.get_double().value_unsafe());
        case ET::BOOL:
            return el_.get_bool().value_unsafe() ? 1 : 0;
        case ET::STRING:
            return strToInt64(stringOf(el_));
        default:
            throw JsonInTypeError("Type is not convertible to Int64");
    }
}

int JsonIn::asInt() const
{
    if (hasFallback_)
    {
        const long long v = fallbackAsInt64();
        if (v > std::numeric_limits<int>::max()) return std::numeric_limits<int>::max();
        if (v < std::numeric_limits<int>::min()) return std::numeric_limits<int>::min();
        return static_cast<int>(v);
    }
    // Clamp instead of truncating: values >2^31 used to wrap silently.
    const long long v = asInt64();
    if (v > std::numeric_limits<int>::max()) return std::numeric_limits<int>::max();
    if (v < std::numeric_limits<int>::min()) return std::numeric_limits<int>::min();
    return static_cast<int>(v);
}

unsigned long long JsonIn::asUInt64() const
{
    if (hasFallback_)
        return fallbackAsUInt64();
    if (!has_)
        return 0;
    switch (el_.type())
    {
        case kNullType:
            return 0;
        case ET::INT64: {
            const auto n = el_.get_int64().value_unsafe();
            return n < 0 ? 0ULL : static_cast<unsigned long long>(n);
        }
        case ET::UINT64:
            return el_.get_uint64().value_unsafe();
        case ET::DOUBLE:
            return doubleToUInt64(el_.get_double().value_unsafe());
        case ET::BOOL:
            return el_.get_bool().value_unsafe() ? 1u : 0u;
        case ET::STRING: {
            return strToUInt64(stringOf(el_));
        }
        default:
            throw JsonInTypeError("Type is not convertible to UInt64");
    }
}

double JsonIn::asDouble() const
{
    if (hasFallback_)
        return fallbackAsDouble();
    if (!has_)
        return 0.0;
    switch (el_.type())
    {
        case kNullType:
            return 0.0;
        case ET::INT64:
            return static_cast<double>(el_.get_int64().value_unsafe());
        case ET::UINT64:
            return static_cast<double>(el_.get_uint64().value_unsafe());
        case ET::DOUBLE:
            return el_.get_double().value_unsafe();
        case ET::BOOL:
            return el_.get_bool().value_unsafe() ? 1.0 : 0.0;
        case ET::STRING:
            return strToDouble(stringOf(el_));
        default:
            throw JsonInTypeError("Type is not convertible to double");
    }
}

bool JsonIn::asBool() const
{
    if (hasFallback_)
        return fallbackAsBool();
    if (!has_)
        return false;
    switch (el_.type())
    {
        case kNullType:
            return false;
        case ET::BOOL:
            return el_.get_bool().value_unsafe();
        case ET::INT64:
            return el_.get_int64().value_unsafe() != 0;
        case ET::UINT64:
            return el_.get_uint64().value_unsafe() != 0;
        case ET::DOUBLE:
            return el_.get_double().value_unsafe() != 0.0;
        case ET::STRING:
            return !stringOf(el_).empty();
        default:
            throw JsonInTypeError("Value is not convertible to bool");
    }
}

std::string JsonIn::asStringSafe() const
{
    try { return asString(); } catch (const JsonInTypeError&) { return {}; }
}



// Scalar fallback conversions, mirroring the element paths above exactly
// (jsoncpp semantics for literal defaults supplied to get(key, literal)).
std::string JsonIn::fallbackAsString() const
{
    switch (fallback_.type)
    {
        case Fallback::Type::String: return fallback_.str;
        case Fallback::Type::Int: return std::to_string(fallback_.i64);
        case Fallback::Type::UInt: return std::to_string(fallback_.u64);
        case Fallback::Type::Double: return doubleToString(fallback_.dbl);
        case Fallback::Type::Bool: return fallback_.b ? "true" : "false";
        default: return {};
    }
}

long long JsonIn::fallbackAsInt64() const
{
    switch (fallback_.type)
    {
        case Fallback::Type::Int: return fallback_.i64;
        case Fallback::Type::UInt:
            return fallback_.u64 > static_cast<unsigned long long>(std::numeric_limits<long long>::max())
                       ? std::numeric_limits<long long>::max()
                       : static_cast<long long>(fallback_.u64);
        case Fallback::Type::Double: return doubleToInt64(fallback_.dbl);
        case Fallback::Type::Bool: return fallback_.b ? 1 : 0;
        case Fallback::Type::String: return strToInt64(fallback_.str);
        default: return 0;
    }
}

unsigned long long JsonIn::fallbackAsUInt64() const
{
    switch (fallback_.type)
    {
        case Fallback::Type::Int:
            return fallback_.i64 < 0 ? 0ULL : static_cast<unsigned long long>(fallback_.i64);
        case Fallback::Type::UInt: return fallback_.u64;
        case Fallback::Type::Double: return doubleToUInt64(fallback_.dbl);
        case Fallback::Type::Bool: return fallback_.b ? 1u : 0u;
        case Fallback::Type::String: return strToUInt64(fallback_.str);
        default: return 0;
    }
}

double JsonIn::fallbackAsDouble() const
{
    switch (fallback_.type)
    {
        case Fallback::Type::Int: return static_cast<double>(fallback_.i64);
        case Fallback::Type::UInt: return static_cast<double>(fallback_.u64);
        case Fallback::Type::Double: return fallback_.dbl;
        case Fallback::Type::Bool: return fallback_.b ? 1.0 : 0.0;
        case Fallback::Type::String: return strToDouble(fallback_.str);
        default: return 0.0;
    }
}

bool JsonIn::fallbackAsBool() const
{
    switch (fallback_.type)
    {
        case Fallback::Type::Bool: return fallback_.b;
        case Fallback::Type::Int: return fallback_.i64 != 0;
        case Fallback::Type::UInt: return fallback_.u64 != 0;
        case Fallback::Type::Double: return fallback_.dbl != 0.0;
        case Fallback::Type::String: return !fallback_.str.empty();
        default: return false;
    }
}

std::string JsonIn::toJsonString() const
{
    std::string out;
    if (hasFallback_)
    {
        switch (fallback_.type)
        {
            case Fallback::Type::String:
                // appendEscaped already surrounds the value with quotes.
                detail::appendEscaped(out, fallback_.str.data(), fallback_.str.size());
                break;
            case Fallback::Type::Int:
                detail::appendInteger(out, fallback_.i64);
                break;
            case Fallback::Type::UInt:
                detail::appendInteger(out, fallback_.u64);
                break;
            case Fallback::Type::Double:
                detail::appendNumber(out, fallback_.dbl);
                break;
            case Fallback::Type::Bool:
                out.append(fallback_.b ? "true" : "false", fallback_.b ? 4 : 5);
                break;
            default:
                out.append("null", 4);
                break;
        }
        return out;
    }
    if (!has_)
    {
        out.append("null", 4);
        return out;
    }
    appendElementJson(out, el_);
    return out;
}

std::vector<std::pair<std::string, JsonIn>> JsonIn::members() const
{
    std::vector<std::pair<std::string, JsonIn>> out;
    if (hasFallback_) return out;  // scalar fallbacks have no members
    if (!has_ || el_.type() != ET::OBJECT) return out;
    simdjson::dom::object obj;
    if (el_.get_object().get(obj) != simdjson::SUCCESS) return out;
    out.reserve(obj.size());
    for (auto kv : obj)
    {
        JsonIn v;
        v.doc_ = doc_;
        v.el_ = kv.value;
        v.has_ = true;
        out.emplace_back(std::string(kv.key), std::move(v));
    }
    return out;
}

// ── container access ────────────────────────────────────────────────────

JsonIn JsonIn::operator[](const char *key) const
{
    if (hasFallback_)
    {
        JsonIn out;
        out.hasFallback_ = true;
        // Scalar fallbacks have no members: chained access stays null.
        return out;
    }
    if (!has_ || !key || el_.type() != ET::OBJECT)
        return JsonIn{};
    simdjson::dom::object obj;
    if (el_.get_object().get(obj) != simdjson::SUCCESS)
        return JsonIn{};
    bool found = false;
    const auto member = findMember(obj, key, found);
    if (!found)
        return JsonIn{};
    JsonIn out;
    out.doc_ = doc_;
    out.el_ = member;
    out.has_ = true;
    return out;
}

JsonIn JsonIn::operator[](int index) const
{
    if (hasFallback_)
    {
        JsonIn out;
        out.hasFallback_ = true;
        // Scalar fallbacks have no elements: chained access stays null.
        return out;
    }
    if (!has_ || index < 0 || el_.type() != ET::ARRAY)
        return JsonIn{};
    simdjson::dom::array arr;
    if (el_.get_array().get(arr) != simdjson::SUCCESS)
        return JsonIn{};
    const auto res = arr.at(static_cast<std::size_t>(index));
    if (res.error())
        return JsonIn{};
    JsonIn out;
    out.doc_ = doc_;
    out.el_ = res.value_unsafe();
    out.has_ = true;
    return out;
}

JsonIn JsonIn::get(const char *key) const
{
    return (*this)[key];
}

JsonIn JsonIn::get(const char *key, const JsonIn &def) const
{
    // Single findMember scan (M-3): previously isMember(key) scanned the
    // object and operator[](key) scanned it again; one scan decides both
    // presence and value now.
    if (hasFallback_) return def;  // scalar fallbacks have no members
    if (!has_ || !key || el_.type() != ET::OBJECT) return def;
    simdjson::dom::object obj;
    if (el_.get_object().get(obj) != simdjson::SUCCESS) return def;
    bool found = false;
    const auto member = findMember(obj, key, found);
    if (!found) return def;
    JsonIn out;
    out.doc_ = doc_;
    out.el_ = member;
    out.has_ = true;
    return out;
}

JsonIn JsonIn::get(const char *key, const char *def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_.type = Fallback::Type::String;
        v.fallback_.str = def ? def : "";
    }
    return v;
}

JsonIn JsonIn::get(const char *key, const std::string &def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_.type = Fallback::Type::String;
        v.fallback_.str = def;
    }
    return v;
}

JsonIn JsonIn::get(const char *key, int def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_.type = Fallback::Type::Int;
        v.fallback_.i64 = def;
    }
    return v;
}

JsonIn JsonIn::get(const char *key, long long def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_.type = Fallback::Type::Int;
        v.fallback_.i64 = def;
    }
    return v;
}

JsonIn JsonIn::get(const char *key, double def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_.type = Fallback::Type::Double;
        v.fallback_.dbl = def;
    }
    return v;
}

JsonIn JsonIn::get(const char *key, bool def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_.type = Fallback::Type::Bool;
        v.fallback_.b = def;
    }
    return v;
}

std::size_t JsonIn::size() const
{
    if (hasFallback_)
        return fallback_.type == Fallback::Type::String ? fallback_.str.size() : 0;
    if (!has_)
        return 0;
    switch (el_.type())
    {
        case ET::ARRAY: {
            simdjson::dom::array arr;
            if (el_.get_array().get(arr) != simdjson::SUCCESS)
                return 0;
            return arr.size();
        }
        case ET::OBJECT: {
            simdjson::dom::object obj;
            if (el_.get_object().get(obj) != simdjson::SUCCESS)
                return 0;
            return obj.size();
        }
        case ET::STRING:
            return stringOf(el_).size();
        default:
            return 0;
    }
}

bool JsonIn::empty() const
{
    return size() == 0;
}

// ── iteration ───────────────────────────────────────────────────────────

JsonIn JsonIn::iterator::operator*() const
{
    JsonIn out;
    if (!doc_ || i_ >= n_)
        return out;
    out.doc_ = doc_;
    if (hasIt_)
    {
        // O(1) dereference through the cached iterator (advanced by ++).
        out.el_ = isObject_ ? (*objIt_).value : *arrIt_;
    }
    else if (isObject_)
    {
        auto it = obj_.begin();
        std::advance(it, static_cast<std::ptrdiff_t>(i_));
        out.el_ = (*it).value;
    }
    else
    {
        const auto res = arr_.at(i_);
        if (res.error())
            return JsonIn{};
        out.el_ = res.value_unsafe();
    }
    out.has_ = true;
    return out;
}

JsonIn::iterator JsonIn::begin() const
{
    iterator it;
    if (hasFallback_ || !has_)
        return it;
    if (el_.type() == ET::ARRAY)
    {
        simdjson::dom::array arr;
        if (el_.get_array().get(arr) != simdjson::SUCCESS)
            return it;
        it.arr_ = arr;
        it.arrIt_ = arr.begin();
        it.hasIt_ = true;
        it.n_ = arr.size();
    }
    else if (el_.type() == ET::OBJECT)
    {
        simdjson::dom::object obj;
        if (el_.get_object().get(obj) != simdjson::SUCCESS)
            return it;
        it.obj_ = obj;
        it.objIt_ = obj.begin();
        it.hasIt_ = true;
        it.isObject_ = true;
        it.n_ = obj.size();
    }
    else
    {
        return it;
    }
    it.doc_ = doc_;
    return it;
}

JsonIn::iterator JsonIn::end() const
{
    iterator it;
    if (hasFallback_ || !has_)
        return it;
    if (el_.type() == ET::ARRAY)
    {
        simdjson::dom::array arr;
        if (el_.get_array().get(arr) == simdjson::SUCCESS)
            it.n_ = arr.size();
    }
    else if (el_.type() == ET::OBJECT)
    {
        simdjson::dom::object obj;
        if (el_.get_object().get(obj) == simdjson::SUCCESS)
            it.n_ = obj.size();
        it.isObject_ = true;
    }
    it.i_ = it.n_;
    return it;
}
}  // namespace utils
