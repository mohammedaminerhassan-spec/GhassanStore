#include "FastJson.h"

#include <cstdlib>

namespace utils {

#ifdef GS_HAVE_SIMDJSON

namespace {

simdjson::dom::parser& localParser() {
    thread_local simdjson::dom::parser p;
    return p;
}

simdjson::dom::element fieldAt(const simdjson::dom::element& root,
                                std::string_view key) {
    auto r = root.at_key(key);
    if (r.error()) return simdjson::dom::element();
    return r.value_unsafe();
}

}  // namespace

bool convertTo(const simdjson::dom::element& el, Json::Value& out) {
    switch (el.type()) {
        case simdjson::dom::element_type::ARRAY: {
            out = Json::Value(Json::arrayValue);
            for (auto v : el) {
                Json::Value child;
                if (!convertTo(v, child)) return false;
                out.append(std::move(child));
            }
            return true;
        }
        case simdjson::dom::element_type::OBJECT: {
            out = Json::Value(Json::objectValue);
            for (auto kv : el.get_object()) {
                Json::Value child;
                if (!convertTo(kv.value, child)) return false;
                out[std::string(kv.key)] = std::move(child);
            }
            return true;
        }
        case simdjson::dom::element_type::STRING: {
            const std::string_view sv = el.get_string().value();
            out = std::string(sv.data(), sv.size());
            return true;
        }
        case simdjson::dom::element_type::INT64:
            out = Json::Int64(el.get_int64().value_unsafe());
            return true;
        case simdjson::dom::element_type::UINT64:
            out = Json::UInt64(el.get_uint64().value_unsafe());
            return true;
        case simdjson::dom::element_type::DOUBLE:
            out = el.get_double().value_unsafe();
            return true;
        case simdjson::dom::element_type::BOOL:
            out = el.get_bool().value_unsafe();
            return true;
        case simdjson::dom::element_type::NULL_VALUE:
            out = Json::Value(Json::nullValue);
            return true;
        default:
            return false;
    }
}

bool FastDoc::load(std::string_view text) {
    ok_ = false;
    err_ = "empty";
    if (text.empty()) return false;

    buf_ = simdjson::padded_string(text.data(), text.size());

    auto& parser = localParser();
    auto parsed = parser.parse(buf_.data(), buf_.size());
    if (parsed.error()) {
        err_ = simdjson::error_message(parsed.error());
        return false;
    }

    el_ = parsed.value_unsafe();
    if (el_.type() == simdjson::dom::element_type::ARRAY ||
        el_.type() == simdjson::dom::element_type::OBJECT) {
        ok_ = true;
        err_.clear();
        return true;
    }
    err_ = "not a container";
    return false;
}

std::string FastDoc::stringField(std::string_view key,
                                std::string_view fallback) const {
    if (!ok_) return std::string(fallback);
    auto v = fieldAt(el_, key);
    if (v.type() != simdjson::dom::element_type::STRING) {
        return std::string(fallback);
    }
    const std::string_view sv = v.get_string().value();
    return std::string(sv.data(), sv.size());
}

long long FastDoc::intField(std::string_view key, long long fallback) const {
    if (!ok_) return fallback;
    auto v = fieldAt(el_, key);
    if (v.type() == simdjson::dom::element_type::INT64) return v.get_int64().value_unsafe();
    if (v.type() == simdjson::dom::element_type::UINT64) {
        return static_cast<long long>(v.get_uint64().value_unsafe());
    }
    if (v.type() == simdjson::dom::element_type::DOUBLE) {
        return static_cast<long long>(v.get_double().value_unsafe());
    }
    return fallback;
}

double FastDoc::doubleField(std::string_view key, double fallback) const {
    if (!ok_) return fallback;
    auto v = fieldAt(el_, key);
    if (v.type() == simdjson::dom::element_type::DOUBLE) return v.get_double().value_unsafe();
    if (v.type() == simdjson::dom::element_type::INT64) {
        return static_cast<double>(v.get_int64().value_unsafe());
    }
    if (v.type() == simdjson::dom::element_type::UINT64) {
        return static_cast<double>(v.get_uint64().value_unsafe());
    }
    return fallback;
}

bool FastDoc::boolField(std::string_view key, bool fallback) const {
    if (!ok_) return fallback;
    auto v = fieldAt(el_, key);
    if (v.type() == simdjson::dom::element_type::BOOL) return v.get_bool().value_unsafe();
    return fallback;
}

Json::Value FastDoc::toJson() const {
    Json::Value out;
    if (ok_) convertTo(el_, out);
    return out;
}

bool parseFast(std::string_view text, Json::Value& out) {
    if (text.empty()) return false;
    FastDoc doc;
    if (!doc.load(text)) return false;
    return convertTo(doc.root(), out);
}

#else

bool parseFast(std::string_view text, Json::Value& out) {
    if (text.empty()) return false;
    Json::CharReaderBuilder rb;
    rb["collectComments"] = false;
    std::unique_ptr<Json::CharReader> reader(rb.newCharReader());
    return reader->parse(text.data(), text.data() + text.size(), &out, nullptr);
}

#endif

}  // namespace utils