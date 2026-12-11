#pragma once
#include <cstddef>
#include <string>
namespace utils {
inline size_t utf8SafeCut(const std::string& s, size_t maxBytes) {
    // Validates UTF-8 sequence structure (lead ranges, continuation bytes,
    // overlong/surrogate/out-of-range code points) and returns the longest
    // valid prefix within maxBytes. For valid input this is exactly the old
    // continuation-backoff result; invalid input is cut at the first bad
    // sequence instead of passing through still-invalid bytes.
    const size_t limit = maxBytes < s.size() ? maxBytes : s.size();
    size_t i = 0;
    size_t lastGood = 0;
    while (i < limit) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        size_t len = 0;
        unsigned int cp = 0;
        if (c < 0x80) {
            len = 1;
            cp = c;
        } else if ((c & 0xE0) == 0xC0) {
            len = 2;
            cp = c & 0x1F;
        } else if ((c & 0xF0) == 0xE0) {
            len = 3;
            cp = c & 0x0F;
        } else if ((c & 0xF0) == 0xF0 && c < 0xF5) {
            // 4-byte lead is 11110xxx (0xF0..0xF7 by mask); 0xF5..0xF7 encode
            // code points above U+10FFFF and are rejected up front instead of
            // relying on the range check below catching them after the fact.
            len = 4;
            cp = c & 0x07;
        } else {
            break;  // stray continuation or invalid lead (0xF8-0xFF)
        }
        if (i + len > limit) break;  // sequence straddles the cut
        bool ok = true;
        for (size_t k = 1; k < len; ++k) {
            const unsigned char cc = static_cast<unsigned char>(s[i + k]);
            if ((cc & 0xC0) != 0x80) { ok = false; break; }
            cp = (cp << 6) | (cc & 0x3F);
        }
        if (!ok) break;
        const unsigned int minCp = len == 2 ? 0x80u : len == 3 ? 0x800u : len == 4 ? 0x10000u : 0u;
        if (cp < minCp || cp > 0x10FFFFu || (cp >= 0xD800u && cp <= 0xDFFFu)) break;
        i += len;
        lastGood = i;
    }
    return lastGood;
}
inline std::string truncateUtf8(const std::string& s, size_t maxBytes) {
    if (s.size() <= maxBytes) return s;
    return s.substr(0, utf8SafeCut(s, maxBytes));
}
}
