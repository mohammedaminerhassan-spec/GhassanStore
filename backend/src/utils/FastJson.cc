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
#endif
}
