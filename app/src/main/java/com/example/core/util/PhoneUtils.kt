package com.example.core.util

fun isEmailIdentifier(input: String): Boolean = input.trim().contains('@')

fun isPhoneIdentifier(input: String): Boolean {
    val t = input.trim()
    return t.isNotEmpty() && !t.contains('@')
}

fun normalizeMoroccanPhone(raw: String): String {
    var p = raw.trim().replace(Regex("[\\s\\-()]+"), "")
    if (p.isEmpty()) return p
    if (p.startsWith("+212")) return p
    if (p.startsWith("00212")) return "+" + p.removePrefix("00")
    if (p.startsWith("212") && p.length in 12..13) return "+$p"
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
