package com.tsl.clipkey

import android.content.Context

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("clipkey_prefs", Context.MODE_PRIVATE)

    var enabledLanguages: String
        get() = prefs.getString("enabled_languages", "en,id") ?: "en,id"
        set(v) = prefs.edit().putString("enabled_languages", v).apply()

    var activeLanguage: String
        get() = prefs.getString("active_language", "id") ?: "id"
        set(v) = prefs.edit().putString("active_language", v).apply()

    var showNumberRow: Boolean
        get() = prefs.getBoolean("show_number_row", true)
        set(v) = prefs.edit().putBoolean("show_number_row", v).apply()

    var showNumberRowForPasswords: Boolean
        get() = prefs.getBoolean("show_number_row_passwords", false)
        set(v) = prefs.edit().putBoolean("show_number_row_passwords", v).apply()

    var showEmojiKey: Boolean
        get() = prefs.getBoolean("show_emoji_key", false)
        set(v) = prefs.edit().putBoolean("show_emoji_key", v).apply()

    var showLanguageSwitchKey: Boolean
        get() = prefs.getBoolean("show_language_switch_key", true)
        set(v) = prefs.edit().putBoolean("show_language_switch_key", v).apply()

    var showCommaKey: Boolean
        get() = prefs.getBoolean("show_comma_key", true)
        set(v) = prefs.edit().putBoolean("show_comma_key", v).apply()

    var showPeriodKey: Boolean
        get() = prefs.getBoolean("show_period_key", true)
        set(v) = prefs.edit().putBoolean("show_period_key", v).apply()

    var fontStyle: String
        get() = prefs.getString("font_style", "default") ?: "default"
        set(v) = prefs.edit().putString("font_style", v).apply()

    var fontSizeSp: Int
        get() = prefs.getInt("font_size_sp", 22)
        set(v) = prefs.edit().putInt("font_size_sp", v.coerceIn(16, 30)).apply()

    var emojiSizeSp: Int
        get() = prefs.getInt("emoji_size_sp", 24)
        set(v) = prefs.edit().putInt("emoji_size_sp", v.coerceIn(18, 34)).apply()

    var showSuggestionStrip: Boolean
        get() = prefs.getBoolean("show_suggestion_strip", true)
        set(v) = prefs.edit().putBoolean("show_suggestion_strip", v).apply()

    var oneHandedMode: Int
        get() = prefs.getInt("one_handed_mode", 0)
        set(v) = prefs.edit().putInt("one_handed_mode", v).apply()

    var floatingMode: Boolean
        get() = prefs.getBoolean("floating_mode", false)
        set(v) = prefs.edit().putBoolean("floating_mode", v).apply()

    var keyboardHeightScale: Int
        get() = prefs.getInt("keyboard_height_scale", 100)
        set(v) = prefs.edit().putInt("keyboard_height_scale", v.coerceIn(75, 135)).apply()

    var keyboardBottomPaddingDp: Int
        get() = prefs.getInt("keyboard_bottom_padding_dp", 0)
        set(v) = prefs.edit().putInt("keyboard_bottom_padding_dp", v.coerceIn(0, 180)).apply()

    var doubleSpacePeriod: Boolean
        get() = prefs.getBoolean("double_space_period", false)
        set(v) = prefs.edit().putBoolean("double_space_period", v).apply()

    var autoSpacePunct: Boolean
        get() = prefs.getBoolean("auto_space_punct", false)
        set(v) = prefs.edit().putBoolean("auto_space_punct", v).apply()

    var autoSwitchAfterApostrophe: Boolean
        get() = prefs.getBoolean("auto_switch_apostrophe", true)
        set(v) = prefs.edit().putBoolean("auto_switch_apostrophe", v).apply()

    var showSymbolHints: Boolean
        get() = prefs.getBoolean("show_symbol_hints", true)
        set(v) = prefs.edit().putBoolean("show_symbol_hints", v).apply()

    var soundEnabled: Boolean
        get() = prefs.getBoolean("sound_enabled", false)
        set(v) = prefs.edit().putBoolean("sound_enabled", v).apply()

    var soundVolume: Int
        get() = prefs.getInt("sound_volume", 50)
        set(v) = prefs.edit().putInt("sound_volume", v.coerceIn(0, 100)).apply()

    var vibration: Boolean
        get() = prefs.getBoolean("vibration", true)
        set(v) = prefs.edit().putBoolean("vibration", v).apply()

    var vibrationStrengthMs: Int
        get() = prefs.getInt("vibration_strength_ms", 16)
        set(v) = prefs.edit().putInt("vibration_strength_ms", v.coerceIn(5, 60)).apply()

    var keyPopup: Boolean
        get() = prefs.getBoolean("key_popup", true)
        set(v) = prefs.edit().putBoolean("key_popup", v).apply()

    var longPressMs: Int
        get() = prefs.getInt("long_press_ms", 300)
        set(v) = prefs.edit().putInt("long_press_ms", v.coerceIn(180, 600)).apply()

    var themeMode: String
        get() = prefs.getString("theme_mode", "amoled") ?: "amoled"
        set(v) = prefs.edit().putString("theme_mode", v).apply()

    var accentColor: Int
        get() = prefs.getInt("accent_color", 0xFF7FD2CE.toInt())
        set(v) = prefs.edit().putInt("accent_color", v).apply()

    var bgColorOverride: Int
        get() = prefs.getInt("bg_color_override", 0)
        set(v) = prefs.edit().putInt("bg_color_override", v).apply()

    var bgColorEnd: Int
        get() = prefs.getInt("bg_color_end", 0)
        set(v) = prefs.edit().putInt("bg_color_end", v).apply()

    var customBgUri: String?
        get() = prefs.getString("custom_bg_uri", null)
        set(v) = prefs.edit().putString("custom_bg_uri", v).apply()

    var autoCapitalization: Boolean
        get() = prefs.getBoolean("auto_capitalization", false)
        set(v) = prefs.edit().putBoolean("auto_capitalization", v).apply()

    var wordSuggestions: Boolean
        get() = prefs.getBoolean("word_suggestions", true)
        set(v) = prefs.edit().putBoolean("word_suggestions", v).apply()

    var glideDelete: Boolean
        get() = prefs.getBoolean("glide_delete", true)
        set(v) = prefs.edit().putBoolean("glide_delete", v).apply()

    var glideCursor: Boolean
        get() = prefs.getBoolean("glide_cursor", true)
        set(v) = prefs.edit().putBoolean("glide_cursor", v).apply()

    var voiceTypingEnabled: Boolean
        get() = prefs.getBoolean("voice_typing_enabled", true)
        set(v) = prefs.edit().putBoolean("voice_typing_enabled", v).apply()

    var voiceLang: String
        get() = prefs.getString("voice_lang", "auto") ?: "auto"
        set(v) = prefs.edit().putString("voice_lang", v).apply()

    var ttsLang: String
        get() = prefs.getString("tts_lang", "auto") ?: "auto"
        set(v) = prefs.edit().putString("tts_lang", v).apply()

    var ttsVoiceName: String
        get() = prefs.getString("tts_voice_name", "") ?: ""
        set(v) = prefs.edit().putString("tts_voice_name", v).apply()

    var clipAutoSync5Min: Boolean
        get() = prefs.getBoolean("clip_auto_sync_5min", true)
        set(v) = prefs.edit().putBoolean("clip_auto_sync_5min", v).apply()

    var lastPushedHash: String?
        get() = prefs.getString("last_pushed_hash", null)
        set(v) = prefs.edit().putString("last_pushed_hash", v).apply()

    var toolbarOrder: String
        get() = prefs.getString("toolbar_order", "clipboard,settings,translate,editing,tts") ?: "clipboard,settings,translate,editing,tts"
        set(v) = prefs.edit().putString("toolbar_order", v).apply()

    var nextWordSuggestions: Boolean
        get() = prefs.getBoolean("next_word_suggestions", true)
        set(v) = prefs.edit().putBoolean("next_word_suggestions", v).apply()

    private var bigramCache: MutableMap<String, MutableMap<String, Int>>? = null

    private fun ensureBigrams(): MutableMap<String, MutableMap<String, Int>> {
        bigramCache?.let { return it }
        val map = mutableMapOf<String, MutableMap<String, Int>>()
        val raw = prefs.getString("word_bigrams_json", null)
        if (!raw.isNullOrBlank()) {
            try {
                val root = org.json.JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val prev = keys.next()
                    val inner = root.optJSONObject(prev) ?: continue
                    val cmap = mutableMapOf<String, Int>()
                    val ik = inner.keys()
                    while (ik.hasNext()) {
                        val nw = ik.next()
                        cmap[nw] = inner.optInt(nw, 1)
                    }
                    if (cmap.isNotEmpty()) map[prev] = cmap
                }
            } catch (_: Throwable) {}
        }
        bigramCache = map
        return map
    }

    fun recordBigram(prevWord: String, nextWord: String) {
        val prev = prevWord.trim().lowercase()
        val next = nextWord.trim().lowercase()
        if (prev.isEmpty() || next.isEmpty() || prev.length > 32 || next.length > 32) return
        val map = ensureBigrams()
        val inner = map.getOrPut(prev) { mutableMapOf() }
        inner[next] = (inner[next] ?: 0) + 1
        // Cap per-prevWord to top 8 and total keys to 400
        if (inner.size > 10) {
            val top = inner.entries.sortedByDescending { it.value }.take(8)
            inner.clear()
            top.forEach { inner[it.key] = it.value }
        }
        if (map.size > 400) {
            val firstKey = map.keys.firstOrNull()
            if (firstKey != null) map.remove(firstKey)
        }
        try {
            val root = org.json.JSONObject()
            for ((k, v) in map) {
                val ij = org.json.JSONObject()
                for ((nw, cnt) in v) ij.put(nw, cnt)
                root.put(k, ij)
            }
            prefs.edit().putString("word_bigrams_json", root.toString()).apply()
        } catch (_: Throwable) {}
    }

    fun getNextWordPredictions(prevWord: String, limit: Int = 3): List<String> {
        val prev = prevWord.trim().lowercase()
        if (prev.isEmpty()) return emptyList()
        val learned = ensureBigrams()[prev]?.entries?.sortedByDescending { it.value }?.map { it.key } ?: emptyList()
        if (learned.size >= limit) return learned.take(limit)
        val defaults = if (activeLanguage == "id") {
            mapOf(
                "saya" to listOf("sudah", "akan", "mau"),
                "aku" to listOf("mau", "sudah", "lagi"),
                "bisa" to listOf("tolong", "langsung", "di"),
                "yang" to listOf("sudah", "lebih", "paling"),
                "untuk" to listOf("membuat", "semua", "kamu"),
                "tidak" to listOf("bisa", "ada", "perlu"),
                "sudah" to listOf("bisa", "selesai", "bagus"),
                "tolong" to listOf("bantu", "buatkan", "cek"),
                "terima" to listOf("kasih", "untuk", "ya"),
                "mau" to listOf("tanya", "beli", "makan"),
                "ini" to listOf("sudah", "sangat", "juga"),
                "di" to listOf("sana", "sini", "atas")
            )
        } else {
            mapOf(
                "i" to listOf("am", "will", "have"),
                "you" to listOf("can", "are", "want"),
                "the" to listOf("best", "same", "next"),
                "to" to listOf("be", "do", "make"),
                "thank" to listOf("you", "so", "for"),
                "please" to listOf("check", "send", "let"),
                "this" to listOf("is", "will", "one"),
                "it" to listOf("is", "will", "looks"),
                "for" to listOf("the", "your", "this"),
                "in" to listOf("the", "my", "this")
            )
        }
        val fallback = defaults[prev] ?: if (activeLanguage == "id") listOf("dan", "yang", "di") else listOf("the", "and", "to")
        return (learned + fallback).distinct().take(limit)
    }
}
