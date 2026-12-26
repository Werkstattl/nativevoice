package com.werkstattl.nativevoice

private val webAddress = Regex("""(?:https?://|www\.)[^\s<>]+""", RegexOption.IGNORE_CASE)

// A browser can append a source URL or a Chrome text-fragment link to a selection.
// Keep paragraph breaks, embedded links and ordinary quotation marks in authored text.
internal fun browserText(raw: String, title: String? = null): String? {
    if (raw.isBlank()) return null
    val value = raw.trimEnd()
    if (!title.isNullOrBlank() && value.startsWith(title) && value.getOrNull(title.length)?.isWhitespace() == true) {
        val remainder = value.removePrefix(title).trim()
        if (remainder.isWebAddress()) return remainder
    }
    val lastLine = value.substringAfterLast('\n').trim()
    if (value.contains('\n') && lastLine.isWebAddress()) {
        val passage = value.substringBeforeLast('\n').trimEnd()
        if (passage.isBlank()) return lastLine
        if (passage.isQuoted()) return passage.removeSurrounding("\"").takeIf { it.isNotBlank() }
        if (lastLine.substringAfter('#', "").contains(":~:text=")) return passage
    }
    if (value.isQuoted() && raw.drop(value.length).contains('\n')) {
        return value.removeSurrounding("\"").takeIf { it.isNotBlank() }
    }
    return raw
}

internal fun String.isWebAddress(): Boolean = webAddress.matches(trim())

private fun String.isQuoted() = length >= 2 && first() == '"' && last() == '"'
