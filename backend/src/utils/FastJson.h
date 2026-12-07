#pragma once
#include <json/json.h>
#include <memory>
#include <string>
#include <string_view>
#ifdef GS_HAVE_SIMDJSON
#include <simdjson.h>
#endif
namespace utils {
bool parseFast(std::string_view text, Json::Value& out);
#ifdef GS_HAVE_SIMDJSON
class FastDoc {
public:
    FastDoc() = default;
    bool load(std::string_view text);
    bool ok() const noexcept { return ok_; }
    simdjson::dom::element root() const noexcept { return el_; }
    const std::string& error() const noexcept { return err_; }
private:
    simdjson::padded_string buf_;
    // Owns the parsed tape/string buffer so root() stays valid even after the
    // reused thread-local parser handles another document on this thread.
    simdjson::dom::document doc_;
    simdjson::dom::element el_{};
    bool ok_ = false;
    std::string err_ = "not loaded";
};
bool convertTo(const simdjson::dom::element& el, Json::Value& out);
#endif
}
