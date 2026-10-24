#pragma once

#include <algorithm>
#include <limits>
#include <string>

namespace utils {

// Parse a non-negative decimal currency amount into minor units (cents).
// Accepted forms are digits with an optional decimal point and one or two
// fractional digits. Rejecting any non-digit prevents std::stoll from
// accepting an otherwise-valid prefix such as "49junk".
inline long long parseCents(const std::string& value) {
    if (value.empty() || value.size() > 32) return -1;

    const std::size_t dot = value.find('.');
    if (dot != std::string::npos && value.find('.', dot + 1) != std::string::npos)
        return -1;

    const std::string whole = dot == std::string::npos ? value : value.substr(0, dot);
    std::string fraction = dot == std::string::npos ? std::string{} : value.substr(dot + 1);
    const auto digitsOnly = [](const std::string& input) {
        return !input.empty() && std::all_of(input.begin(), input.end(), [](unsigned char ch) {
            return ch >= '0' && ch <= '9';
        });
    };

    if (!digitsOnly(whole)) return -1;
    if (dot != std::string::npos &&
        (fraction.empty() || !digitsOnly(fraction) || fraction.size() > 2))
        return -1;

    try {
        const long long units = std::stoll(whole);
        while (fraction.size() < 2) fraction.push_back('0');
        const long long minor = std::stoll(fraction);
        if (units < 0 || minor < 0 || minor > 99 ||
            units > (std::numeric_limits<long long>::max() - minor) / 100)
            return -1;
        return units * 100 + minor;
    } catch (...) {
        return -1;
    }
}

}  // namespace utils
