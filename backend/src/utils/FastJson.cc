#include "FastJson.h"
#include <cstdlib>
namespace utils {
#ifdef GS_HAVE_SIMDJSON
namespace {
simdjson::dom::parser& localParser() {
    thread_local simdjson::dom::parser p;
    return p;
}
}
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
    // parse_into_document() keeps the parser (and its capacity) reusable while
    // doc_ owns the result: el_ must not point into a parser that the next
    // parse on this thread overwrites.
    const auto parsed = parser.parse_into_document(doc_, buf_.data(), buf_.size());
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
}
