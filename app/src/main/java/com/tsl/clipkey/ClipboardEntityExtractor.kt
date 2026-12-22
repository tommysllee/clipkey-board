package com.tsl.clipkey

import java.util.Locale

object ClipboardEntityExtractor {

    enum class EntityType(val badge: String) {
        URL("URL"),
        EMAIL("EMAIL"),
        AMOUNT("AMOUNT"),
        PHONE("HP")
    }

    data class ExtractedEntity(
        val type: EntityType,
        val value: String
    )

    private val urlRegex = Regex(
        """\b(?:https?://|www\.)[^\s<>"'\)\]]+""",
        RegexOption.IGNORE_CASE
    )

    private val emailRegex = Regex(
        """\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b"""
    )

    private val amountRegex = Regex(
        """(?:(?:Rp\.?|IDR|USD|EUR|SGD|MYR|JPY|GBP|AUD)\s*\d[\d.,]*(?:\s*(?:rb|ribu|jt|juta|m|miliar|k|b))?\b|\$\s*\d[\d.,]*(?:\s*(?:k|m|b))?\b)""",
        RegexOption.IGNORE_CASE
    )

    private val phoneRegex = Regex(
        """(?<!\w)(?:(?:\+62|62|0)[\s\-]?8\d[\d\s\-]{6,13}|(?:\+62|0)\d{2,3}[\s\-]?\d{5,9}|\+\d{1,3}[\s\-]?\(?\d{1,4}\)?[\d\s\-]{6,14})(?!\w)"""
    )

    private fun trimTrailingPunct(s: String): String {
        var out = s.trim()
        while (out.isNotEmpty() && out.last() in charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}')) {
            out = out.dropLast(1).trimEnd()
        }
        return out
    }

    /**
     * Extracts structured entities (URL, email, amount, phone) from copied text.
     * Excludes values that equal the full trimmed text to avoid duplicate clips.
     */
    fun extract(rawText: String, maxItems: Int = 8): List<ExtractedEntity> {
        val fullTrimmed = rawText.trim()
        if (fullTrimmed.length < 4 || fullTrimmed.length > 20_000) return emptyList()

        val results = ArrayList<ExtractedEntity>()
        val seen = HashSet<String>()

        fun addIfNew(type: EntityType, raw: String) {
            if (results.size >= maxItems) return
            val cleaned = trimTrailingPunct(raw).replace(Regex("""\s+"""), " ")
            if (cleaned.isEmpty()) return
            if (cleaned.equals(fullTrimmed, ignoreCase = true)) return
            val key = "${type.name}:${cleaned.lowercase(Locale.ROOT)}"
            if (seen.add(key)) {
                results.add(ExtractedEntity(type, cleaned))
            }
        }

        val masked = StringBuilder(fullTrimmed)

        fun maskRange(range: IntRange) {
            for (i in range.first..range.last.coerceAtMost(masked.length - 1)) {
                if (i >= 0) masked[i] = ' '
            }
        }

        // 1. URLs
        for (m in urlRegex.findAll(fullTrimmed)) {
            addIfNew(EntityType.URL, m.value)
            maskRange(m.range)
        }

        // 2. Emails
        for (m in emailRegex.findAll(masked.toString())) {
            addIfNew(EntityType.EMAIL, m.value)
            maskRange(m.range)
        }

        // 3. Amounts (Rp / IDR / $ / etc.)
        for (m in amountRegex.findAll(masked.toString())) {
            val cleaned = trimTrailingPunct(m.value)
            if (cleaned.any { it.isDigit() }) {
                addIfNew(EntityType.AMOUNT, cleaned)
                maskRange(m.range)
            }
        }

        // 4. Phone numbers (Indonesian & international)
        for (m in phoneRegex.findAll(masked.toString())) {
            val cleaned = trimTrailingPunct(m.value).replace(Regex("""\s+"""), " ")
            val digits = cleaned.count { it.isDigit() }
            if (digits in 8..15) {
                addIfNew(EntityType.PHONE, cleaned)
            }
        }

        return results
    }

    /**
     * Infers the entity type badge for an existing clip if the entire clip is a single entity.
     */
    fun detectType(text: String): EntityType? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 300 || t.contains('\n')) return null
        if (urlRegex.matches(t)) return EntityType.URL
        if (emailRegex.matches(t)) return EntityType.EMAIL
        if (amountRegex.matches(t)) return EntityType.AMOUNT
        if (phoneRegex.matches(t)) {
            val digits = t.count { it.isDigit() }
            if (digits in 8..15) return EntityType.PHONE
        }
        return null
    }
}
