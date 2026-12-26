package me.trion.whispertype.util

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import me.trion.whispertype.ime.KeyHaptics
import me.trion.whispertype.voice.ModelCatalog
import me.trion.whispertype.voice.LanguagePolicy

class Prefs(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    var haptic: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC, value).apply()

    /**
     * Keypress vibration strength, KeyHaptics.ORIGINAL..KeyHaptics.MAX. When none
     * is saved yet, it's decided once and saved: Medium on a new install, and the
     * original vibration for users updating from a version without the setting,
     * so their keyboard doesn't start vibrating differently.
     */
    var hapticLevel: Int
        get() {
            if (!prefs.contains(KEY_HAPTIC_LEVEL)) {
                val initial = KeyHaptics.initialLevel(isFreshInstall())
                prefs.edit().putInt(KEY_HAPTIC_LEVEL, initial).apply()
                return initial
            }
            return prefs.getInt(KEY_HAPTIC_LEVEL, KeyHaptics.DEFAULT_UPGRADE)
                .coerceIn(KeyHaptics.ORIGINAL, KeyHaptics.MAX)
        }
        set(value) = prefs.edit().putInt(KEY_HAPTIC_LEVEL, value).apply()

    /** True if the app was installed fresh and never updated since. */
    private fun isFreshInstall(): Boolean = try {
        @Suppress("DEPRECATION")
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        info.firstInstallTime == info.lastUpdateTime
    } catch (_: Exception) {
        false
    }

    /**
     * Clipboard history: [CLIPBOARD_OFF], [CLIPBOARD_DAYS] (kept for
     * [clipboardDays]) or [CLIPBOARD_FOREVER]. Defaults to keeping items until
     * cleared, as before this setting existed, so nobody's history disappears
     * after an update.
     */
    var clipboardHistory: String
        get() = prefs.getString(KEY_CLIPBOARD_HISTORY, CLIPBOARD_FOREVER)
            ?.takeIf { it in CLIPBOARD_OPTIONS } ?: CLIPBOARD_FOREVER
        set(value) = prefs.edit().putString(KEY_CLIPBOARD_HISTORY, value).apply()

    /** Days to keep clipboard items when [clipboardHistory] is [CLIPBOARD_DAYS]. */
    var clipboardDays: Int
        get() = prefs.getInt(KEY_CLIPBOARD_DAYS, DEFAULT_CLIPBOARD_DAYS)
            .coerceIn(MIN_CLIPBOARD_DAYS, MAX_CLIPBOARD_DAYS)
        set(value) = prefs.edit()
            .putInt(KEY_CLIPBOARD_DAYS, value.coerceIn(MIN_CLIPBOARD_DAYS, MAX_CLIPBOARD_DAYS))
            .apply()

    /** How long clipboard items are kept; null = until cleared, 0 = history off. */
    fun clipboardMaxAgeMs(): Long? =
        clipboardMaxAgeMs(clipboardHistory, clipboardDays)

    /** Show password-manager autofill chips (Android 11+ inline suggestions). */
    var autofillSuggestions: Boolean
        get() = prefs.getBoolean(KEY_AUTOFILL_SUGGESTIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOFILL_SUGGESTIONS, value).apply()

    var autoSpace: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SPACE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SPACE, value).apply()

    var incognito: Boolean
        get() = prefs.getBoolean(KEY_INCOGNITO, false)
        set(value) = prefs.edit().putBoolean(KEY_INCOGNITO, value).apply()

    var doubleSpacePeriod: Boolean
        get() = prefs.getBoolean(KEY_DOUBLE_SPACE_PERIOD, true)
        set(value) = prefs.edit().putBoolean(KEY_DOUBLE_SPACE_PERIOD, value).apply()

    var sentenceCaps: Boolean
        get() = prefs.getBoolean(KEY_SENTENCE_CAPS, true)
        set(value) = prefs.edit().putBoolean(KEY_SENTENCE_CAPS, value).apply()

    /** Swipe typing: slide across the letters to type a word. */
    var swipeTyping: Boolean
        get() = prefs.getBoolean(KEY_SWIPE_TYPING, true)
        set(value) = prefs.edit().putBoolean(KEY_SWIPE_TYPING, value).apply()

    /** Leave offensive words out of suggestions (unless the user has typed them). */
    var blockOffensive: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_OFFENSIVE, true)
        set(value) = prefs.edit().putBoolean(KEY_BLOCK_OFFENSIVE, value).apply()

    var enterNewLine: Boolean
        get() = prefs.getBoolean(KEY_ENTER_NEW_LINE, false)
        set(value) = prefs.edit().putBoolean(KEY_ENTER_NEW_LINE, value).apply()

    /** Keyboard colours: [THEME_SYSTEM], [THEME_LIGHT] or [THEME_DARK]. */
    var keyboardTheme: String
        get() = prefs.getString(KEY_KEYBOARD_THEME, THEME_SYSTEM)
            ?.takeIf { it in THEMES } ?: THEME_SYSTEM
        set(value) = prefs.edit().putString(KEY_KEYBOARD_THEME, value).apply()

    /** On wide screens, split the keys into two thumb halves (iPad-style). */
    var splitKeyboard: Boolean
        get() = prefs.getBoolean(KEY_SPLIT_KEYBOARD, false)
        set(value) = prefs.edit().putBoolean(KEY_SPLIT_KEYBOARD, value).apply()

    var activeModelId: String
        get() = prefs.getString(KEY_ACTIVE_MODEL_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ACTIVE_MODEL_ID, value).apply()

    var transcriptionLanguage: String
        get() = (prefs.getString(KEY_TRANSCRIPTION_LANGUAGE, ModelCatalog.AUTO_LANGUAGE)
            ?: ModelCatalog.AUTO_LANGUAGE).trim()
        set(value) = prefs.edit()
            .putString(KEY_TRANSCRIPTION_LANGUAGE, value.trim())
            .apply()

    fun languageFor(modelId: String, policy: LanguagePolicy): String {
        val key = "language:$modelId"
        val saved = prefs.getString(key, null)?.trim()
        val legacy = prefs.getString(KEY_TRANSCRIPTION_LANGUAGE, null)?.trim()
        return resolveLanguage(policy, saved, legacy)
    }

    fun setLanguageFor(modelId: String, code: String) {
        prefs.edit().putString("language:$modelId", code.trim()).apply()
    }

    fun emojiRecents(): List<String> {
        val raw = prefs.getString(KEY_EMOJI_RECENTS, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split('\u001f').filter { it.isNotEmpty() }
    }

    fun setEmojiRecents(items: List<String>) {
        prefs.edit().putString(KEY_EMOJI_RECENTS, items.joinToString("\u001f")).apply()
    }

    fun clearActiveModelId() {
        prefs.edit().remove(KEY_ACTIVE_MODEL_ID).apply()
    }

    /**
     * One-time migration from the old RTranslator pipeline: the obsolete
     * model_source key (download/import) is dropped if it still exists.
     * Idempotent, safe to call on every launch.
     */
    fun migrate() {
        if (prefs.contains(KEY_MODEL_SOURCE)) {
            prefs.edit().remove(KEY_MODEL_SOURCE).apply()
        }
    }

    companion object {
        const val KEY_HAPTIC = "haptic"
        const val KEY_SWIPE_TYPING = "swipe_typing"
        const val KEY_BLOCK_OFFENSIVE = "block_offensive"
        const val KEY_AUTO_SPACE = "auto_space"
        const val KEY_INCOGNITO = "incognito"
        const val KEY_DOUBLE_SPACE_PERIOD = "double_space_period"
        const val KEY_SENTENCE_CAPS = "sentence_caps"
        const val KEY_ENTER_NEW_LINE = "enter_new_line"
        const val KEY_ACTIVE_MODEL_ID = "active_model_id"
        const val KEY_TRANSCRIPTION_LANGUAGE = "transcription_language"
        const val KEY_EMOJI_RECENTS = "emoji_recents"
        const val KEY_HAPTIC_LEVEL = "haptic_level"
        const val KEY_CLIPBOARD_HISTORY = "clipboard_history"
        const val KEY_CLIPBOARD_DAYS = "clipboard_days"
        const val CLIPBOARD_OFF = "off"
        const val CLIPBOARD_DAYS = "days"
        const val CLIPBOARD_FOREVER = "forever"
        /** In the order the settings spinner shows them. */
        val CLIPBOARD_OPTIONS = listOf(CLIPBOARD_OFF, CLIPBOARD_DAYS, CLIPBOARD_FOREVER)
        const val DEFAULT_CLIPBOARD_DAYS = 7
        const val MIN_CLIPBOARD_DAYS = 1
        const val MAX_CLIPBOARD_DAYS = 365
        const val KEY_AUTOFILL_SUGGESTIONS = "autofill_suggestions"
        const val KEY_KEYBOARD_THEME = "keyboard_theme"
        const val KEY_SPLIT_KEYBOARD = "split_keyboard"

        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        val THEMES = listOf(THEME_SYSTEM, THEME_LIGHT, THEME_DARK)

        // Legacy key from the RTranslator pipeline; only referenced by migrate().
        private const val KEY_MODEL_SOURCE = "model_source"
    }
}

internal fun resolveLanguage(policy: LanguagePolicy, saved: String?, legacy: String?): String {
    if (policy !is LanguagePolicy.Selectable) return policy.effectiveLanguage("")
    if (saved != null && saved in policy.codes) return saved
    if (legacy != null && legacy in policy.codes) return legacy
    return policy.defaultCode
}

/** Clipboard retention as a max age; null = until cleared, 0 = history off. */
internal fun clipboardMaxAgeMs(history: String, days: Int): Long? = when (history) {
    Prefs.CLIPBOARD_OFF -> 0L
    Prefs.CLIPBOARD_DAYS ->
        days.coerceIn(Prefs.MIN_CLIPBOARD_DAYS, Prefs.MAX_CLIPBOARD_DAYS) * 24L * 3_600_000L
    else -> null
}
