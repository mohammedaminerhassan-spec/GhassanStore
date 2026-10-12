#pragma once

#include <cstddef>
#include <string>

namespace utils {

inline size_t utf8SafeCut(const std::string& s, size_t maxBytes) {
    if (s.size() <= maxBytes) return s.size();
    size_t end = maxBytes;
    while (end > 0 && (static_cast<unsigned char>(s[end]) & 0xC0) == 0x80) --end;
    return end;
}

inline std::string truncateUtf8(const std::string& s, size_t maxBytes) {
    if (s.size() <= maxBytes) return s;
    return s.substr(0, utf8SafeCut(s, maxBytes));
}

}