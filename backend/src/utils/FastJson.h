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

    std::string stringField(std::string_view key,
                            std::string_view fallback = {}) const;
    long long intField(std::string_view key, long long fallback = 0) const;
    double doubleField(std::string_view key, double fallback = 0.0) const;
    bool boolField(std::string_view key, bool fallback = false) const;

    Json::Value toJson() const;

private:
    simdjson::padded_string buf_;
    simdjson::dom::element el_{};
    bool ok_ = false;
    std::string err_ = "not loaded";
};

bool convertTo(const simdjson::dom::element& el, Json::Value& out);

#endif

}  // namespace utils