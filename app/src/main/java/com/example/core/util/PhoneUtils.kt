package com.example.core.util
// F-58: hoisted — previously recompiled on every invocation.
private val PHONE_STRIP_REGEX = Regex("[\\s\\-()]+")
fun normalizeMoroccanPhone(raw: String): String {
    var p = raw.trim().replace(PHONE_STRIP_REGEX, "")
    if (p.isEmpty()) return p
    if (p.startsWith("+212")) return p
    if (p.startsWith("00212")) return "+" + p.removePrefix("00")
    // F-58: tightened — "212" + 10-digit local number (leading 0) previously
    // produced "+2120…"; require the 9-digit national number form.
    if (p.startsWith("212") && p.length == 12 && (p[3] == '6' || p[3] == '7')) return "+$p"
    if ((p.startsWith("06") || p.startsWith("07")) && p.length == 10) {
        return "+212" + p.substring(1)
    }
    if (p.length == 9 && (p.startsWith("6") || p.startsWith("7"))) {
        return "+212$p"
    }
    return p
}
fun isValidNormalizedPhone(normalized: String): Boolean {
    if (!normalized.startsWith("+212")) return false
    val rest = normalized.removePrefix("+212")
    return rest.length == 9 && rest.all(Char::isDigit) && (rest.startsWith("6") || rest.startsWith("7"))
}
