#include "JsonIn.h"
#include "FastJson.h"
#include <algorithm>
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
    for (auto kv : obj)
    {
        if (kv.key == wanted)
        {
            found = true;
            return kv.value;
        }
    }
    return {};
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
    return parse(std::string_view(body.data(), body.size()));
}

// ── type queries ─────────────────────────────────────────────────────────

bool JsonIn::isNull() const
{
    if (hasFallback_)
        return fallback_.isNull();
    return !has_ || el_.type() == kNullType;
}

bool JsonIn::isObject() const
{
    if (hasFallback_)
        return fallback_.isObject();
    return has_ && el_.type() == ET::OBJECT;
}

bool JsonIn::isArray() const
{
    if (hasFallback_)
        return fallback_.isArray();
    return has_ && el_.type() == ET::ARRAY;
}

bool JsonIn::isString() const
{
    if (hasFallback_)
        return fallback_.isString();
    return has_ && el_.type() == ET::STRING;
}

bool JsonIn::isBool() const
{
    if (hasFallback_)
        return fallback_.isBool();
    return has_ && el_.type() == ET::BOOL;
}

bool JsonIn::isInt64() const
{
    if (hasFallback_)
        return fallback_.isInt64();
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
        return fallback_.isUInt64();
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
        return fallback_.isIntegral();
    if (!has_)
        return false;
    const auto t = el_.type();
    return t == ET::INT64 || t == ET::UINT64;
}

bool JsonIn::isDouble() const
{
    if (hasFallback_)
        return fallback_.isDouble();
    return has_ && el_.type() == ET::DOUBLE;
}

bool JsonIn::isNumeric() const
{
    if (hasFallback_)
        return fallback_.isNumeric();
    if (!has_)
        return false;
    const auto t = el_.type();
    return t == ET::INT64 || t == ET::UINT64 || t == ET::DOUBLE;
}

bool JsonIn::isMember(const char *key) const
{
    if (hasFallback_)
        return key && fallback_.isMember(key);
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
        return fallback_.asString();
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
            throw Json::LogicError("Type is not convertible to string");
    }
}

long long JsonIn::asInt64() const
{
    if (hasFallback_)
        return fallback_.asInt64();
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
            throw Json::LogicError("Type is not convertible to Int64");
    }
}

int JsonIn::asInt() const
{
    if (hasFallback_)
        return fallback_.asInt();
    // Clamp instead of truncating: values >2^31 used to wrap silently.
    const long long v = asInt64();
    if (v > std::numeric_limits<int>::max()) return std::numeric_limits<int>::max();
    if (v < std::numeric_limits<int>::min()) return std::numeric_limits<int>::min();
    return static_cast<int>(v);
}

unsigned long long JsonIn::asUInt64() const
{
    if (hasFallback_)
        return fallback_.asUInt64();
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
            throw Json::LogicError("Type is not convertible to UInt64");
    }
}

double JsonIn::asDouble() const
{
    if (hasFallback_)
        return fallback_.asDouble();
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
            throw Json::LogicError("Type is not convertible to double");
    }
}

bool JsonIn::asBool() const
{
    if (hasFallback_)
        return fallback_.asBool();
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
            throw Json::LogicError("Value is not convertible to bool");
    }
}

Json::Value JsonIn::toValue() const
{
    if (hasFallback_)
        return fallback_;
    Json::Value out(Json::nullValue);
    if (!has_)
        return out;
    if (!convertTo(el_, out))
        return Json::Value(Json::nullValue);
    return out;
}

// ── container access ────────────────────────────────────────────────────

JsonIn JsonIn::operator[](const char *key) const
{
    if (hasFallback_)
    {
        JsonIn out;
        out.hasFallback_ = true;
        out.fallback_ = key ? fallback_[key] : Json::Value(Json::nullValue);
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
        out.fallback_ = index >= 0 ? fallback_[index] : Json::Value(Json::nullValue);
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
    if (hasFallback_)
        return (key && fallback_.isMember(key)) ? (*this)[key] : def;
    if (has_ && key && el_.type() == ET::OBJECT && isMember(key))
        return (*this)[key];
    return def;
}

JsonIn JsonIn::get(const char *key, const char *def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_ = Json::Value(def ? def : "");
    }
    return v;
}

JsonIn JsonIn::get(const char *key, const std::string &def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_ = Json::Value(def);
    }
    return v;
}

JsonIn JsonIn::get(const char *key, int def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_ = Json::Value(def);
    }
    return v;
}

JsonIn JsonIn::get(const char *key, long long def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_ = Json::Value(Json::Int64(def));
    }
    return v;
}

JsonIn JsonIn::get(const char *key, double def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_ = Json::Value(def);
    }
    return v;
}

JsonIn JsonIn::get(const char *key, bool def) const
{
    JsonIn v = get(key, JsonIn{});
    if (!v.has_ && !v.hasFallback_)
    {
        v.hasFallback_ = true;
        v.fallback_ = Json::Value(def);
    }
    return v;
}

Json::Value JsonIn::get(const char *key, const Json::Value &def) const
{
    if (hasFallback_)
        return (key && fallback_.isMember(key)) ? fallback_[key] : def;
    if (has_ && key && el_.type() == ET::OBJECT && isMember(key))
        return (*this)[key].toValue();
    return def;
}

std::size_t JsonIn::size() const
{
    if (hasFallback_)
        return fallback_.size();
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
    if (isObject_)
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
        it.n_ = arr.size();
    }
    else if (el_.type() == ET::OBJECT)
    {
        simdjson::dom::object obj;
        if (el_.get_object().get(obj) != simdjson::SUCCESS)
            return it;
        it.obj_ = obj;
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
