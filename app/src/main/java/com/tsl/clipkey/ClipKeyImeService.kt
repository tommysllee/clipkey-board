package com.tsl.clipkey

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class ClipKeyImeService : InputMethodService(), TextToSpeech.OnInitListener {

    companion object {
        private const val MODE_ABC = 0
        private const val MODE_SYMBOLS_1 = 1
        private const val MODE_SYMBOLS_2 = 2
        private const val MODE_NUMPAD = 3
        private const val MODE_EXPRESSION = 4
        private const val MODE_CLIPBOARD = 5
        private const val MODE_QUICK_TOOLS = 6
        private const val MODE_EDITING = 7
        private const val MODE_THEME = 8
        private const val MODE_RESIZE = 9
        private const val MODE_TRANSLATE = 10
        private const val MODE_TTS = 11
        private const val MODE_STT = 12
        private const val MODE_CLIP_MENU = 13
        private const val MODE_CLIP_EDIT = 14
        private const val MODE_GIF_SEARCH = 15
        private const val MODE_TOOLBAR_EDIT = 16

        private const val EXPR_EMOJI = 0
        private const val EXPR_GIF = 1
        private const val EXPR_STICKER = 2
        private const val EXPR_KAOMOJI = 3

        private const val BASE_PANEL_HEIGHT_DP = 276
        private const val TOP_BAR_HEIGHT_DP = 46
        private const val TOP_BAR_DEBOUNCE_MS = 65L
    }

    private lateinit var prefs: PrefsManager
    private lateinit var syncManager: ClipboardSyncManager
    private lateinit var langModel: LanguageModelManager
    private var clipboardManager: ClipboardManager? = null
    private var vibrator: Vibrator? = null
    private var audioManager: AudioManager? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningStt = false
    private var sttStatusText = "Tekan mikrofon untuk mulai bicara"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val netExec = Executors.newSingleThreadExecutor()
    private val tenorExec = Executors.newFixedThreadPool(3)

    private var rootFrame: FrameLayout? = null
    private var floatingWrapper: LinearLayout? = null
    private var oneHandedRow: LinearLayout? = null
    private var oneHandedGutter: LinearLayout? = null
    private var keyboardCard: LinearLayout? = null
    private var topBarContainer: LinearLayout? = null
    private var bodyContainer: FrameLayout? = null

    private var currentMode = MODE_ABC
    private var previousKeyMode = MODE_ABC
    private var expressionTab = EXPR_EMOJI
    private var emojiCategory = 0
    private var gifCategory = "Nervous"
    private var gifSearchOpen = false
    private var gifSearchTextView: TextView? = null
    private var clipEditTextTv: TextView? = null
    private var clipEditTextScroll: ScrollView? = null
    private var clipEditShortcutTv: TextView? = null
    private var lastCompletedWord: String = ""
    private var lastPrev2Word: String = ""

    private fun isDuplicateShortcut(sc: String, excludeClipId: String = ""): Boolean {
        val norm = sc.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return false
        val inClips = cachedClips.any { it.id != excludeClipId && it.shortcut.trim().lowercase(Locale.ROOT) == norm }
        val inDict = cachedDict.any { it.shortcut.trim().lowercase(Locale.ROOT) == norm }
        return inClips || inDict
    }

    private fun tr(id: String, en: String): String = if (prefs.activeLanguage == "id") id else en
    private val gifSearchBuf = StringBuilder()
    private var gifActiveQuery = "Nervous"
    private var tenorLoading = false
    private var tenorResults: List<Pair<String, String>> = emptyList()
    private val tenorThumbCache = LruCache<String, Bitmap>(24)
    private val tenorQueryCache = mutableMapOf<String, List<Pair<String, String>>>()
    private var stickerPack = 0
    private var kaomojiCategory = 0

    private var shifted = false
    private var capsLock = false
    private var shiftHeldDown = false
    private var shiftUsedAsModifier = false
    private var selectModeActive = false
    private var lastShiftTapTime = 0L
    private var lastSpaceTapTime = 0L
    private var currentImeAction = EditorInfo.IME_ACTION_DONE
    private var rawImeOptions = 0
    private var currentInputType = InputType.TYPE_CLASS_TEXT
    private var supportsRichContent = false

    private var cachedClips: List<ClipboardItem> = emptyList()
    private var selectedClipForMenu: ClipboardItem? = null
    private var pendingDeleteClip: ClipboardItem? = null
    private var editingClipItem: ClipboardItem? = null
    private val clipEditTextBuf = StringBuilder()
    private val clipEditShortcutBuf = StringBuilder()
    private var clipEditTextCursor = 0
    private var clipEditShortcutCursor = 0
    private var clipEditPinned = false
    private var clipEditFocusShortcut = false
    private var cachedDict: List<DictEntry> = emptyList()
    private val undoStack = ArrayDeque<String>()
    private var lastTypedWord = ""
    private var activeWordBeforeLen = 0
    private var activeWordAfterLen = 0
    private var translateTargetLang = "en"
    private var translateTargetName = "English"
    private var translatePreview = ""
    private val recentEmojis = mutableListOf(
        "🙏", "⚠️", "⬆️", "💸", "👍", "😁", "😀", "😆",
        "🤣", "💪", "❤️", "😅", "🫡", "🧡", "☝️", "👯",
        "❗", "✅", "🤩", "🔍", "☕", "😘", "😍", "❌"
    )

    // In-place shift updating cache (eliminates rebuilding 40+ views on every capital letter!)
    private val abcKeyLabels = mutableListOf<Pair<String, TextView>>()
    private var shiftBtnLabel: TextView? = null
    private var shiftBtnFrame: FrameLayout? = null

    // Global active key state (fixes fast-typing accidental long-press & stuck pressed keys!)
    private var activeKeyView: View? = null
    private var activeKeyIsSpecial = false
    private var activeLpRunnable: Runnable? = null
    private var activeKeyDownTime = 0L

    private val commonWords = listOf(
        "yang", "dan", "di", "ke", "dari", "ini", "itu", "untuk", "dengan", "tidak",
        "yg", "dgn", "ada", "bisa", "juga", "saya", "aku", "akun", "kamu", "kita", "kami",
        "mereka", "sudah", "sdh", "akan", "lebih", "atau", "kalau", "jika", "karena",
        "tapi", "tetapi", "bahwa", "seperti", "harus", "bgt", "banget", "ya", "iya", "gak",
        "belum", "masih", "lagi", "cuma", "hanya", "semua", "setiap", "banyak", "sedikit",
        "baik", "bagus", "keren", "mantap", "siap", "oke", "ok", "terima", "kasih", "makasih",
        "tolong", "maaf", "selamat", "pagi", "siang", "sore", "malam", "hari", "besok", "nanti",
        "sekarang", "kemarin", "minggu", "bulan", "tahun", "waktu", "tempat", "rumah", "kantor", "kerja",
        "uang", "harga", "bayar", "beli", "jual", "kirim", "cek", "bantu", "tanya", "jawab",
        "buat", "bikin", "pakai", "lihat", "coba", "tahu", "mau", "perlu", "ingin", "suka",
        "jadi", "sampai", "sini", "situ", "sana", "atas", "bawah", "depan", "belakang", "dalam",
        "the", "and", "for", "that", "this", "with", "you", "not", "are", "from",
        "your", "have", "can", "will", "just", "more", "what", "when", "where", "which",
        "would", "about", "there", "their", "please", "thank", "thanks", "hello", "good", "great",
        "need", "want", "make", "work", "time", "today", "tomorrow", "yes", "sure", "okay",
        "help", "check", "send", "file", "link", "update", "version", "theme", "keyboard", "settings"
    )

    private val indonesianStopWords = setOf(
        "yang", "dan", "di", "ke", "dari", "ini", "itu", "untuk", "dengan", "tidak",
        "yg", "dgn", "ada", "bisa", "juga", "saya", "aku", "kamu", "kita", "kami",
        "sudah", "akan", "atau", "kalau", "jika", "karena", "tapi", "belum", "masih",
        "cuma", "hanya", "tolong", "terima", "kasih", "selamat", "bikin", "pakai", "jadi"
    )

    private var isRenderingPanel = false
    private var topBarPending = false
    private var lastTopBarUpdateAt = 0L

    private var previewPopup: PopupWindow? = null
    private var previewTextView: TextView? = null
    private var altPopup: PopupWindow? = null
    private var altGridLayout: LinearLayout? = null
    private var altCellViews: MutableList<TextView> = mutableListOf()
    private var altRowViews: MutableList<LinearLayout> = mutableListOf()
    private var activeAltChars: List<String> = emptyList()
    private var altCols = 5
    private var altRows = 1
    private var altDefaultIndex = 0
    private var altDefaultCol = 0
    private var altDefaultRow = 0
    private var selectedAltIndex = 0
    private var altStartX = 0f
    private var altStartY = 0f
    private var altAnchorCenterX = 0f
    private var altAnchorCenterY = 0f
    private var altPopupX = 0
    private var altPopupY = 0
    private var altPopupW = 0
    private var altPopupH = 0
    private var altCellWPx = 0
    private var altCellHPx = 0
    private var altPadPx = 0
    private var altGapPx = 0
    private var altZone = 1 // 0=left, 1=center, 2=right
    private var altRowSlots: List<List<Int>> = emptyList() // row -> list of cell indices (-1 = empty spacer)
    private var altDragUnlocked = false
    private var enterRepeatRunnable: Runnable? = null
    private val prefsChangeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "toolbar_order" || key == "active_language" || key == "keyboard_height_scale" || key == "keyboard_bottom_padding_dp") {
            mainHandler.post {
                try {
                    applyLayoutMode()
                    updateTopBarNow()
                    if (currentMode == MODE_QUICK_TOOLS || currentMode == MODE_TOOLBAR_EDIT) renderActivePanel()
                } catch (_: Throwable) {}
            }
        }
    }

    private var repeatDeleteRunnable: Runnable? = null
    @Volatile private var isBackspaceDown = false
    private var backspaceSessionId = 0
    private var activeBackspaceView: View? = null
    private val previewAutoHideRunnable = Runnable {
        try {
            if (altPopup?.isShowing != true) {
                safeDismissPopup(previewPopup)
            }
        } catch (_: Throwable) {}
    }
    private val topBarDebouncedRunnable = Runnable {
        topBarPending = false
        try { updateTopBarNow() } catch (_: Throwable) {}
    }

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        try {
            val clip = clipboardManager?.primaryClip ?: return@OnPrimaryClipChangedListener
            if (clip.itemCount > 0) {
                val txt = clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                if (txt.isNotBlank() && syncManager.isSignedIn()) {
                    syncManager.pushClip(txt)
                    val extracted = ClipboardEntityExtractor.extract(txt)
                    for (entity in extracted) {
                        syncManager.pushClip(entity.value, force = false, updateLastHash = false)
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    // Theme palette
    private var bgPanel = 0xFF000000.toInt()
    private var bgKey = 0xFF1D1F21.toInt()
    private var bgSpecialKey = 0xFF121315.toInt()
    private var bgTopBar = 0xFF000000.toInt()
    private var bgPill = 0xFF222427.toInt()
    private var textPrimary = Color.WHITE
    private var textSecondary = 0xFF9AA0A6.toInt()
    private var accentColor = 0xFF7FD2CE.toInt()
    private var actionKeyText = 0xFF101314.toInt()

    // Cached drawables to avoid GC churn & lag on every keystroke!
    private var cachedKeyInsetNormal: Drawable? = null
    private var cachedKeyInsetPressed: Drawable? = null
    private var cachedSpecialNormal: Drawable? = null
    private var cachedSpecialPressed: Drawable? = null
    private var cachedShiftActiveBg: Drawable? = null

    private val fontRegular: Typeface by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
    private val fontMedium: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        syncManager = ClipboardSyncManager(this)
        langModel = LanguageModelManager(this)
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipListener)
        try {
            getSharedPreferences("clipkey_prefs", Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsChangeListener)
        } catch (_: Throwable) {}
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        try { tts = TextToSpeech(this, this) } catch (_: Throwable) {}
        startSyncListeners()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            applyTtsSettings(null)
        }
    }

    private fun detectLanguageTag(text: String): String {
        val tokens = text.lowercase(Locale.ROOT).split(Regex("[^a-z]+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return "id-ID"
        val idHits = tokens.count { it in indonesianStopWords }
        return if (idHits > 0) "id-ID" else "en-US"
    }

    private fun applyTtsSettings(sampleText: String?) {
        try {
            val engine = tts ?: return
            val targetCode = if (prefs.ttsLang == "auto") {
                detectLanguageTag(sampleText.orEmpty())
            } else {
                prefs.ttsLang
            }
            val parts = targetCode.split("-", "_")
            val locale = if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(parts[0])
            engine.language = locale
            val targetName = prefs.ttsVoiceName
            if (targetName.isNotBlank() && prefs.ttsLang != "auto") {
                val match = engine.voices?.firstOrNull { it.name == targetName }
                if (match != null) engine.voice = match
            }
        } catch (_: Throwable) {}
    }

    private fun startSyncListeners() {
        try {
            if (syncManager.isSignedIn()) {
                syncManager.startListeningClips(
                    onUpdate = { list ->
                        cachedClips = list
                        if (currentMode == MODE_CLIPBOARD) mainHandler.post { renderActivePanel() }
                        else scheduleTopBarUpdate()
                    },
                    onError = {}
                )
                syncManager.startListeningDictionary { list ->
                    cachedDict = list
                    scheduleTopBarUpdate()
                }
                syncManager.startPeriodicSync {
                    syncManager.forceFetchClips { list ->
                        cachedClips = list
                        if (currentMode == MODE_CLIPBOARD) mainHandler.post { renderActivePanel() }
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
            getSharedPreferences("clipkey_prefs", Context.MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsChangeListener)
            langModel.forcePushIfDirty()
        langModel.stopListening()
        syncManager.stopListening()
            clearPendingCallbacks()
            safeDismissPopup(previewPopup)
            safeDismissPopup(altPopup)
            stopSttRecognizer()
            previewPopup = null
            altPopup = null
            tts?.stop()
            tts?.shutdown()
            netExec.shutdownNow()
            tenorExec.shutdownNow()
        } catch (_: Throwable) {}
    }

    private fun stopRepeatDelete() {
        isBackspaceDown = false
        backspaceSessionId++
        repeatDeleteRunnable?.let { mainHandler.removeCallbacks(it) }
        repeatDeleteRunnable = null
        activeBackspaceView?.let { v ->
            v.background = cachedSpecialNormal ?: keyBg(bgSpecialKey)
        }
        activeBackspaceView = null
    }

    private fun cancelActiveKey() {
        activeLpRunnable?.let { mainHandler.removeCallbacks(it) }
        activeLpRunnable = null
        activeKeyView?.let { v ->
            v.background = if (activeKeyIsSpecial) cachedSpecialNormal else newKeyInset(bgKey)
        }
        activeKeyView = null
        activeKeyDownTime = 0L
        mainHandler.removeCallbacks(previewAutoHideRunnable)
        safeDismissPopup(previewPopup)
        stopRepeatDelete()
    }

    private fun clearPendingCallbacks() {
        cancelActiveKey()
        shiftHeldDown = false
        shiftUsedAsModifier = false
        enterRepeatRunnable?.let { mainHandler.removeCallbacks(it); enterRepeatRunnable = null }
        mainHandler.removeCallbacks(topBarDebouncedRunnable)
        topBarPending = false
        safeDismissPopup(previewPopup)
        safeDismissPopup(altPopup)
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        try {
            clearPendingCallbacks()
        } catch (_: Throwable) {}
    }

    private fun resolveTheme() {
        val sysDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val mode = prefs.themeMode
        accentColor = 0xFF7FD2CE.toInt()
        val effectiveMode = when (mode) {
            "light" -> "light"
            "dark" -> "dark"
            "system", "auto" -> if (sysDark) "amoled" else "light"
            else -> "amoled"
        }
        when (effectiveMode) {
            "amoled" -> {
                bgPanel = 0xFF000000.toInt()
                bgTopBar = 0xFF000000.toInt()
                bgKey = 0xFF1D1F21.toInt()
                bgSpecialKey = 0xFF121315.toInt()
                bgPill = 0xFF222427.toInt()
                textPrimary = Color.WHITE
                textSecondary = 0xFF9AA0A6.toInt()
                actionKeyText = 0xFF101314.toInt()
            }
            "dark" -> {
                bgPanel = 0xFF1B1C1E.toInt()
                bgTopBar = 0xFF1B1C1E.toInt()
                bgKey = 0xFF333538.toInt()
                bgSpecialKey = 0xFF26282B.toInt()
                bgPill = 0xFF2C2E31.toInt()
                textPrimary = Color.WHITE
                textSecondary = 0xFF9AA0A6.toInt()
                actionKeyText = 0xFF101314.toInt()
            }
            else -> {
                bgPanel = 0xFFECEFF1.toInt()
                bgTopBar = 0xFFECEFF1.toInt()
                bgKey = Color.WHITE
                bgSpecialKey = 0xFFD8DEE3.toInt()
                bgPill = 0xFFDCE1E5.toInt()
                textPrimary = 0xFF1F2328.toInt()
                textSecondary = 0xFF5F6368.toInt()
                actionKeyText = 0xFF101314.toInt()
            }
        }
        // Rebuild cached drawables once per theme change
        cachedKeyInsetNormal = newKeyInset(bgKey)
        cachedKeyInsetPressed = newKeyInset(blendPressed(bgKey))
        cachedSpecialNormal = keyBg(bgSpecialKey)
        cachedSpecialPressed = keyBg(blendPressed(bgSpecialKey))
        cachedShiftActiveBg = keyBg(accentColor)
    }

    private fun newKeyInset(color: Int): Drawable =
        InsetDrawable(keyBg(color), dp(2), dp(3), dp(2), dp(3))

    private fun isColorLight(color: Int): Boolean {
        val r = Color.red(color) * 0.299
        val g = Color.green(color) * 0.587
        val b = Color.blue(color) * 0.114
        return (r + g + b) > 155.0
    }

    private val popupHeadroomDp = 160

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val wrapper = floatingWrapper ?: return
        val kbTop = wrapper.top
        if (kbTop > 0) {
            outInsets.contentTopInsets = kbTop
            outInsets.visibleTopInsets = kbTop
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
        }
    }

    override fun onCreateInputView(): View {
        resolveTheme()
        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundColor(Color.TRANSPARENT)
        }
        rootFrame = root

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        floatingWrapper = wrapper

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        keyboardCard = card

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(TOP_BAR_HEIGHT_DP))
            setPadding(dp(4), 0, dp(4), 0)
        }
        topBarContainer = topBar

        val body = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeightPx())
        }
        bodyContainer = body

        card.addView(topBar)
        card.addView(body)

        val ohRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        oneHandedRow = ohRow

        val ohGutter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        oneHandedGutter = ohGutter

        ohRow.addView(card)
        ohRow.addView(ohGutter)
        wrapper.addView(ohRow)
        root.addView(wrapper)

        applyLayoutMode()
        updateTopBarNow()
        renderActivePanel()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        try {
            resolveTheme()
            clearPendingCallbacks()
            safeDismissPopup(previewPopup)
            safeDismissPopup(altPopup)
            selectModeActive = false
            currentInputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT
            rawImeOptions = info?.imeOptions ?: 0
            val maskedAction = rawImeOptions and EditorInfo.IME_MASK_ACTION
            val explicitActionId = info?.actionId ?: 0
            val labelHint = info?.actionLabel?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            currentImeAction = when {
                explicitActionId == EditorInfo.IME_ACTION_SEARCH ||
                    explicitActionId == EditorInfo.IME_ACTION_SEND ||
                    explicitActionId == EditorInfo.IME_ACTION_GO ||
                    explicitActionId == EditorInfo.IME_ACTION_NEXT ||
                    explicitActionId == EditorInfo.IME_ACTION_DONE -> explicitActionId
                maskedAction != EditorInfo.IME_ACTION_UNSPECIFIED &&
                    maskedAction != EditorInfo.IME_ACTION_NONE -> maskedAction
                labelHint.contains("search") || labelHint.contains("cari") -> EditorInfo.IME_ACTION_SEARCH
                labelHint.contains("send") || labelHint.contains("kirim") -> EditorInfo.IME_ACTION_SEND
                labelHint.contains("next") || labelHint.contains("lanjut") -> EditorInfo.IME_ACTION_NEXT
                labelHint.contains("go") || labelHint.contains("buka") -> EditorInfo.IME_ACTION_GO
                labelHint.contains("done") || labelHint.contains("selesai") -> EditorInfo.IME_ACTION_DONE
                else -> EditorInfo.IME_ACTION_NONE
            }
            val mimes = info?.let { EditorInfoCompat.getContentMimeTypes(it) } ?: emptyArray()
            supportsRichContent = mimes.any { m ->
                m.equals("image/*", true) || m.equals("image/gif", true) ||
                    m.equals("image/png", true) || m.equals("image/webp", true)
            }
            val typeClass = currentInputType and InputType.TYPE_MASK_CLASS
            if (typeClass == InputType.TYPE_CLASS_NUMBER || typeClass == InputType.TYPE_CLASS_PHONE) {
                currentMode = MODE_NUMPAD
            } else {
                currentMode = MODE_ABC
                updateAutoCapitalization()
            }
            lastTypedWord = ""
            lastCompletedWord = ""
            lastPrev2Word = ""
            applyLayoutMode()
            updateTopBarNow()
            renderActivePanel()
            startSyncListeners()
        } catch (_: Throwable) {}
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (currentMode == MODE_GIF_SEARCH || currentMode == MODE_CLIP_EDIT || currentMode == MODE_EXPRESSION || currentMode == MODE_EDITING) return
        try {
            val ic = currentInputConnection ?: return
            if (newSelStart != newSelEnd) {
                lastTypedWord = ""
                activeWordBeforeLen = 0
                activeWordAfterLen = 0
                scheduleTopBarUpdate()
                return
            }
            val before = ic.getTextBeforeCursor(60, 0)?.toString().orEmpty()
            val after = ic.getTextAfterCursor(40, 0)?.toString().orEmpty()

            var bLen = 0
            for (i in before.length - 1 downTo 0) {
                if (isWordChar(before[i])) bLen++ else break
            }
            var aLen = 0
            for (i in 0 until after.length) {
                if (isWordChar(after[i])) aLen++ else break
            }

            val wordBefore = if (bLen > 0) before.substring(before.length - bLen) else ""
            val wordAfter = if (aLen > 0) after.substring(0, aLen) else ""
            val fullWord = wordBefore + wordAfter

            activeWordBeforeLen = bLen
            activeWordAfterLen = aLen
            lastTypedWord = fullWord

            // Derive previous context words for accurate next-word predictions
            val prefixText = if (bLen > 0) before.substring(0, before.length - bLen) else before
            val prevTokens = prefixText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (prevTokens.isNotEmpty()) {
                lastCompletedWord = prevTokens.last()
                lastPrev2Word = if (prevTokens.size >= 2) prevTokens[prevTokens.size - 2] else ""
            } else {
                lastCompletedWord = ""
                lastPrev2Word = ""
            }
            scheduleTopBarUpdate()
        } catch (_: Throwable) {}
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        clearPendingCallbacks()
        stopSttRecognizer()
        langModel.forcePushIfDirty()
        safeDismissPopup(previewPopup)
        safeDismissPopup(altPopup)
    }

    private fun panelHeightPx(): Int {
        if (currentMode == MODE_EXPRESSION) {
            val dm = resources.displayMetrics
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val ratio = if (isLandscape) 0.75f else 0.50f
            val h = (dm.heightPixels * ratio).toInt()
            return h.coerceAtLeast(dp(260))
        }
        val scale = prefs.keyboardHeightScale / 100f
        return (dp(BASE_PANEL_HEIGHT_DP) * scale).toInt().coerceIn(dp(205), dp(390))
    }

    private fun applyLayoutMode() {
        val card = keyboardCard ?: return
        val wrapper = floatingWrapper ?: return
        val body = bodyContainer ?: return
        val topBar = topBarContainer ?: return

        body.layoutParams = (body.layoutParams as LinearLayout.LayoutParams).apply {
            height = panelHeightPx()
        }
        topBar.layoutParams = (topBar.layoutParams as LinearLayout.LayoutParams).apply {
            height = if (currentMode == MODE_CLIP_EDIT) ViewGroup.LayoutParams.WRAP_CONTENT else dp(TOP_BAR_HEIGHT_DP)
        }
        topBar.setBackgroundColor(bgTopBar)

        card.background = if (prefs.floatingMode) {
            GradientDrawable().apply {
                setColor(bgPanel)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x33FFFFFF)
            }
        } else if (currentMode == MODE_RESIZE) {
            GradientDrawable().apply {
                setColor(bgPanel)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(2), accentColor)
            }
        } else {
            GradientDrawable().apply { setColor(bgPanel) }
        }

        val ohRow = oneHandedRow
        val ohGutter = oneHandedGutter
        val bottomOff = dp(prefs.keyboardBottomPaddingDp)
        when {
            prefs.floatingMode -> {
                ohGutter?.visibility = View.GONE
                wrapper.setBackgroundColor(Color.TRANSPARENT)
                wrapper.setPadding(0, 0, 0, 0)
                val w = (resources.displayMetrics.widthPixels * 0.90f).toInt()
                card.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                wrapper.layoutParams = FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                    setMargins(0, dp(popupHeadroomDp), 0, dp(8))
                }
                card.elevation = dp(10).toFloat()
            }
            prefs.oneHandedMode == 1 || prefs.oneHandedMode == 2 -> {
                val isLeft = prefs.oneHandedMode == 1
                val screenW = resources.displayMetrics.widthPixels
                val cardW = (screenW * 0.84f).toInt()
                val gutterW = (screenW - cardW).coerceAtLeast(dp(44))
                wrapper.setBackgroundColor(bgPanel)
                wrapper.setPadding(0, 0, 0, bottomOff)
                wrapper.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.BOTTOM
                    setMargins(0, dp(popupHeadroomDp), 0, 0)
                }
                card.layoutParams = LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (ohRow != null && ohGutter != null) {
                    ohRow.removeAllViews()
                    ohGutter.layoutParams = LinearLayout.LayoutParams(gutterW, ViewGroup.LayoutParams.MATCH_PARENT)
                    ohGutter.setBackgroundColor(bgPanel)
                    ohGutter.visibility = View.VISIBLE
                    buildOneHandedGutter(ohGutter, isLeft)
                    if (isLeft) {
                        ohRow.addView(card)
                        ohRow.addView(ohGutter)
                    } else {
                        ohRow.addView(ohGutter)
                        ohRow.addView(card)
                    }
                }
                card.elevation = 0f
            }
            else -> {
                ohGutter?.visibility = View.GONE
                wrapper.setBackgroundColor(bgPanel)
                wrapper.setPadding(0, 0, 0, bottomOff)
                card.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                wrapper.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.BOTTOM
                    setMargins(0, dp(popupHeadroomDp), 0, 0)
                }
                card.elevation = 0f
            }
        }
    }

    private fun buildOneHandedGutter(gutter: LinearLayout, isLeft: Boolean) {
        gutter.removeAllViews()
        gutter.gravity = Gravity.CENTER
        val btnBg = {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bgSpecialKey)
            }
        }
        // Explicit button to return straight back to normal full-width mode!
        val expandBtn = FrameLayout(this).apply {
            background = btnBg()
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(18) }
            addView(TextView(this@ClipKeyImeService).apply {
                text = "⤢"
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            setOnClickListener {
                haptic()
                prefs.oneHandedMode = 0
                applyLayoutMode()
                renderActivePanel()
            }
        }
        // Swap side button (Left <-> Right)
        val swapBtn = FrameLayout(this).apply {
            background = btnBg()
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            addView(TextView(this@ClipKeyImeService).apply {
                text = if (isLeft) "→" else "←"
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            setOnClickListener {
                haptic()
                prefs.oneHandedMode = if (isLeft) 2 else 1
                applyLayoutMode()
                renderActivePanel()
            }
        }
        gutter.addView(expandBtn)
        gutter.addView(swapBtn)
    }

    private fun scheduleTopBarUpdate() {
        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastTopBarUpdateAt
        if (elapsed >= TOP_BAR_DEBOUNCE_MS) {
            mainHandler.removeCallbacks(topBarDebouncedRunnable)
            topBarPending = false
            try { updateTopBarNow() } catch (_: Throwable) {}
        } else if (!topBarPending) {
            topBarPending = true
            mainHandler.postDelayed(topBarDebouncedRunnable, TOP_BAR_DEBOUNCE_MS - elapsed)
        }
    }

    private fun updateTopBarNow() {
        lastTopBarUpdateAt = SystemClock.uptimeMillis()
        val bar = topBarContainer ?: return
        bar.removeAllViews()
        bar.setBackgroundColor(bgTopBar)

        if (currentMode == MODE_EXPRESSION || currentMode == MODE_EDITING) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE

        if (currentMode == MODE_TRANSLATE) {
            buildInlineTranslateTopBar(bar)
            return
        }
        if (currentMode == MODE_GIF_SEARCH) {
            bar.layoutParams = (bar.layoutParams as LinearLayout.LayoutParams).apply { height = dp(TOP_BAR_HEIGHT_DP) }
            buildInlineGifSearchTopBar(bar)
            return
        }
        if (currentMode == MODE_CLIP_EDIT) {
            bar.layoutParams = (bar.layoutParams as LinearLayout.LayoutParams).apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
            buildInlineClipEditTopBar(bar)
            return
        }
        bar.layoutParams = (bar.layoutParams as LinearLayout.LayoutParams).apply { height = dp(TOP_BAR_HEIGHT_DP) }

        val inKeyMode = currentMode == MODE_ABC || currentMode == MODE_SYMBOLS_1 || currentMode == MODE_SYMBOLS_2 || currentMode == MODE_NUMPAD
        val word = lastTypedWord.trim().lowercase(Locale.ROOT)
        // STRICT EXACT shortcut match ONLY (no partial prefix suggestions!)
        val clipExact = if (inKeyMode && word.isNotEmpty() && prefs.showSuggestionStrip) {
            cachedClips.firstOrNull { it.shortcut.isNotBlank() && it.shortcut.trim().equals(word, ignoreCase = true) }
        } else null
        val dictExact = if (inKeyMode && word.isNotEmpty() && prefs.showSuggestionStrip && clipExact == null) {
            cachedDict.firstOrNull { it.shortcut.isNotBlank() && it.shortcut.trim().equals(word, ignoreCase = true) }
        } else null
        val wordMatches = if (inKeyMode && word.isNotEmpty() && prefs.showSuggestionStrip) {
            langModel.predictSmart(word, commonWords, 3)
        } else emptyList()
        val nextWordMatches = if (inKeyMode && word.isEmpty() && lastCompletedWord.isNotEmpty() && prefs.showSuggestionStrip && prefs.nextWordSuggestions) {
            langModel.predictNextWords(lastPrev2Word, lastCompletedWord, prefs.activeLanguage, 3)
        } else emptyList()

        bar.addView(makeToolbarButton(if (inKeyMode) "grid" else "close") {
            if (inKeyMode) switchMode(MODE_QUICK_TOOLS) else switchMode(previousKeyMode)
        })

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        if (inKeyMode && word.isNotEmpty() && prefs.showSuggestionStrip) {
            // Gboard-style 3-slot Suggestion Strip: single EXACT shortcut expansion strictly in the CENTER slot!
            val primaryShortcut: Pair<String, () -> Unit>? = when {
                clipExact != null -> {
                    val preview = clipExact.text.replace("\n", " ").trim().take(20)
                    ("▸ $preview" to { replaceLastWordWithClip(clipExact) })
                }
                dictExact != null -> {
                    ("▸ ${dictExact.phrase.take(20)}" to { replaceLastWordWith(dictExact.phrase) })
                }
                else -> null
            }

            val leftSlot: Pair<String, () -> Unit> = lastTypedWord to {
                val typed = lastTypedWord
                try {
                    val ic = currentInputConnection
                    if (ic != null) {
                        if (activeWordAfterLen > 0) {
                            ic.deleteSurroundingText(activeWordBeforeLen, activeWordAfterLen)
                            val afterNext = ic.getTextAfterCursor(1, 0)?.toString().orEmpty()
                            ic.commitText(if (afterNext == " ") typed else "$typed ", 1)
                        } else {
                            val afterNext = ic.getTextAfterCursor(1, 0)?.toString().orEmpty()
                            if (afterNext != " ") ic.commitText(" ", 1)
                        }
                    }
                } catch (_: Throwable) {}
                langModel.recordWord(lastPrev2Word, lastCompletedWord, typed)
                lastPrev2Word = lastCompletedWord
                lastCompletedWord = typed
                lastTypedWord = ""
                activeWordBeforeLen = 0
                activeWordAfterLen = 0
                scheduleTopBarUpdate()
            }
            val distinctMatches = wordMatches.filter { !it.equals(lastTypedWord, ignoreCase = true) }.distinctBy { it.lowercase(Locale.ROOT) }
            val centerSlot: Pair<String, () -> Unit> = primaryShortcut ?: run {
                val w = distinctMatches.getOrNull(0)
                if (w != null) {
                    val out = if (shifted || capsLock) w.replaceFirstChar { it.uppercase() } else w
                    out to { acceptWordSuggestion(out) }
                } else {
                    val cap = lastTypedWord.replaceFirstChar { it.uppercase() }
                    cap to { acceptWordSuggestion(cap) }
                }
            }
            val rightSlot: Pair<String, () -> Unit> = run {
                val w = if (primaryShortcut != null) distinctMatches.getOrNull(0) else distinctMatches.getOrNull(1)
                if (w != null) {
                    val out = if (shifted || capsLock) w.replaceFirstChar { it.uppercase() } else w
                    out to { acceptWordSuggestion(out) }
                } else if (primaryShortcut == null && distinctMatches.size == 1 && !centerSlot.first.equals(lastTypedWord.replaceFirstChar { it.uppercase() }, ignoreCase = true)) {
                    val cap = lastTypedWord.replaceFirstChar { it.uppercase() }
                    cap to { acceptWordSuggestion(cap) }
                } else {
                    val up = lastTypedWord.uppercase(Locale.ROOT)
                    up to { acceptWordSuggestion(up) }
                }
            }

            listOf(leftSlot, centerSlot, rightSlot).forEachIndexed { idx, (label, act) ->
                if (idx > 0) {
                    center.addView(View(this).apply {
                        setBackgroundColor(0x33FFFFFF)
                        layoutParams = LinearLayout.LayoutParams(dp(1), dp(20))
                    })
                }
                val isCenter = idx == 1
                val isShortcut = label.startsWith("▸ ")
                center.addView(TextView(this).apply {
                    text = label
                    typeface = if (isCenter) fontMedium else fontRegular
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isShortcut) 14f else 15f)
                    setTextColor(if (isShortcut) accentColor else textPrimary)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(4), 0, dp(4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    setOnClickListener { try { haptic(); act() } catch (_: Throwable) {} }
                })
            }
        } else if (nextWordMatches.isNotEmpty()) {
            // Real Next-Word Suggestions strip after space or word selection!
            nextWordMatches.forEachIndexed { idx, nw ->
                if (idx > 0) {
                    center.addView(View(this).apply {
                        setBackgroundColor(0x33FFFFFF)
                        layoutParams = LinearLayout.LayoutParams(dp(1), dp(20))
                    })
                }
                val out = if (shifted || capsLock) nw.replaceFirstChar { it.uppercase() } else nw
                center.addView(TextView(this).apply {
                    text = out
                    typeface = if (idx == 1) fontMedium else fontRegular
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(textPrimary)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(4), 0, dp(4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    setOnClickListener {
                        try {
                            haptic()
                            val ic = currentInputConnection ?: return@setOnClickListener
                            val beforeChar = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
                            val afterChar = ic.getTextAfterCursor(1, 0)?.toString().orEmpty()
                            val lead = if (beforeChar.isNotEmpty() && !beforeChar[0].isWhitespace()) " " else ""
                            val trail = if (afterChar == " ") "" else " "
                            ic.commitText("$lead$out$trail", 1)
                            langModel.recordWord(lastPrev2Word, lastCompletedWord, out)
                            lastPrev2Word = lastCompletedWord
                            lastCompletedWord = out
                            lastTypedWord = ""
                            scheduleTopBarUpdate()
                        } catch (_: Throwable) {}
                    }
                })
            }
        } else {
            val order = prefs.toolbarOrder.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val tools = order.ifEmpty { listOf("clipboard", "settings", "translate", "editing", "tts") }.take(5)
            tools.forEach { name ->
                val btn = makeToolbarButton(name) { handleToolAction(name) }
                btn.layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
                center.addView(btn)
            }
        }
        bar.addView(center)

        if (prefs.floatingMode) {
            bar.addView(makeToolbarButton("dock") {
                prefs.floatingMode = false
                applyLayoutMode()
                updateTopBarNow()
            })
        } else if (prefs.voiceTypingEnabled) {
            bar.addView(makeToolbarButton("mic") { openVoiceTypingWithPermission() })
        }
    }

    private fun makeToolbarButton(iconName: String, onClick: () -> Unit): FrameLayout {
        val mappedIcon = if (iconName == "close") "back" else iconName
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            isClickable = true
            isFocusable = true
            addView(MonoIconView(this@ClipKeyImeService, mappedIcon, textPrimary).apply {
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
            })
            setOnClickListener { try { haptic(); onClick() } catch (_: Throwable) {} }
        }
    }

    private fun handleToolAction(name: String) {
        when (name) {
            "clipboard" -> switchMode(MODE_CLIPBOARD)
            "settings" -> openSettingsActivity()
            "editing" -> switchMode(MODE_EDITING)
            "translate" -> switchMode(MODE_TRANSLATE)
            "theme" -> switchMode(MODE_THEME)
            "undo" -> performUndo()
            "autofill" -> openAutofillSettings()
            "tts" -> switchMode(MODE_TTS)
            "share" -> shareClipKey()
            "onehanded" -> {
                prefs.floatingMode = false
                prefs.oneHandedMode = (prefs.oneHandedMode + 1) % 3
                applyLayoutMode()
                renderActivePanel()
            }
            "floating" -> {
                prefs.floatingMode = !prefs.floatingMode
                if (prefs.floatingMode) prefs.oneHandedMode = 0
                applyLayoutMode()
                updateTopBarNow()
                renderActivePanel()
            }
            "resize" -> {
                switchMode(MODE_RESIZE)
                applyLayoutMode()
            }
            "emoji" -> openExpression(EXPR_EMOJI)
            "gif" -> {
                if (!supportsRichContent) {
                    Toast.makeText(this, "This app does not support GIFs here", Toast.LENGTH_SHORT).show()
                } else openExpression(EXPR_GIF)
            }
            "sticker" -> {
                if (!supportsRichContent) {
                    Toast.makeText(this, "This app does not support stickers here", Toast.LENGTH_SHORT).show()
                } else openExpression(EXPR_STICKER)
            }
            "mic" -> openVoiceTypingWithPermission()
        }
    }

    private fun shareClipKey() {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "ClipKey Keyboard — Gboard-style dengan unlimited clipboard sync & shortcuts!")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(intent, "Share ClipKey").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {}
    }

    private fun openExpression(tab: Int) {
        if (currentMode != MODE_EXPRESSION) {
            previousKeyMode = if (currentMode in listOf(MODE_ABC, MODE_SYMBOLS_1, MODE_SYMBOLS_2, MODE_NUMPAD)) currentMode else MODE_ABC
        }
        expressionTab = tab.coerceIn(0, 3)
        currentMode = MODE_EXPRESSION
        updateTopBarNow()
        renderActivePanel()
    }

    private fun switchMode(mode: Int) {
        try {
            clearPendingCallbacks()
            if (mode != MODE_STT) stopSttRecognizer()
            safeDismissPopup(previewPopup)
            safeDismissPopup(altPopup)
            if (currentMode in listOf(MODE_ABC, MODE_SYMBOLS_1, MODE_SYMBOLS_2, MODE_NUMPAD) &&
                mode !in listOf(MODE_ABC, MODE_SYMBOLS_1, MODE_SYMBOLS_2, MODE_NUMPAD, MODE_GIF_SEARCH, MODE_CLIP_EDIT)
            ) {
                previousKeyMode = currentMode
            }
            gifSearchOpen = (mode == MODE_GIF_SEARCH)
            currentMode = mode
            applyLayoutMode()
            updateTopBarNow()
            renderActivePanel()
        } catch (_: Throwable) {}
    }

    private fun renderActivePanel() {
        if (isRenderingPanel) return
        val body = bodyContainer ?: return
        isRenderingPanel = true
        try {
            body.removeAllViews()
            abcKeyLabels.clear()
            shiftBtnLabel = null
            shiftBtnFrame = null
            body.layoutParams = (body.layoutParams as LinearLayout.LayoutParams).apply { height = panelHeightPx() }
            when (currentMode) {
                MODE_ABC -> renderAbcPanel(body)
                MODE_SYMBOLS_1 -> renderSymbolsPanel(body, page2 = false)
                MODE_SYMBOLS_2 -> renderSymbolsPanel(body, page2 = true)
                MODE_NUMPAD -> renderNumpadPanel(body)
                MODE_EXPRESSION -> renderExpressionPanel(body)
                MODE_CLIPBOARD -> renderClipboardPanel(body)
                MODE_QUICK_TOOLS -> renderQuickToolsPanel(body)
                MODE_EDITING -> renderEditingPanel(body)
                MODE_THEME -> renderThemePanel(body)
                MODE_RESIZE -> renderResizePanel(body)
                MODE_TRANSLATE -> renderAbcPanel(body)
                MODE_TTS -> renderTtsPanel(body)
                MODE_STT -> renderSttPanel(body)
                MODE_CLIP_MENU -> renderClipMenuPanel(body)
                MODE_CLIP_EDIT -> renderAbcPanel(body)
                MODE_GIF_SEARCH -> renderAbcPanel(body)
                MODE_TOOLBAR_EDIT -> renderToolbarEditPanel(body)
                else -> renderAbcPanel(body)
            }
        } catch (_: Throwable) {
        } finally {
            isRenderingPanel = false
        }
    }

    private fun isUpperActive(): Boolean = shifted || capsLock || shiftHeldDown

    private fun cycleSelectedTextCase(): Boolean {
        return try {
            val ic = currentInputConnection ?: return false
            val sel = ic.getSelectedText(0)?.toString() ?: return false
            if (sel.isEmpty() || !sel.any { it.isLetter() }) return false
            val lower = sel.lowercase(Locale.ROOT)
            val title = lower.split(" ").joinToString(" ") { w ->
                w.replaceFirstChar { ch -> ch.uppercase(Locale.ROOT) }
            }
            val upper = sel.uppercase(Locale.ROOT)
            val next = when {
                sel == lower && title != lower -> title
                sel == title && upper != title -> upper
                sel != upper && upper != sel -> upper
                else -> lower
            }
            if (next == sel) return false
            val ext = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
            val selStart = if (ext != null && ext.selectionStart >= 0 && ext.selectionEnd >= 0) {
                minOf(ext.selectionStart, ext.selectionEnd)
            } else -1
            ic.beginBatchEdit()
            ic.commitText(next, 1)
            if (selStart >= 0) {
                ic.setSelection(selStart, selStart + next.length)
            }
            ic.endBatchEdit()
            true
        } catch (_: Throwable) { false }
    }

    // Ultra-fast in-place Shift/CapsLock update (0 allocations, 0 View rebuilds!)
    private fun refreshShiftVisuals() {
        val upper = isUpperActive()
        for ((base, tv) in abcKeyLabels) {
            tv.text = if (upper) base.uppercase(Locale.ROOT) else base
        }
        shiftBtnLabel?.apply {
            text = if (capsLock) "⇪" else if (shifted || shiftHeldDown) "⬆" else "⇧"
            setTextColor(if (upper) actionKeyText else textPrimary)
        }
        shiftBtnFrame?.background = if (upper) cachedShiftActiveBg else cachedSpecialNormal
    }

    private fun showNumberRowNow(): Boolean {
        if (prefs.showNumberRow) return true
        val isPassword = (currentInputType and InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0 ||
            (currentInputType and InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) != 0 ||
            (currentInputType and InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) != 0
        return prefs.showNumberRowForPasswords && isPassword
    }

    // Exact Gboard fractions from user's video (1000834338.mp4)
    private fun numberAltMap(): Map<String, List<String>> = mapOf(
        "1" to listOf("¹", "₁", "½", "⅓", "¼", "⅕", "⅙", "⅐", "⅛", "⅑", "⅒", "1"),
        "2" to listOf("²", "₂", "⅔", "⅖", "2"),
        "3" to listOf("³", "₃", "¾", "⅗", "⅜", "3"),
        "4" to listOf("⁴", "₄", "⅘", "4"),
        "5" to listOf("⁵", "₅", "⅚", "⅝", "5"),
        "6" to listOf("⁶", "₆", "6"),
        "7" to listOf("⁷", "₇", "⅞", "7"),
        "8" to listOf("⁸", "₈", "8"),
        "9" to listOf("⁹", "₉", "9"),
        "0" to listOf("⁰", "₀", "∅", "°", "ⁿ", "0")
    )

    private fun renderAbcPanel(container: FrameLayout) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(3), dp(3), dp(3), dp(4))
        }

        val numAlts = numberAltMap()
        if (showNumberRowNow()) {
            val numRow = makeRow(0.92f)
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").forEach { n ->
                numRow.addView(makeKeyButton(n, null, numAlts[n].orEmpty(), 1f, isNumber = true) { commitKey(n) })
            }
            col.addView(numRow)
        }

        val row1 = makeRow(1f)
        val numRowVisible = showNumberRowNow()
        val r1Hints = if (numRowVisible) {
            mapOf("q" to "%", "w" to "\\", "e" to "|", "r" to "=", "t" to "[", "y" to "]", "u" to "<", "i" to ">", "o" to "{", "p" to "}")
        } else {
            mapOf("q" to "1", "w" to "2", "e" to "3", "r" to "4", "t" to "5", "y" to "6", "u" to "7", "i" to "8", "o" to "9", "p" to "0")
        }
        val r1Alts = mapOf(
            "q" to listOf("%"),
            "w" to listOf("\\"),
            "e" to listOf("|", "è", "é", "ê", "ë", "ē", "ė", "ę"),
            "r" to listOf("=", "∞", "≠", "≈", "╔", "╗", "╚", "╝", "═", "║", "╠", "╣", "╦", "╩", "╬"),
            "t" to listOf("["),
            "y" to listOf("]"),
            "u" to listOf("<", "ù", "ú", "û", "ü", "ū"),
            "i" to listOf(">", "ì", "í", "î", "ï", "ī", "į"),
            "o" to listOf("{", "ò", "ó", "ô", "õ", "ö", "ō", "ø", "œ"),
            "p" to listOf("}")
        )
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").forEach { k ->
            val shown = if (isUpperActive()) k.uppercase(Locale.ROOT) else k
            val alts = if (numRowVisible) r1Alts[k].orEmpty() else listOf(r1Hints[k].orEmpty()) + r1Alts[k].orEmpty()
            row1.addView(makeKeyButton(shown, if (prefs.showSymbolHints) r1Hints[k] else null, alts, 1f, trackAbcBase = k) {
                val out = if (isUpperActive()) k.uppercase(Locale.ROOT) else k
                commitKey(out)
                if (shiftHeldDown) { shiftUsedAsModifier = true }
                else if (shifted && !capsLock) { shifted = false; refreshShiftVisuals() }
            })
        }
        col.addView(row1)

        val row2 = makeRow(1f).apply { setPadding(dp(16), 0, dp(16), 0) }
        val r2Hints = mapOf("a" to "@", "s" to "#", "d" to "$", "f" to "_", "g" to "&", "h" to "-", "j" to "+", "k" to "(", "l" to ")")
        val r2Alts = mapOf(
            "a" to listOf("@", "à", "á", "â", "ã", "ä", "å", "æ", "ā"),
            "s" to listOf("#", "ß", "ś", "š"),
            "d" to listOf("$", "Rp", "€", "£", "¥"),
            "f" to listOf("_"),
            "g" to listOf("&"),
            "h" to listOf("-", "–", "—"),
            "j" to listOf("+"),
            "k" to listOf("("),
            "l" to listOf(")")
        )
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").forEach { k ->
            val shown = if (isUpperActive()) k.uppercase(Locale.ROOT) else k
            row2.addView(makeKeyButton(shown, if (prefs.showSymbolHints) r2Hints[k] else null, r2Alts[k].orEmpty(), 1f, trackAbcBase = k) {
                val out = if (isUpperActive()) k.uppercase(Locale.ROOT) else k
                commitKey(out)
                if (shiftHeldDown) { shiftUsedAsModifier = true }
                else if (shifted && !capsLock) { shifted = false; refreshShiftVisuals() }
            })
        }
        col.addView(row2)

        val row3 = makeRow(1f)
        val shiftFrame = makeSpecialIconButton(
            textLabel = if (capsLock) "⇪" else if (isUpperActive()) "⬆" else "⇧",
            weight = 1.45f,
            bgColor = if (isUpperActive()) accentColor else bgSpecialKey,
            fgColor = if (isUpperActive()) actionKeyText else textPrimary
        ) {}
        shiftFrame.setOnTouchListener { _, event ->
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        stopRepeatDelete()
                        mainHandler.removeCallbacks(previewAutoHideRunnable)
                        safeDismissPopup(previewPopup)
                        shiftHeldDown = true
                        shiftUsedAsModifier = false
                        haptic()
                        playKeySound()
                        refreshShiftVisuals()
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val usedAsMod = shiftUsedAsModifier
                        shiftHeldDown = false
                        shiftUsedAsModifier = false
                        if (usedAsMod) {
                            // Released after holding Shift + tapping letter(s)
                            if (!capsLock) shifted = false
                            refreshShiftVisuals()
                        } else if (!cycleSelectedTextCase()) {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastShiftTapTime < 350L) { capsLock = !capsLock; shifted = capsLock }
                            else if (capsLock) { capsLock = false; shifted = false }
                            else { shifted = !shifted }
                            lastShiftTapTime = now
                            refreshShiftVisuals()
                        } else {
                            refreshShiftVisuals()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        shiftHeldDown = false
                        shiftUsedAsModifier = false
                        refreshShiftVisuals()
                        true
                    }
                    else -> false
                }
            } catch (_: Throwable) { false }
        }
        shiftBtnFrame = shiftFrame
        shiftBtnLabel = shiftFrame.getChildAt(0) as? TextView
        row3.addView(shiftFrame)

        val r3Hints = mapOf("z" to "*", "x" to "\"", "c" to "'", "v" to ":", "b" to ";", "n" to "!", "m" to "?")
        val r3Alts = mapOf(
            "z" to listOf("*"),
            "x" to listOf("\""),
            "c" to listOf("'", "ç"),
            "v" to listOf(":"),
            "b" to listOf(";"),
            "n" to listOf("!", "ñ", "ń"),
            "m" to listOf("?")
        )
        listOf("z", "x", "c", "v", "b", "n", "m").forEach { k ->
            val shown = if (isUpperActive()) k.uppercase(Locale.ROOT) else k
            row3.addView(makeKeyButton(shown, if (prefs.showSymbolHints) r3Hints[k] else null, r3Alts[k].orEmpty(), 1f, trackAbcBase = k) {
                val out = if (isUpperActive()) k.uppercase(Locale.ROOT) else k
                commitKey(out)
                if (shiftHeldDown) { shiftUsedAsModifier = true }
                else if (shifted && !capsLock) { shifted = false; refreshShiftVisuals() }
            })
        }
        row3.addView(makeBackspaceKey(1.45f))
        col.addView(row3)

        col.addView(makeBottomRow("?123", showEmojiOnComma = true, page2 = false) { switchMode(MODE_SYMBOLS_1) })
        container.addView(col)
    }

    private fun renderSymbolsPanel(container: FrameLayout, page2: Boolean) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(3), dp(3), dp(3), dp(4))
        }
        val rows = if (!page2) listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/"),
            listOf("*", "\"", "'", ":", ";", "!", "?")
        ) else listOf(
            listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ"),
            listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\"),
            listOf("%", "©", "®", "™", "✓", "[", "]")
        )
        val numAlts = numberAltMap()
        val altsMap = numAlts + mapOf(
            // User's exact request: "=" long-press includes ∞, ≠, ≈ AND double-line box-drawing chars!
            "=" to listOf("∞", "≠", "≈", "╔", "╗", "╚", "╝", "═", "║", "╠", "╣", "╦", "╩", "╬"),
            "$" to listOf("₹", "¥", "€", "¢", "£", "₱", "Rp"),
            "&" to listOf("§"),
            "#" to listOf("№"),
            "-" to listOf("–", "—", "·", "−", "±"),
            "'" to listOf("‘", "’", "‚", "‹", "›"),
            "{" to listOf("("),
            "}" to listOf(")"),
            "[" to listOf("<", "≤", "«", "‹"),
            "]" to listOf(">", "≥", "»", "›"),
            "(" to listOf("[", "<", "{"),
            ")" to listOf("]", ">", "}"),
            "*" to listOf("†", "‡", "★", "☆"),
            "\"" to listOf("«", "»", "„", "“", "”"),
            ":" to listOf("…"),
            "!" to listOf("¡"),
            "?" to listOf("¿"),
            "|" to listOf("¦", "│", "├", "┤", "┬", "┴", "┼", "┌", "┐", "└", "┘", "─"),
            "•" to listOf("♪", "♠", "♥", "♦", "♣"),
            "π" to listOf("Ω", "Π", "μ"),
            "§" to listOf("¶"),
            "^" to listOf("←", "↑", "↓", "→"),
            "°" to listOf("′", "″"),
            "<" to listOf("≤", "«", "‹", "<"),
            ">" to listOf("≥", "»", "›", ">"),
            "%" to listOf("‰")
        )
        rows.forEachIndexed { idx, keys ->
            val r = makeRow(if (idx == 0) 0.96f else 1f)
            if (idx == 2) {
                r.addView(makeSpecialIconButton(if (!page2) "=\\<" else "?123", 1.45f, bgSpecialKey, textPrimary, 15f) {
                    switchMode(if (!page2) MODE_SYMBOLS_2 else MODE_SYMBOLS_1)
                })
            }
            keys.forEach { sym ->
                r.addView(makeKeyButton(sym, null, altsMap[sym].orEmpty(), 1f, isNumber = (!page2 && idx == 0)) {
                    commitKey(sym)
                    if (prefs.autoSpacePunct && sym in listOf(",", ".", "!", "?", ";", ":")) commitKey(" ")
                })
            }
            if (idx == 2) r.addView(makeBackspaceKey(1.45f))
            col.addView(r)
        }
        col.addView(makeBottomRow("ABC", showEmojiOnComma = false, page2 = page2) { switchMode(MODE_ABC) })
        container.addView(col)
    }

    // Strictly aligned 10-unit Gboard Numpad: every 4-corner gap forms a clean "+" intersection!
    private fun renderNumpadPanel(container: FrameLayout) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(2), dp(2), dp(2), dp(3))
        }
        fun numRow(): LinearLayout = makeRow(1f).apply {
            weightSum = 10f
        }
        // Uniform outer margins (dp(2), dp(2)) on every tile so vertical/horizontal gaps align into exact "+"
        fun addNumTile(row: LinearLayout, view: View, w: Float, isSpecialInset: Boolean = false) {
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w)
            view.layoutParams = lp
            if (isSpecialInset) {
                val bg = view.background
                if (bg != null && bg !is InsetDrawable) {
                    view.background = InsetDrawable(bg, dp(2), dp(3), dp(2), dp(3))
                }
            }
            row.addView(view)
        }
        val numRowDefs = listOf(
            listOf("+" to 1.6f, "1" to 2.2f, "2" to 2.2f, "3" to 2.2f, "%" to 1.8f),
            listOf("-" to 1.6f, "4" to 2.2f, "5" to 2.2f, "6" to 2.2f, "␣" to 1.8f),
            listOf("*" to 1.6f, "7" to 2.2f, "8" to 2.2f, "9" to 2.2f, "BS" to 1.8f)
        )
        numRowDefs.forEach { items ->
            val r = numRow()
            items.forEach { (lbl, w) ->
                when (lbl) {
                    "BS" -> addNumTile(r, makeBackspaceKey(w), w, true)
                    "␣" -> addNumTile(r, makeSpecialIconButton("␣", w, bgSpecialKey, textPrimary, 16f) { commitKey(" ") }, w, true)
                    else -> {
                        val isNum = lbl.length == 1 && lbl[0].isDigit()
                        addNumTile(r, makeKeyButton(lbl, null, emptyList(), w, isNumber = isNum) { commitKey(lbl) }, w)
                    }
                }
            }
            col.addView(r)
        }
        // Row 4 edges: 0 | 1.6 | 2.7 | 3.8 | 6.0 | 7.1 | 8.2 | 10.0  (matches rows 1-3 at 1.6, 3.8, 6.0, 8.2!)
        val bottom = numRow()
        addNumTile(bottom, makeSpecialIconButton("ABC", 1.6f, bgSpecialKey, textPrimary, 13.5f) { switchMode(MODE_ABC) }, 1.6f, true)
        addNumTile(bottom, makeKeyButton(",", null, emptyList(), 1.1f) { commitKey(",") }, 1.1f)
        addNumTile(bottom, makeSpecialIconButton("!?#", 1.1f, bgSpecialKey, textPrimary, 12.5f) { switchMode(MODE_SYMBOLS_1) }, 1.1f, true)
        addNumTile(bottom, makeKeyButton("0", null, emptyList(), 2.2f, isNumber = true) { commitKey("0") }, 2.2f)
        addNumTile(bottom, makeKeyButton("=", null, listOf("∞", "≠", "≈", "╔", "╗", "╚", "╝", "═", "║", "╠", "╣", "╦", "╩", "╬"), 1.1f) { commitKey("=") }, 1.1f)
        addNumTile(bottom, makeKeyButton(".", null, emptyList(), 1.1f) { commitKey(".") }, 1.1f)
        addNumTile(bottom, makeActionKey(1.8f), 1.8f, true)
        col.addView(bottom)
        container.addView(col)
    }

    private fun makeBottomRow(leftLabel: String, showEmojiOnComma: Boolean, page2: Boolean, onLeft: () -> Unit): LinearLayout {
        val row = makeRow(1.06f)
        row.addView(makeModeKeyWithTabHint(leftLabel, 1.45f, onLeft))
        if (page2) {
            row.addView(makeKeyButton("<", null, listOf("«", "‹", "≤", "<"), 0.95f) { commitKey("<") })
        } else if (prefs.showCommaKey) {
            val commaAlts = listOf("EMOJI", "SETTINGS", "&", "%", "+", "\"", "-", ":", "'", "@", ";", "/", "(", ")", "#", "!", ",", "?")
            row.addView(makeKeyButton(",", if (showEmojiOnComma) "☺" else null, commaAlts, 0.95f) { commitKey(",") })
        }
        if (leftLabel == "ABC") {
            row.addView(makeSpecialIconButton("12\n34", 0.95f, bgSpecialKey, textPrimary, 11f) { switchMode(MODE_NUMPAD) })
        } else if (prefs.showEmojiKey) {
            row.addView(makeMonoIconKey("emoji", 0.95f, bgSpecialKey, textPrimary, 24) { openExpression(EXPR_EMOJI) })
        } else if (prefs.showLanguageSwitchKey) {
            row.addView(makeMonoIconKey("globe", 0.95f, bgSpecialKey, textPrimary, 24) { toggleLanguage() })
        }
        row.addView(makeSpaceKey(3.7f))
        if (page2) {
            row.addView(makeKeyButton(">", null, listOf("»", "›", "≥", ">"), 0.95f) { commitKey(">") })
        } else if (prefs.showPeriodKey) {
            row.addView(makeKeyButton(".", null, listOf(".", "…", ",", "?", "!", "'", "\"", "-", "@", "/", ":"), 0.95f) { commitKey(".") })
        }
        row.addView(makeActionKey(1.5f))
        return row
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeModeKeyWithTabHint(label: String, weight: Float, onTap: () -> Unit): FrameLayout {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
            background = keyBg(bgSpecialKey)
        }
        frame.addView(TextView(this).apply {
            text = label
            typeface = fontMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })
        frame.addView(TextView(this).apply {
            text = "Tab"
            typeface = fontRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setTextColor(textSecondary)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(3), dp(5), 0)
            }
        })
        var lpTriggered = false
        val lpRunnable = Runnable {
            lpTriggered = true
            haptic()
            try { sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB) } catch (_: Throwable) {}
        }
        frame.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lpTriggered = false
                    v.background = keyBg(blendPressed(bgSpecialKey))
                    haptic()
                    playKeySound()
                    mainHandler.postDelayed(lpRunnable, prefs.longPressMs.toLong())
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(lpRunnable)
                    v.background = keyBg(bgSpecialKey)
                    if (!lpTriggered) onTap()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(lpRunnable)
                    v.background = keyBg(bgSpecialKey)
                    true
                }
                else -> false
            }
        }
        return frame
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeRow(weight: Float): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight)
            setOnTouchListener { v, event ->
                try {
                    if (event.actionMasked != MotionEvent.ACTION_DOWN) return@setOnTouchListener false
                    val row = v as LinearLayout
                    var best: View? = null
                    var bestDist = Float.MAX_VALUE
                    for (i in 0 until row.childCount) {
                        val c = row.getChildAt(i)
                        val cx = c.left + c.width / 2f
                        val dx = abs(event.x - cx)
                        if (dx < bestDist) { bestDist = dx; best = c }
                    }
                    if (best != null) {
                        val copy = MotionEvent.obtain(event)
                        copy.setLocation(best.width / 2f, best.height / 2f)
                        val handled = best.dispatchTouchEvent(copy)
                        copy.recycle()
                        handled
                    } else false
                } catch (_: Throwable) { false }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeKeyButton(
        label: String,
        hint: String?,
        alts: List<String>,
        weight: Float,
        isNumber: Boolean = false,
        trackAbcBase: String? = null,
        onCommit: () -> Unit
    ): FrameLayout {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
            setPadding(dp(2), dp(3), dp(2), dp(3))
            background = cachedKeyInsetNormal ?: newKeyInset(bgKey)
        }
        val tv = TextView(this).apply {
            text = label
            typeface = fontRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (isNumber) (prefs.fontSizeSp - 1).coerceAtLeast(18) else prefs.fontSizeSp).toFloat())
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        frame.addView(tv)
        if (trackAbcBase != null) {
            abcKeyLabels.add(trackAbcBase to tv)
        }
        if (!hint.isNullOrEmpty()) {
            frame.addView(TextView(this).apply {
                text = hint
                typeface = fontRegular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                setTextColor(textSecondary)
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(2), dp(4), 0)
                }
            })
        }

        var longPressTriggered = false
        var downTime = 0L
        val lpRunnable = Runnable {
            // Strict uptime guard prevents spurious long-presses during fast typing / minor UI stalls!
            if (activeKeyView === frame && (SystemClock.uptimeMillis() - downTime) >= (prefs.longPressMs - 8L)) {
                longPressTriggered = true
                safeDismissPopup(previewPopup)
                if (alts.isNotEmpty()) { haptic(); showAltPopup(frame, alts) }
            }
        }

        frame.setOnTouchListener { v, event ->
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        // Immediately cancel any previous key's long-press timer (rollover typing fix!)
                        cancelActiveKey()
                        longPressTriggered = false
                        downTime = SystemClock.uptimeMillis()
                        activeKeyView = v
                        activeKeyIsSpecial = false
                        activeKeyDownTime = downTime
                        altStartX = event.rawX
                        altStartY = event.rawY
                        v.background = cachedKeyInsetPressed ?: newKeyInset(blendPressed(bgKey))
                        haptic()
                        playKeySound()
                        if (prefs.keyPopup && label.length <= 2) showKeyPreview(v, label)
                        if (alts.isNotEmpty()) {
                            activeLpRunnable = lpRunnable
                            mainHandler.postDelayed(lpRunnable, prefs.longPressMs.toLong())
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (longPressTriggered && altPopup?.isShowing == true && activeAltChars.isNotEmpty() && altRowSlots.isNotEmpty()) {
                            // Small deadzone keeps default char firmly selected on initial press-and-hold!
                            val dx = event.rawX - altAnchorCenterX
                            val dy = event.rawY - altAnchorCenterY
                            val deadX = dp(14).toFloat()
                            val deadY = dp(26).toFloat()
                            if (!altDragUnlocked) {
                                if (abs(dx) > deadX || abs(dy) > deadY) {
                                    altDragUnlocked = true
                                } else {
                                    if (selectedAltIndex != altDefaultIndex) {
                                        selectedAltIndex = altDefaultIndex
                                        highlightAltOption(altDefaultIndex)
                                    }
                                    return@setOnTouchListener true
                                }
                            }
                            // Hit-test directly against each ACTUAL rendered row & cell's live screen coordinates
                            // so negative window-Y popups (number row 1, 3, 0) never drift or clamp onto the bottom row!
                            val stepX = (altCellWPx + altGapPx).coerceAtLeast(1).toFloat()
                            val stepY = altCellHPx.coerceAtLeast(1).toFloat()
                            val gLoc = IntArray(2)
                            var gridLeft = (altPopupX + altPadPx).toFloat()
                            var gridTop = (altPopupY + altPadPx).toFloat()
                            val gView = altGridLayout
                            if (gView != null && gView.isAttachedToWindow) {
                                gView.getLocationOnScreen(gLoc)
                                gridLeft = (gLoc[0] + altPadPx).toFloat()
                                gridTop = (gLoc[1] + altPadPx).toFloat()
                            }

                            // Vertical row selection (user's 100% full-row-offset rule so finger never covers selection):
                            // Below the bottom row -> bottom row; touching anywhere on a row -> selects the row above it!
                            val targetRow = if (altRows <= 1) {
                                0
                            } else {
                                val rowsList = altRowViews
                                var pickedLive = -1
                                if (rowsList.size == altRows) {
                                    val rLoc = IntArray(2)
                                    val rTops = FloatArray(altRows)
                                    val rHeights = FloatArray(altRows)
                                    var allLive = true
                                    for (r in 0 until altRows) {
                                        val rv = rowsList[r]
                                        if (!rv.isAttachedToWindow || rv.height <= 0) {
                                            allLive = false
                                            break
                                        }
                                        rv.getLocationOnScreen(rLoc)
                                        rTops[r] = rLoc[1].toFloat()
                                        rHeights[r] = rv.height.toFloat()
                                    }
                                    if (allLive) {
                                        pickedLive = altRows - 1
                                        for (r in 0 until altRows - 1) {
                                            val switchY = rTops[r + 1] + rHeights[r + 1]
                                            if (event.rawY <= switchY) {
                                                pickedLive = r
                                                break
                                            }
                                        }
                                    }
                                }
                                if (pickedLive >= 0) {
                                    pickedLive
                                } else {
                                    val relY = event.rawY - gridTop
                                    var pickedFallback = altRows - 1
                                    for (r in 0 until altRows - 1) {
                                        val switchRelY = (r + 2) * stepY
                                        if (relY <= switchRelY) {
                                            pickedFallback = r
                                            break
                                        }
                                    }
                                    pickedFallback
                                }
                            }

                            // Horizontal selection: pick nearest populated cell in targetRow by live screen X center
                            val rowList = altRowSlots[targetRow]
                            var chosenIdx = -1
                            run {
                                val cLoc = IntArray(2)
                                var bestDistX = Float.MAX_VALUE
                                var anyLive = false
                                for (c in rowList.indices) {
                                    val mapped = rowList[c]
                                    if (mapped in altCellViews.indices) {
                                        val cv = altCellViews[mapped]
                                        if (cv.isAttachedToWindow && cv.width > 0) {
                                            cv.getLocationOnScreen(cLoc)
                                            val cellCenterX = cLoc[0] + cv.width / 2f
                                            val d = abs(event.rawX - cellCenterX)
                                            if (d < bestDistX) {
                                                bestDistX = d
                                                chosenIdx = mapped
                                                anyLive = true
                                            }
                                        }
                                    }
                                }
                                if (!anyLive) {
                                    val relX = event.rawX - gridLeft
                                    val rawCol = kotlin.math.floor((relX / stepX).toDouble()).toInt().coerceIn(0, altCols - 1)
                                    chosenIdx = rowList.getOrElse(rawCol) { -1 }
                                    if (chosenIdx < 0) {
                                        var bestDist = Int.MAX_VALUE
                                        rowList.forEachIndexed { c, mapped ->
                                            if (mapped >= 0) {
                                                val d = abs(c - rawCol)
                                                if (d < bestDist) { bestDist = d; chosenIdx = mapped }
                                            }
                                        }
                                    }
                                }
                            }
                            if (chosenIdx in activeAltChars.indices && chosenIdx != selectedAltIndex) {
                                selectedAltIndex = chosenIdx
                                highlightAltOption(chosenIdx)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(lpRunnable)
                        mainHandler.removeCallbacks(previewAutoHideRunnable)
                        if (activeKeyView === v) {
                            activeKeyView = null
                            activeLpRunnable = null
                        }
                        v.background = cachedKeyInsetNormal ?: newKeyInset(bgKey)
                        safeDismissPopup(previewPopup)
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            if (longPressTriggered && activeAltChars.isNotEmpty()) {
                                val chosen = activeAltChars.getOrElse(selectedAltIndex) { activeAltChars.first() }
                                safeDismissPopup(altPopup)
                                activeAltChars = emptyList()
                                when (chosen) {
                                    "EMOJI" -> openExpression(EXPR_EMOJI)
                                    "SETTINGS" -> openSettingsActivity()
                                    else -> commitKey(chosen)
                                }
                            } else if (!longPressTriggered) {
                                onCommit()
                            }
                        } else {
                            safeDismissPopup(altPopup)
                            activeAltChars = emptyList()
                        }
                        true
                    }
                    else -> false
                }
            } catch (_: Throwable) { false }
        }
        return frame
    }

    private fun makeSpecialIconButton(textLabel: String, weight: Float, bgColor: Int, fgColor: Int, textSizeSp: Float = 18f, onClick: () -> Unit): FrameLayout {
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
            background = keyBg(bgColor)
            addView(TextView(this@ClipKeyImeService).apply {
                text = textLabel
                typeface = fontMedium
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                setTextColor(fgColor)
                gravity = Gravity.CENTER
                includeFontPadding = false
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            setOnClickListener { try { haptic(); playKeySound(); onClick() } catch (_: Throwable) {} }
        }
    }

    private fun makeMonoIconKey(iconName: String, weight: Float, bgColor: Int, fgColor: Int, iconSizeDp: Int, onClick: () -> Unit): FrameLayout {
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
            background = keyBg(bgColor)
            addView(MonoIconView(this@ClipKeyImeService, iconName, fgColor).apply {
                layoutParams = FrameLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp), Gravity.CENTER)
            })
            setOnClickListener { try { haptic(); playKeySound(); onClick() } catch (_: Throwable) {} }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeBackspaceKey(weight: Float): FrameLayout {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
            background = cachedSpecialNormal ?: keyBg(bgSpecialKey)
            addView(MonoIconView(this@ClipKeyImeService, "backspace", textPrimary).apply {
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
            })
        }
        var downX = 0f
        var activeSession = 0
        val startRepeat = object : Runnable {
            override fun run() {
                try {
                    if (!isBackspaceDown || repeatDeleteRunnable !== this || activeSession != backspaceSessionId || !frame.isAttachedToWindow || currentInputConnection == null) {
                        stopRepeatDelete()
                        return
                    }
                    performDelete()
                    mainHandler.postDelayed(this, 60L)
                } catch (_: Throwable) {
                    stopRepeatDelete()
                }
            }
        }
        frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                if (activeBackspaceView === v) stopRepeatDelete()
            }
        })
        frame.setOnTouchListener { v, event ->
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        cancelActiveKey()
                        stopRepeatDelete()
                        isBackspaceDown = true
                        activeSession = backspaceSessionId
                        activeBackspaceView = v
                        v.background = cachedSpecialPressed ?: keyBg(blendPressed(bgSpecialKey))
                        haptic(); downX = event.rawX; performDelete()
                        repeatDeleteRunnable = startRepeat
                        mainHandler.postDelayed(startRepeat, 380L)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!isBackspaceDown) return@setOnTouchListener true
                        if (prefs.glideDelete && downX - event.rawX > dp(22)) {
                            isBackspaceDown = false
                            backspaceSessionId++
                            mainHandler.removeCallbacks(startRepeat)
                            repeatDeleteRunnable = null
                            downX = event.rawX
                            deletePreviousWord()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                        stopRepeatDelete()
                        v.background = cachedSpecialNormal ?: keyBg(bgSpecialKey)
                        true
                    }
                    else -> false
                }
            } catch (_: Throwable) {
                stopRepeatDelete()
                false
            }
        }
        return frame
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeSpaceKey(weight: Float): FrameLayout {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
            background = keyBg(bgKey)
        }
        val langs = prefs.enabledLanguages.split(",").map { it.trim().uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        val activeUpper = prefs.activeLanguage.uppercase(Locale.ROOT)
        val orderedLangs = if (langs.contains(activeUpper)) {
            listOf(activeUpper) + langs.filter { it != activeUpper }
        } else langs
        frame.addView(TextView(this).apply {
            text = if (orderedLangs.size > 1) orderedLangs.joinToString(" • ") else activeUpper
            typeface = fontMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })
        var downX = 0f
        var moved = false
        frame.setOnTouchListener { v, event ->
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        cancelActiveKey()
                        v.background = keyBg(blendPressed(bgKey))
                        haptic(); downX = event.rawX; moved = false; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (prefs.glideCursor && abs(event.rawX - downX) > dp(14)) {
                            moved = true
                            val delta = if (event.rawX > downX) 1 else -1
                            downX = event.rawX
                            if (currentMode == MODE_CLIP_EDIT) {
                                if (clipEditFocusShortcut) {
                                    clipEditShortcutCursor = (clipEditShortcutCursor + delta).coerceIn(0, clipEditShortcutBuf.length)
                                } else {
                                    clipEditTextCursor = (clipEditTextCursor + delta).coerceIn(0, clipEditTextBuf.length)
                                }
                                refreshClipEditTopBarFields()
                            } else {
                                val dir = if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                                sendDownUpKeyEvents(dir)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.background = keyBg(bgKey)
                        if (event.actionMasked == MotionEvent.ACTION_UP && !moved) handleSpaceTap()
                        true
                    }
                    else -> false
                }
            } catch (_: Throwable) { false }
        }
        return frame
    }

    private fun shouldEnterInsertNewline(): Boolean {
        // Explicit Search action always shows Search icon on tap (even if app sets MULTI_LINE / NO_ENTER_ACTION like Play Store!)
        if (currentImeAction == EditorInfo.IME_ACTION_SEARCH) return false
        val hasExplicitAction = currentImeAction == EditorInfo.IME_ACTION_SEND ||
            currentImeAction == EditorInfo.IME_ACTION_GO ||
            currentImeAction == EditorInfo.IME_ACTION_NEXT ||
            currentImeAction == EditorInfo.IME_ACTION_DONE
        val noEnterAction = (rawImeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (hasExplicitAction && !noEnterAction) return false
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeActionKey(weight: Float): FrameLayout {
        val iconName = if (shouldEnterInsertNewline()) {
            "enter"
        } else when (currentImeAction) {
            EditorInfo.IME_ACTION_SEARCH -> "search"
            EditorInfo.IME_ACTION_SEND -> "send"
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> "next"
            EditorInfo.IME_ACTION_DONE -> "done"
            else -> "enter"
        }
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
            background = keyBg(accentColor)
        }
        frame.addView(MonoIconView(this, iconName, actionKeyText).apply {
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
        })
        if (iconName != "enter") {
            frame.addView(TextView(this).apply {
                text = "↵"
                typeface = fontRegular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                setTextColor(Color.argb(185, Color.red(actionKeyText), Color.green(actionKeyText), Color.blue(actionKeyText)))
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(2), dp(5), 0)
                }
            })
        }
        var lpTriggered = false
        val repeatTask = object : Runnable {
            override fun run() {
                lpTriggered = true
                try {
                    haptic()
                    currentInputConnection?.commitText("\n", 1)
                } catch (_: Throwable) {}
                // Constant steady rate (140ms), NEVER accelerating!
                mainHandler.postDelayed(this, 140L)
            }
        }
        frame.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lpTriggered = false
                    enterRepeatRunnable?.let { mainHandler.removeCallbacks(it) }
                    enterRepeatRunnable = repeatTask
                    v.background = keyBg(blendPressed(accentColor))
                    haptic()
                    playKeySound()
                    mainHandler.postDelayed(repeatTask, prefs.longPressMs.toLong())
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(repeatTask)
                    if (enterRepeatRunnable === repeatTask) enterRepeatRunnable = null
                    v.background = keyBg(accentColor)
                    if (!lpTriggered) handleEnterAction()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(repeatTask)
                    if (enterRepeatRunnable === repeatTask) enterRepeatRunnable = null
                    v.background = keyBg(accentColor)
                    true
                }
                else -> false
            }
        }
        return frame
    }

    // ==================== UNIFIED EXPRESSION PANEL (Emoji | GIF | Sticker | :-) ) ====================

    private fun renderExpressionPanel(container: FrameLayout) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(bgPanel)
        }

        val topStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        topStrip.addView(FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bgPill) }
            addView(MonoIconView(this@ClipKeyImeService, "back", textPrimary).apply {
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
            })
            setOnClickListener { switchMode(previousKeyMode) }
        })

        val searchPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(18).toFloat() }
            setPadding(dp(10), 0, dp(10), 0)
            val pillW = if (expressionTab == EXPR_GIF) dp(128) else dp(98)
            layoutParams = LinearLayout.LayoutParams(pillW, dp(34)).apply { marginStart = dp(6) }
            addView(MonoIconView(this@ClipKeyImeService, "search", textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15))
            })
            addView(TextView(this@ClipKeyImeService).apply {
                text = when {
                    expressionTab == EXPR_GIF && gifSearchBuf.isNotEmpty() -> gifSearchBuf.toString()
                    expressionTab == EXPR_GIF -> tr("Telusuri Tenor", "Search Tenor")
                    else -> tr("Telusuri", "Search")
                }
                typeface = fontRegular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (expressionTab == EXPR_GIF && gifSearchBuf.isNotEmpty()) textPrimary else textSecondary)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(6), 0, 0, 0)
            })
            setOnClickListener {
                haptic()
                if (expressionTab == EXPR_GIF) {
                    switchMode(MODE_GIF_SEARCH)
                } else {
                    Toast.makeText(this@ClipKeyImeService, tr("Pilih kategori di kanan", "Select a category on the right"), Toast.LENGTH_SHORT).show()
                }
            }
        }
        topStrip.addView(searchPill)

        val catScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(6) }
        }
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        when (expressionTab) {
            EXPR_EMOJI -> listOf("🕒", "😀", "🙋", "🌿", "🍔", "🚗", "⚽", "💡").forEachIndexed { idx, sym ->
                val isSel = emojiCategory == idx
                catRow.addView(TextView(this).apply {
                    text = sym; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); gravity = Gravity.CENTER
                    background = if (isSel) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF4A4E54.toInt()) } else null
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(2) }
                    setOnClickListener { emojiCategory = idx; renderActivePanel() }
                })
            }
            EXPR_GIF -> listOf("Nervous", "Duh", "Aww", "Happy", "Sad", "Yes", "No", "Congrats").forEach { cat ->
                val isSel = gifCategory == cat
                catRow.addView(TextView(this).apply {
                    text = cat; typeface = if (isSel) fontMedium else fontRegular
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(if (isSel) actionKeyText else textPrimary); gravity = Gravity.CENTER
                    background = GradientDrawable().apply { setColor(if (isSel) accentColor else bgPill); cornerRadius = dp(15).toFloat() }
                    setPadding(dp(12), 0, dp(12), 0)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        haptic()
                        gifCategory = cat
                        gifActiveQuery = cat
                        gifSearchBuf.setLength(0)
                        gifSearchOpen = false
                        fetchTenorGifs(cat)
                        renderActivePanel()
                    }
                })
            }
            EXPR_STICKER -> listOf("🕒", "🎉", "😎", "🐱", "🔥", "❤️").forEachIndexed { idx, sym ->
                val isSel = stickerPack == idx
                catRow.addView(TextView(this).apply {
                    text = sym; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); gravity = Gravity.CENTER
                    background = if (isSel) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF4A4E54.toInt()) } else null
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(4) }
                    setOnClickListener { stickerPack = idx; renderActivePanel() }
                })
            }
            EXPR_KAOMOJI -> listOf("Popular", "Happy", "Sad", "Funny", "Action").forEachIndexed { idx, cat ->
                val isSel = kaomojiCategory == idx
                catRow.addView(TextView(this).apply {
                    text = cat; typeface = if (isSel) fontMedium else fontRegular
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(if (isSel) actionKeyText else textPrimary); gravity = Gravity.CENTER
                    background = GradientDrawable().apply { setColor(if (isSel) accentColor else bgPill); cornerRadius = dp(15).toFloat() }
                    setPadding(dp(12), 0, dp(12), 0)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) }
                    setOnClickListener { kaomojiCategory = idx; renderActivePanel() }
                })
            }
        }
        catScroll.addView(catRow)
        topStrip.addView(catScroll)
        root.addView(topStrip)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(6))
        }
        when (expressionTab) {
            EXPR_EMOJI -> buildEmojiGrid(content)
            EXPR_GIF -> buildGifGrid(content)
            EXPR_STICKER -> buildStickerGrid(content)
            EXPR_KAOMOJI -> buildKaomojiGrid(content)
        }
        scroll.addView(content)
        root.addView(scroll)

        // Unified bottom pill tab bar with greyed-out GIF/Sticker when unsupported (like screenshot 1000834323.jpg)
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
            setPadding(dp(6), dp(4), dp(6), dp(6))
            setBackgroundColor(bgTopBar)
        }
        bottomBar.addView(TextView(this).apply {
            text = "ABC"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(textPrimary); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1.1f)
            setOnClickListener { haptic(); switchMode(MODE_ABC) }
        })
        bottomBar.addView(makeExpressionTabIconPill("emoji", expressionTab == EXPR_EMOJI, enabled = true) {
            haptic(); expressionTab = EXPR_EMOJI; renderActivePanel()
        })
        bottomBar.addView(makeExpressionTabTextPill("GIF", expressionTab == EXPR_GIF, enabled = supportsRichContent) {
            if (!supportsRichContent) {
                Toast.makeText(this, "This app does not support GIFs here", Toast.LENGTH_SHORT).show()
            } else {
                haptic(); expressionTab = EXPR_GIF; renderActivePanel()
            }
        })
        bottomBar.addView(makeExpressionTabIconPill("sticker", expressionTab == EXPR_STICKER, enabled = supportsRichContent) {
            if (!supportsRichContent) {
                Toast.makeText(this, "This app does not support stickers here", Toast.LENGTH_SHORT).show()
            } else {
                haptic(); expressionTab = EXPR_STICKER; renderActivePanel()
            }
        })
        bottomBar.addView(makeExpressionTabTextPill(":-)", expressionTab == EXPR_KAOMOJI, enabled = true) {
            haptic(); expressionTab = EXPR_KAOMOJI; renderActivePanel()
        })
        bottomBar.addView(FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1.0f)
            addView(MonoIconView(this@ClipKeyImeService, "backspace", textPrimary).apply {
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            })
            setOnClickListener { haptic(); performDelete() }
        })
        root.addView(bottomBar)
        container.addView(root)
    }

    private fun makeExpressionTabIconPill(iconName: String, active: Boolean, enabled: Boolean, onClick: () -> Unit): FrameLayout {
        val fg = when {
            !enabled -> 0x559AA0A6
            active -> Color.WHITE
            else -> textSecondary
        }
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1.15f).apply { setMargins(dp(3), 0, dp(3), 0) }
            background = GradientDrawable().apply {
                setColor(if (active && enabled) 0xFF4A4E54.toInt() else if (enabled) bgPill else 0x1AFFFFFF)
                cornerRadius = dp(18).toFloat()
            }
            addView(MonoIconView(this@ClipKeyImeService, iconName, fg).apply {
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            })
            setOnClickListener { onClick() }
        }
    }

    private fun makeExpressionTabTextPill(label: String, active: Boolean, enabled: Boolean, onClick: () -> Unit): FrameLayout {
        val fg = when {
            !enabled -> 0x559AA0A6
            active -> Color.WHITE
            else -> textSecondary
        }
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1.15f).apply { setMargins(dp(3), 0, dp(3), 0) }
            background = GradientDrawable().apply {
                setColor(if (active && enabled) 0xFF4A4E54.toInt() else if (enabled) bgPill else 0x1AFFFFFF)
                cornerRadius = dp(18).toFloat()
            }
            addView(TextView(this@ClipKeyImeService).apply {
                text = label; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(fg); gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            setOnClickListener { onClick() }
        }
    }

    private fun buildEmojiGrid(content: LinearLayout) {
        val catNames = listOf("Recent Emoji", "Smileys & Emotions", "People & Gestures", "Nature & Animals", "Food & Drink", "Travel & Places", "Activities", "Symbols & Objects")
        val catItems = listOf(
            recentEmojis,
            listOf("😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂", "🙂", "🙃", "😉", "😊", "😇", "🥰", "😍", "🤩", "😘", "😗", "😋", "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤭", "🤫", "🤔", "🫡", "🤐", "🤨", "😐", "😑", "😶", "😏", "😒", "🙄", "😬", "😌", "😔", "😪", "😴", "😷", "🤒", "🤕", "🤢", "🤮", "🤧", "🥵", "🥶", "😵", "🤯", "🤠", "🥳", "🥸", "😎", "🤓", "🧐", "😕", "😟", "🙁", "😮", "😯", "😲", "😳", "🥺", "😦", "😧", "😨", "😰", "😥", "😢", "😭", "😱", "😖", "😣", "😞", "😓", "😩", "😫", "😤", "😡", "😠", "🤬", "💀", "💩", "🤡", "👻", "👽"),
            listOf("👋", "🤚", "🖐️", "✋", "👌", "🤌", "🤏", "✌️", "🤞", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "👍", "👎", "✊", "👊", "🤛", "🤜", "👏", "🙌", "👐", "🤲", "🤝", "🙏", "💪", "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "💯"),
            listOf("🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🐦", "🦅", "🦆", "🦉", "🐝", "🦋", "🌸", "🌺", "🌻", "🌹", "🌷", "🌱", "🌲", "🌳", "🌴", "☀️", "🌙", "⭐", "🔥", "💧", "⚡", "🌈", "❄️"),
            listOf("☕", "🍵", "🧋", "🍺", "🍻", "🥂", "🍷", "🍔", "🍟", "🍕", "🌭", "🥪", "🌮", "🍜", "🍝", "🍣", "🍱", "🍛", "🍚", "🍰", "🎂", "🧁", "🍩", "🍪", "🍫", "🍬", "🍎", "🍌", "🍉", "🍇", "🍓", "🥑"),
            listOf("🚗", "🚕", "🚙", "🚌", "🏎️", "🚓", "🚑", "🚒", "✈️", "🚀", "🛸", "🚢", "🏠", "🏢", "🏥", "🏦", "🏨", "🏫", "🏛️", "🌆", "🌃", "🗽", "🗼", "🗺️"),
            listOf("⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🎱", "🏓", "🏸", "🥊", "🎮", "🎯", "🎲", "🎵", "🎶", "🎸", "🎹", "🏆", "🥇", "🥈", "🥉", "🎉", "🎊", "🎈"),
            listOf("⚠️", "✅", "❌", "⭕", "❓", "❗", "⭐", "✨", "💡", "🔍", "📌", "📍", "📎", "📝", "📅", "📊", "💰", "💵", "💳", "🔒", "🔓", "🔑", "⚙️", "🛡️")
        )
        val idx = emojiCategory.coerceIn(0, catItems.lastIndex)
        content.addView(TextView(this).apply {
            text = catNames[idx]; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(textSecondary); setPadding(dp(4), dp(2), 0, dp(4))
        })
        catItems[idx].chunked(8).forEach { chunk ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42))
            }
            for (i in 0 until 8) {
                val emo = chunk.getOrNull(i)
                r.addView(TextView(this).apply {
                    text = emo ?: ""; setTextSize(TypedValue.COMPLEX_UNIT_SP, prefs.emojiSizeSp.toFloat()); gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    if (emo != null) {
                        setOnClickListener {
                            haptic(); commitKey(emo)
                            recentEmojis.remove(emo); recentEmojis.add(0, emo)
                            if (recentEmojis.size > 24) recentEmojis.removeLast()
                        }
                    }
                })
            }
            content.addView(r)
        }
    }

    private fun fetchTenorGifs(query: String) {
        val clean = query.trim().ifEmpty { gifCategory }
        val cached = tenorQueryCache[clean.lowercase(Locale.ROOT)]
        if (cached != null) {
            tenorResults = cached
            tenorLoading = false
            return
        }
        tenorLoading = true
        tenorExec.execute {
            try {
                val enQ = clean.replace(Regex("[^a-zA-Z0-9 ]"), " ").trim().replace(Regex("\\s+"), "-")
                val searchSlug = URLEncoder.encode(enQ.ifEmpty { "happy" }, "UTF-8")
                val url = URL("https://tenor.com/search/${searchSlug}-gifs")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                }
                val html = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val regex = Regex("https://media[0-9]*\\.tenor\\.com/[^\"'\\s<>]+\\.gif")
                val seen = LinkedHashSet<String>()
                for (m in regex.findAll(html)) {
                    val u = m.value
                    if (seen.add(u) && seen.size >= 10) break
                }
                val found = seen.map { u ->
                    val name = u.substringAfterLast("/").substringBefore(".gif").replace("-", " ")
                        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                        .take(26)
                    name to u
                }
                if (found.isNotEmpty()) tenorQueryCache[clean.lowercase(Locale.ROOT)] = found
                mainHandler.post {
                    if (gifActiveQuery.equals(clean, ignoreCase = true)) {
                        tenorResults = found
                        tenorLoading = false
                        if (currentMode == MODE_EXPRESSION && expressionTab == EXPR_GIF) renderActivePanel()
                    }
                }
            } catch (_: Throwable) {
                mainHandler.post {
                    if (gifActiveQuery.equals(clean, ignoreCase = true)) {
                        tenorLoading = false
                        if (currentMode == MODE_EXPRESSION && expressionTab == EXPR_GIF) renderActivePanel()
                    }
                }
            }
        }
    }

    private fun openTenorInBrowser(query: String) {
        try {
            val slug = URLEncoder.encode(query.trim().ifEmpty { "happy" }.replace(" ", "-"), "UTF-8")
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://tenor.com/search/${slug}-gifs")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Throwable) {
            Toast.makeText(this, "Cannot open Tenor", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadTenorThumb(url: String, iv: ImageView) {
        val hit = tenorThumbCache.get(url)
        if (hit != null && !hit.isRecycled) { iv.setImageBitmap(hit); return }
        tenorExec.execute {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4500; readTimeout = 5000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@execute
                tenorThumbCache.put(url, bmp)
                mainHandler.post { if (iv.tag == url) iv.setImageBitmap(bmp) }
            } catch (_: Throwable) {}
        }
    }

    private fun buildGifGrid(content: LinearLayout) {
        if (tenorResults.isEmpty() && !tenorLoading && !tenorQueryCache.containsKey(gifActiveQuery.lowercase(Locale.ROOT))) {
            fetchTenorGifs(gifActiveQuery)
        }
        if (gifSearchOpen) {
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(18).toFloat(); setStroke(dp(1), accentColor) }
                setPadding(dp(10), dp(4), dp(6), dp(4))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)).apply { bottomMargin = dp(6) }
            }
            bar.addView(TextView(this).apply {
                text = if (gifSearchBuf.isEmpty()) "Search Tenor GIFs..." else "${gifSearchBuf}|"
                typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(if (gifSearchBuf.isEmpty()) textSecondary else textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            bar.addView(TextView(this).apply {
                text = "Go"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(actionKeyText); gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(14).toFloat() }
                setPadding(dp(12), dp(4), dp(12), dp(4))
                setOnClickListener {
                    haptic()
                    val q = gifSearchBuf.toString().trim().ifEmpty { gifCategory }
                    gifActiveQuery = q; gifSearchOpen = false; tenorResults = emptyList()
                    fetchTenorGifs(q); renderActivePanel()
                }
            })
            bar.addView(TextView(this).apply {
                text = "✕"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(textSecondary)
                setPadding(dp(8), dp(2), dp(6), dp(2))
                setOnClickListener {
                    haptic()
                    if (gifSearchBuf.isNotEmpty()) gifSearchBuf.setLength(0) else gifSearchOpen = false
                    renderActivePanel()
                }
            })
            content.addView(bar)
            listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { rIdx, rowChars ->
                val kr = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply { bottomMargin = dp(3) }
                }
                rowChars.forEach { ch ->
                    kr.addView(TextView(this).apply {
                        text = ch.toString(); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTextColor(textPrimary); gravity = Gravity.CENTER; background = keyBg(bgKey)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(2) }
                        setOnClickListener { haptic(); gifSearchBuf.append(ch); renderActivePanel() }
                    })
                }
                if (rIdx == 2) {
                    kr.addView(TextView(this).apply {
                        text = "␣"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTextColor(textPrimary); gravity = Gravity.CENTER; background = keyBg(bgPill)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.3f).apply { marginEnd = dp(2) }
                        setOnClickListener { haptic(); gifSearchBuf.append(" "); renderActivePanel() }
                    })
                    kr.addView(TextView(this).apply {
                        text = "⌫"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTextColor(textPrimary); gravity = Gravity.CENTER; background = keyBg(bgPill)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f)
                        setOnClickListener {
                            haptic()
                            if (gifSearchBuf.isNotEmpty()) gifSearchBuf.deleteCharAt(gifSearchBuf.length - 1)
                            renderActivePanel()
                        }
                    })
                }
                content.addView(kr)
            }
            return
        }

        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)).apply { bottomMargin = dp(4) }
        }
        hdr.addView(TextView(this).apply {
            text = if (tenorLoading) tr("Memuat GIF Tenor: \"$gifActiveQuery\"...", "Loading Tenor GIFs: \"$gifActiveQuery\"...") else "Tenor • $gifActiveQuery"
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(this).apply {
            text = tr("Buka Tenor ↗", "Open Tenor ↗"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(accentColor)
            setOnClickListener { haptic(); openTenorInBrowser(gifActiveQuery) }
        })
        content.addView(hdr)

        if (tenorResults.isNotEmpty()) {
            val colors = listOf(0xFF283593.toInt(), 0xFF00695C.toInt(), 0xFF6A1B9A.toInt(), 0xFFC62828.toInt())
            tenorResults.chunked(2).forEachIndexed { rIdx, pair ->
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96)).apply { bottomMargin = dp(6) }
                }
                pair.forEachIndexed { cIdx, (title, url) ->
                    r.addView(FrameLayout(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                            if (cIdx == 0) marginEnd = dp(3) else marginStart = dp(3)
                        }
                        background = GradientDrawable().apply { setColor(colors[(rIdx * 2 + cIdx) % colors.size]); cornerRadius = dp(10).toFloat() }
                        clipToOutline = true
                        val iv = ImageView(this@ClipKeyImeService).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP; tag = url
                            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        }
                        addView(iv)
                        loadTenorThumb(url, iv)
                        addView(TextView(this@ClipKeyImeService).apply {
                            text = title; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                            setTextColor(Color.WHITE); maxLines = 1
                            background = GradientDrawable().apply { setColor(0x88000000.toInt()); cornerRadius = dp(4).toFloat() }
                            setPadding(dp(5), dp(1), dp(5), dp(1))
                            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                                setMargins(dp(5), 0, dp(5), dp(5))
                            }
                        })
                        setOnClickListener { haptic(); commitKey(url) }
                    })
                }
                content.addView(r)
            }
            return
        }

        val fallbackColors = listOf(0xFF283593.toInt(), 0xFF00695C.toInt(), 0xFF6A1B9A.toInt(), 0xFFC62828.toInt())
        listOf("Happy Birthday!", "CONGRATS!", "THANK YOU!", "LOL!").chunked(2).forEachIndexed { rIdx, pair ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(88)).apply { bottomMargin = dp(6) }
            }
            pair.forEachIndexed { cIdx, label ->
                r.addView(FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (cIdx == 0) marginEnd = dp(3) else marginStart = dp(3)
                    }
                    background = GradientDrawable().apply { setColor(fallbackColors[(rIdx * 2 + cIdx) % fallbackColors.size]); cornerRadius = dp(10).toFloat() }
                    addView(TextView(this@ClipKeyImeService).apply {
                        text = label; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        setTextColor(Color.WHITE); gravity = Gravity.CENTER
                        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    })
                    setOnClickListener { haptic(); commitKey(label) }
                })
            }
            content.addView(r)
        }
    }

    private fun buildStickerGrid(content: LinearLayout) {
        val packs = listOf(
            listOf("🥳 PARTY!", "CHECKING IN!", "FAIL!!", "IDEA!", "OK!", "NICE!", "WAIT...", "GG!"),
            listOf("🎉 YAY!", "🎂 HBD!", "🏆 WIN!", "🔥 LIT!", "👏 BRAVO!", "💯 100!", "🚀 GO!", "✨ WOW!"),
            listOf("😎 COOL", "🤔 HMM", "😴 SLEEPY", "🤯 WHOA", "💪 STRONG", "🙏 THANKS", "😅 OOPS", "🫡 YES SIR"),
            listOf("🐱 MEOW", "🐶 WOOF", "🐼 CHILL", "🦊 SLY", "🐸 SIP", "🐻 HUG", "🐥 CUTE", "🦁 ROAR"),
            listOf("🔥 ON FIRE", "⚡ FAST", "💥 BOOM", "🌟 STAR", "🎯 HIT", "💎 GEM", "🛡️ SAFE", "🏆 TOP"),
            listOf("❤️ LOVE", "💖 CUTE", "😘 KISS", "🤗 HUG", "🥺 PLEASE", "💕 MISS U", "🥰 SWEET", "🌹 FOR U")
        )
        packs[stickerPack.coerceIn(0, packs.lastIndex)].chunked(4).forEach { chunk ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(82)).apply { bottomMargin = dp(6) }
            }
            chunk.forEach { st ->
                r.addView(FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
                    background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(10).toFloat() }
                    addView(TextView(this@ClipKeyImeService).apply {
                        text = st; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setTextColor(0xFF1F2328.toInt()); gravity = Gravity.CENTER; setPadding(dp(4), dp(4), dp(4), dp(4))
                        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    })
                    setOnClickListener { haptic(); commitKey(st) }
                })
            }
            content.addView(r)
        }
    }

    private fun buildKaomojiGrid(content: LinearLayout) {
        val cats = listOf(
            listOf("¯\\_(ツ)_/¯", "( ͡° ͜ʖ ͡°)", "ಠ_ಠ", "(づ｡◕‿‿◕｡)づ", "(╯°□°）╯︵ ┻━┻", "┬─┬ ノ( ゜-゜ノ)", "ヾ(≧▽≦*)o", "(ಥ﹏ಥ)", "ʕ•ᴥ•ʔ"),
            listOf("(＾▽＾)", "٩(◕‿◕｡)۶", "(*^▽^*)", "(☆▽☆)", "(o^▽^o)", "＼(＾▽＾)／"),
            listOf("(╥﹏╥)", "(っ˘̩╭╮˘̩)っ", "(´；ω；`)", "(｡•́︿•̀｡)", "( T_T )", "(μ_μ)"),
            listOf("( ͡~ ͜ʖ ͡°)", "(¬‿¬)", "(☞ﾟヮﾟ)☞", "☜(ﾟヮﾟ☜)", "(ง'̀-'́)ง", "♪~ ᕕ(ᐛ)ᕗ"),
            listOf("ᕙ(⇀‸↼‶)ᕗ", "ヾ(⌐■_■)ノ♪", "( •_•)>⌐■-■", "(⌐■_■)", "ε=ε=┌(;￣▽￣)┘", "o(≧▽≦)o")
        )
        cats[kaomojiCategory.coerceIn(0, cats.lastIndex)].chunked(3).forEach { chunk ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { bottomMargin = dp(4) }
            }
            chunk.forEach { kao ->
                r.addView(TextView(this).apply {
                    text = kao; typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(textPrimary); gravity = Gravity.CENTER; background = keyBg(bgKey)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
                    setOnClickListener { haptic(); commitKey(kao) }
                })
            }
            content.addView(r)
        }
    }

    // ==================== GBOARD-STYLE QUICK TOOLS (matching screenshot 1000834342.jpg) ====================

    private fun renderQuickToolsPanel(container: FrameLayout) {
        val scroll = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            isVerticalScrollBarEnabled = false
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        data class ToolPill(val id: String, val label: String, val arrow: Boolean, val accent: Boolean, val enabled: Boolean)
        val rows = listOf(
            listOf(
                ToolPill("theme", "Theme", true, false, true),
                ToolPill("gif", "GIF", true, false, supportsRichContent)
            ),
            listOf(
                ToolPill("sticker", "Sticker", true, false, supportsRichContent),
                ToolPill("share", "Share ClipKey", false, false, true)
            ),
            listOf(
                ToolPill("onehanded", "One-handed", false, false, true),
                ToolPill("undo", "Undo", false, true, true)
            ),
            listOf(
                ToolPill("floating", "Floating", false, false, true),
                ToolPill("resize", "Resize", false, false, true)
            ),
            listOf(
                ToolPill("tts", "Read aloud (TTS)", false, false, true),
                ToolPill("settings", "Settings", true, false, true)
            )
        )
        rows.forEach { pair ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { bottomMargin = dp(8) }
            }
            pair.forEachIndexed { idx, p ->
                val bgCol = when {
                    p.accent -> accentColor
                    !p.enabled -> 0xFF141517.toInt()
                    else -> bgPill
                }
                val fgCol = when {
                    p.accent -> actionKeyText
                    !p.enabled -> 0x669AA0A6
                    else -> textPrimary
                }
                val pill = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = GradientDrawable().apply { setColor(bgCol); cornerRadius = dp(24).toFloat() }
                    setPadding(dp(16), 0, dp(16), 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (idx == 0) marginEnd = dp(5) else marginStart = dp(5)
                    }
                    addView(MonoIconView(this@ClipKeyImeService, p.id, fgCol).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
                    })
                    addView(TextView(this@ClipKeyImeService).apply {
                        text = p.label
                        typeface = fontMedium
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTextColor(fgCol)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (p.arrow) {
                        addView(TextView(this@ClipKeyImeService).apply {
                            text = "›"; typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); setTextColor(fgCol)
                        })
                    }
                    setOnClickListener { haptic(); handleToolAction(p.id) }
                }
                r.addView(pill)
            }
            list.addView(r)
        }
        // Bottom edit row with pencil icon (Gboard-style toolbar customization)
        val editRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        editRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(20).toFloat() }
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(TextView(this@ClipKeyImeService).apply {
                text = "✎  " + tr("Atur Bilah Atas", "Edit Top Bar")
                typeface = fontMedium
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(accentColor)
            })
            setOnClickListener {
                haptic()
                switchMode(MODE_TOOLBAR_EDIT)
            }
        })
        list.addView(editRow)
        scroll.addView(list)
        container.addView(scroll)
    }

    private fun renderToolbarEditPanel(container: FrameLayout) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)).apply { bottomMargin = dp(4) }
        }
        header.addView(TextView(this).apply {
            text = tr("Pilih & urutkan ikon bilah atas (maks 5)", "Pick & reorder top bar icons (max 5)")
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(TextView(this).apply {
            text = tr("✓ Selesai", "✓ Done")
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(actionKeyText)
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(16).toFloat() }
            setPadding(dp(14), dp(5), dp(14), dp(5))
            setOnClickListener { haptic(); switchMode(MODE_QUICK_TOOLS) }
        })
        root.addView(header)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val all = listOf(
            "clipboard" to tr("Clipboard", "Clipboard"),
            "settings" to tr("Pengaturan", "Settings"),
            "editing" to tr("Edit teks", "Text editing"),
            "translate" to tr("Terjemahkan", "Translate"),
            "undo" to tr("Urungkan", "Undo"),
            "theme" to tr("Tema", "Theme"),
            "tts" to tr("Baca Keras (TTS)", "Read aloud (TTS)"),
            "onehanded" to tr("Satu tangan", "One-handed"),
            "floating" to tr("Mengambang", "Floating"),
            "resize" to tr("Ubah ukuran", "Resize"),
            "share" to tr("Bagikan", "Share"),
            "autofill" to tr("Isi otomatis", "Autofill")
        )
        val labelMap = all.toMap()
        val active = prefs.toolbarOrder.split(",").map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
        active.forEachIndexed { idx, id ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(12).toFloat() }
                setPadding(dp(12), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) }
            }
            row.addView(MonoIconView(this, id, if (idx < 5) accentColor else textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) }
            })
            row.addView(TextView(this).apply {
                text = (labelMap[id] ?: id) + if (idx < 5) "  #${idx + 1}" else tr("  (di Tools)", "  (in Tools)")
                typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(if (idx < 5) textPrimary else textSecondary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = "↑"; setTextColor(if (idx > 0) textPrimary else 0x44FFFFFF)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setPadding(dp(8), dp(2), dp(8), dp(2))
                setOnClickListener {
                    if (idx > 0) {
                        val tmp = active[idx - 1]; active[idx - 1] = active[idx]; active[idx] = tmp
                        prefs.toolbarOrder = active.joinToString(",")
                        updateTopBarNow(); renderActivePanel()
                    }
                }
            })
            row.addView(TextView(this).apply {
                text = "↓"; setTextColor(if (idx < active.lastIndex) textPrimary else 0x44FFFFFF)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setPadding(dp(8), dp(2), dp(8), dp(2))
                setOnClickListener {
                    if (idx < active.lastIndex) {
                        val tmp = active[idx + 1]; active[idx + 1] = active[idx]; active[idx] = tmp
                        prefs.toolbarOrder = active.joinToString(",")
                        updateTopBarNow(); renderActivePanel()
                    }
                }
            })
            row.addView(TextView(this).apply {
                text = "✕"; setTextColor(0xFFFF8A80.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(dp(8), dp(2), dp(6), dp(2))
                setOnClickListener {
                    active.remove(id)
                    prefs.toolbarOrder = active.joinToString(",")
                    updateTopBarNow(); renderActivePanel()
                }
            })
            list.addView(row)
        }
        all.filter { !active.contains(it.first) }.forEach { (id, label) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { setColor(bgSpecialKey); cornerRadius = dp(12).toFloat() }
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) }
                setOnClickListener {
                    haptic()
                    active.add(id)
                    prefs.toolbarOrder = active.joinToString(",")
                    updateTopBarNow(); renderActivePanel()
                }
            }
            row.addView(MonoIconView(this, id, textSecondary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) }
            })
            row.addView(TextView(this).apply {
                text = "+  $label"
                typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(textSecondary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            list.addView(row)
        }
        scroll.addView(list)
        root.addView(scroll)
        container.addView(root)
    }

    // ==================== GBOARD-STYLE CLIPBOARD ====================

    private fun renderClipboardPanel(container: FrameLayout) {
        val now = System.currentTimeMillis()
        val visibleClips = cachedClips.filter { !ClipboardSyncManager.isExpired(it, now) }
        if (visibleClips.size != cachedClips.size) {
            cachedClips = visibleClips
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(8), dp(4), dp(8), dp(8))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(2), dp(2), dp(6)) }
        header.addView(TextView(this).apply {
            text = if (syncManager.isSignedIn()) "Clipboard (${visibleClips.size})" else tr("Clipboard (Belum login)", "Clipboard (Not signed in)")
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(TextView(this).apply {
            text = "＋"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(accentColor); setPadding(dp(10), dp(2), dp(10), dp(2))
            setOnClickListener {
                haptic()
                openInlineClipEdit(null)
            }
        })
        header.addView(TextView(this).apply {
            text = tr("Kelola", "Manage"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(accentColor); setPadding(dp(6), dp(4), dp(6), dp(4))
            setOnClickListener { openSettingsActivity() }
        })
        col.addView(header)

        val scroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        val listWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val confirmTarget = pendingDeleteClip?.takeIf { t -> visibleClips.any { it.id == t.id } }
        if (pendingDeleteClip != null && confirmTarget == null) pendingDeleteClip = null
        if (confirmTarget != null) {
            val previewSnippet = confirmTarget.text.replace("\n", " ").trim().take(48)
            val confirmBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(bgPill)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), 0xFFE57373.toInt())
                }
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
            }
            confirmBox.addView(TextView(this).apply {
                text = tr("Hapus clip ini?", "Delete this clip?")
                typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(0xFFEF9A9A.toInt())
            })
            confirmBox.addView(TextView(this).apply {
                text = previewSnippet
                typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setTextColor(textSecondary)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, dp(6))
            })
            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            btnRow.addView(TextView(this).apply {
                text = tr("Batal", "Cancel")
                typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(textPrimary)
                background = keyBg(bgKey)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }
                setOnClickListener {
                    haptic()
                    pendingDeleteClip = null
                    renderActivePanel()
                }
            })
            btnRow.addView(TextView(this).apply {
                text = tr("Hapus", "Delete")
                typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(Color.WHITE)
                background = GradientDrawable().apply { setColor(0xFFC62828.toInt()); cornerRadius = dp(6).toFloat() }
                setPadding(dp(14), dp(6), dp(14), dp(6))
                setOnClickListener {
                    haptic()
                    val toDelete = confirmTarget
                    pendingDeleteClip = null
                    cachedClips = cachedClips.filterNot { it.id == toDelete.id }
                    syncManager.deleteItem(toDelete)
                    Toast.makeText(this@ClipKeyImeService, tr("Clip dihapus", "Clip deleted"), Toast.LENGTH_SHORT).show()
                    renderActivePanel()
                }
            })
            confirmBox.addView(btnRow)
            col.addView(confirmBox, 1)
        }

        if (visibleClips.isEmpty()) {
            listWrap.addView(TextView(this).apply {
                text = if (syncManager.isSignedIn()) tr("Salin teks untuk auto-sync (hilang 1 jam jika tanpa pin/shortcut).", "Copy text to auto-sync (expires in 1h unless pinned/shortcut).") else tr("Buka Pengaturan ClipKey untuk login dengan Google.", "Open ClipKey Settings to sign in with Google.")
                typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(textSecondary)
                gravity = Gravity.CENTER; setPadding(dp(16), dp(40), dp(16), dp(16))
            })
        } else {
            val tempClips = visibleClips.filter { !it.pinned && it.shortcut.isBlank() }.sortedByDescending { it.timestamp }
            val permClips = visibleClips.filter { it.pinned || it.shortcut.isNotBlank() }.sortedWith(compareByDescending<ClipboardItem> { it.pinned }.thenByDescending { it.timestamp })

            fun renderClipGrid(items: List<ClipboardItem>) {
                items.chunked(2).forEach { pair ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
                    }
                    pair.forEachIndexed { idx, item ->
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL; background = keyBg(bgKey)
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            minimumHeight = dp(54)
                            layoutParams = if (pair.size == 1) {
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                            } else {
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    if (idx == 0) marginEnd = dp(3) else marginStart = dp(3)
                                }
                            }
                            setOnClickListener { haptic(); syncManager.loadFullText(item) { full -> commitKey(full) } }
                            setOnLongClickListener {
                                haptic()
                                selectedClipForMenu = item
                                switchMode(MODE_CLIP_MENU)
                                true
                            }
                        }
                        var downX = 0f
                        var downY = 0f
                        var swiping = false
                        val swipeSlop = dp(12).toFloat()
                        val swipeTrigger = dp(56).toFloat()
                        val swipeFadeDist = dp(140).toFloat()
                        card.setOnTouchListener { v, ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = ev.rawX
                                    downY = ev.rawY
                                    swiping = false
                                    false
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    val dx = ev.rawX - downX
                                    val dy = ev.rawY - downY
                                    if (!swiping && abs(dx) > swipeSlop && abs(dx) > abs(dy) * 1.3f) {
                                        swiping = true
                                        scroll.requestDisallowInterceptTouchEvent(true)
                                        v.cancelLongPress()
                                    }
                                    if (swiping) {
                                        v.translationX = dx
                                        v.alpha = 1f - (abs(dx) / swipeFadeDist).coerceIn(0f, 0.55f)
                                        true
                                    } else {
                                        false
                                    }
                                }
                                MotionEvent.ACTION_UP -> {
                                    if (swiping) {
                                        val dx = ev.rawX - downX
                                        swiping = false
                                        scroll.requestDisallowInterceptTouchEvent(false)
                                        if (abs(dx) >= swipeTrigger) {
                                            haptic()
                                            v.translationX = 0f
                                            v.alpha = 1f
                                            pendingDeleteClip = item
                                            renderActivePanel()
                                        } else {
                                            v.animate().translationX(0f).alpha(1f).setDuration(120L).start()
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                                MotionEvent.ACTION_CANCEL -> {
                                    if (swiping) {
                                        swiping = false
                                        scroll.requestDisallowInterceptTouchEvent(false)
                                        v.animate().translationX(0f).alpha(1f).setDuration(120L).start()
                                        true
                                    } else {
                                        false
                                    }
                                }
                                else -> false
                            }
                        }
                        val cardTop = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP
                        }
                        cardTop.addView(TextView(this).apply {
                            text = item.text.replace("\n", " ").take(95)
                            typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(textPrimary); maxLines = 3
                            ellipsize = TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        cardTop.addView(TextView(this).apply {
                            text = "✎"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(textSecondary)
                            setPadding(dp(6), 0, dp(2), dp(2))
                            setOnClickListener {
                                haptic()
                                selectedClipForMenu = item
                                switchMode(MODE_CLIP_MENU)
                            }
                        })
                        card.addView(cardTop)
                        val entityType = ClipboardEntityExtractor.detectType(item.text)
                        val minsLeft = ClipboardSyncManager.remainingMinutes(item, now)
                        if (item.shortcut.isNotBlank() || item.pinned || entityType != null || minsLeft != null) {
                            val metaRow = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(0, dp(3), 0, 0)
                            }
                            if (item.pinned || item.shortcut.isNotBlank()) {
                                metaRow.addView(TextView(this).apply {
                                    text = buildString {
                                        if (item.pinned) append("PIN ")
                                        if (item.shortcut.isNotBlank()) append("/${item.shortcut}")
                                    }.trim()
                                    typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f); setTextColor(accentColor)
                                    setPadding(0, 0, dp(6), 0)
                                })
                            }
                            if (entityType != null) {
                                metaRow.addView(TextView(this).apply {
                                    text = entityType.badge
                                    typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); setTextColor(textPrimary)
                                    background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(4).toFloat() }
                                    setPadding(dp(5), dp(1), dp(5), dp(1))
                                })
                            }
                            metaRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
                            if (minsLeft != null) {
                                metaRow.addView(TextView(this).apply {
                                    text = "${minsLeft}m"
                                    typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); setTextColor(textSecondary)
                                })
                            }
                            card.addView(metaRow)
                        }
                        row.addView(card)
                    }
                    listWrap.addView(row)
                }
            }

            fun addSectionLabel(label: String) {
                listWrap.addView(TextView(this).apply {
                    text = label
                    typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(textSecondary)
                    setPadding(dp(2), dp(2), dp(2), dp(4))
                })
            }

            if (tempClips.isNotEmpty()) {
                addSectionLabel(tr("Terbaru · hilang 1 jam (${tempClips.size}) · geser untuk hapus", "Recent · expires 1h (${tempClips.size}) · swipe to delete"))
                renderClipGrid(tempClips)
            }
            if (permClips.isNotEmpty()) {
                if (tempClips.isNotEmpty()) {
                    addSectionLabel(tr("Disematkan & Shortcut (${permClips.size})", "Pinned & Shortcuts (${permClips.size})"))
                }
                renderClipGrid(permClips)
            }
        }
        scroll.addView(listWrap)
        col.addView(scroll)
        container.addView(col)
    }

    private fun openInlineClipEdit(item: ClipboardItem?) {
        editingClipItem = item
        clipEditTextBuf.setLength(0)
        clipEditShortcutBuf.setLength(0)
        clipEditTextCursor = 0
        clipEditShortcutCursor = 0
        clipEditPinned = item?.pinned ?: false
        clipEditFocusShortcut = false
        if (item != null) {
            clipEditShortcutBuf.append(item.shortcut)
            clipEditTextBuf.append(item.text)
            clipEditShortcutCursor = clipEditShortcutBuf.length
            clipEditTextCursor = clipEditTextBuf.length
            switchMode(MODE_CLIP_EDIT)
            syncManager.loadFullText(item) { full ->
                if (editingClipItem?.id == item.id) {
                    clipEditTextBuf.setLength(0)
                    clipEditTextBuf.append(full)
                    clipEditTextCursor = clipEditTextBuf.length
                    mainHandler.post { if (currentMode == MODE_CLIP_EDIT) refreshClipEditTopBarFields() }
                }
            }
        } else {
            switchMode(MODE_CLIP_EDIT)
        }
    }

    // Inline Gboard-style action menu overlay (matching screenshot 1000834356.jpg)
    private fun renderClipMenuPanel(container: FrameLayout) {
        val item = selectedClipForMenu ?: run { switchMode(MODE_CLIPBOARD); return }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(bgPanel)
        }
        // Left preview card
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(12).toFloat() }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f).apply { marginEnd = dp(10) }
        }
        previewCard.addView(TextView(this).apply {
            text = item.text.take(180)
            typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(textPrimary)
            maxLines = 5; ellipsize = TextUtils.TruncateAt.END
        })
        if (item.shortcut.isNotBlank()) {
            previewCard.addView(TextView(this).apply {
                text = "Shortcut: ${item.shortcut}"
                typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setTextColor(accentColor)
                setPadding(0, dp(6), 0, 0)
            })
        }
        row.addView(previewCard)

        // Right action stack: Tempel, Sematkan, Edit, Hapus
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(bgKey); cornerRadius = dp(14).toFloat() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f)
        }
        val actions = listOf(
            tr("Tempel", "Paste") to { syncManager.loadFullText(item) { full -> commitKey(full) }; switchMode(MODE_ABC) },
            (if (item.pinned) tr("Lepas sematan", "Unpin") else tr("Sematkan", "Pin")) to { syncManager.togglePin(item); switchMode(MODE_CLIPBOARD) },
            "Edit & Shortcut" to { openInlineClipEdit(item) },
            tr("Hapus", "Delete") to { syncManager.deleteItem(item); switchMode(MODE_CLIPBOARD) }
        )
        actions.forEachIndexed { idx, (label, act) ->
            if (idx > 0) menu.addView(View(this).apply {
                setBackgroundColor(0x22FFFFFF)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
            })
            menu.addView(TextView(this).apply {
                text = label; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (label == "Hapus" || label == "Delete") 0xFFF28B82.toInt() else textPrimary)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setOnClickListener { haptic(); act() }
            })
        }
        row.addView(menu)
        container.addView(row)
    }

    // Inline Clipboard + Shortcut editor overlay (matching screenshot 1000834357.jpg)
    private fun renderClipEditPanel(container: FrameLayout) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(bgPanel)
        }
        // Top header: title + Batal + Simpan
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply { bottomMargin = dp(4) }
        }
        hdr.addView(TextView(this).apply {
            text = if (editingClipItem == null) tr("Clip Baru", "New Clip") else tr("Edit Clip", "Edit Clip")
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(TextView(this).apply {
            text = if (clipEditPinned) "PIN ✓" else "PIN"
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (clipEditPinned) accentColor else textSecondary)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { haptic(); clipEditPinned = !clipEditPinned; renderActivePanel() }
        })
        hdr.addView(TextView(this).apply {
            text = tr("Batal", "Cancel"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(textSecondary); setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { haptic(); switchMode(MODE_CLIPBOARD) }
        })
        hdr.addView(TextView(this).apply {
            text = tr("Simpan", "Save"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(actionKeyText)
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(12).toFloat() }
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener {
                haptic()
                val newText = clipEditTextBuf.toString()
                val newSc = clipEditShortcutBuf.toString().trim()
                if (newText.isBlank()) {
                    Toast.makeText(this@ClipKeyImeService, "Isi clip tidak boleh kosong", Toast.LENGTH_SHORT).show()
                } else {
                    val existing = editingClipItem
                    if (existing == null) {
                        syncManager.pushClip(newText, newSc, force = true, pinned = clipEditPinned)
                    } else {
                        syncManager.updateClip(existing.copy(pinned = clipEditPinned), newText, newSc)
                    }
                    Toast.makeText(this@ClipKeyImeService, "Tersimpan & sync!", Toast.LENGTH_SHORT).show()
                    switchMode(MODE_CLIPBOARD)
                }
            }
        })
        col.addView(hdr)

        // Two tappable fields: Isi Clip & Shortcut
        val activeStroke = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(10).toFloat(); setStroke(dp(1), accentColor) }
        val idleStroke = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(10).toFloat() }

        val textField = TextView(this).apply {
            text = if (clipEditTextBuf.isEmpty()) tr("Ketik isi clipboard...", "Type clipboard text...") else clipEditTextBuf.toString() + (if (!clipEditFocusShortcut) "|" else "")
            typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(if (clipEditTextBuf.isEmpty()) textSecondary else textPrimary)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.START
            background = if (!clipEditFocusShortcut) activeStroke else idleStroke
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) }
            setOnClickListener { clipEditFocusShortcut = false; renderActivePanel() }
        }
        col.addView(textField)

        val scField = TextView(this).apply {
            text = if (clipEditShortcutBuf.isEmpty()) tr("Shortcut opsional (mis. rek)", "Optional shortcut (e.g. addr)") else "Shortcut: ${clipEditShortcutBuf}" + (if (clipEditFocusShortcut) "|" else "")
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(if (clipEditShortcutBuf.isEmpty()) textSecondary else accentColor)
            maxLines = 1
            background = if (clipEditFocusShortcut) activeStroke else idleStroke
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
            setOnClickListener { clipEditFocusShortcut = true; renderActivePanel() }
        }
        col.addView(scField)

        // Helper to update field text in-place (zero lag, no view rebuild!)
        var miniShift = false
        val letterViews = mutableListOf<Pair<Char, TextView>>()
        fun refreshClipEditFields() {
            textField.text = if (clipEditTextBuf.isEmpty()) tr("Ketik isi clipboard...", "Type clipboard text...") else clipEditTextBuf.toString() + (if (!clipEditFocusShortcut) "|" else "")
            textField.setTextColor(if (clipEditTextBuf.isEmpty()) textSecondary else textPrimary)
            textField.background = if (!clipEditFocusShortcut) activeStroke else idleStroke
            scField.text = if (clipEditShortcutBuf.isEmpty()) tr("Shortcut opsional (mis. rek)", "Optional shortcut (e.g. addr)") else "Shortcut: ${clipEditShortcutBuf}" + (if (clipEditFocusShortcut) "|" else "")
            scField.setTextColor(if (clipEditShortcutBuf.isEmpty()) textSecondary else accentColor)
            scField.background = if (clipEditFocusShortcut) activeStroke else idleStroke
        }
        textField.setOnClickListener { clipEditFocusShortcut = false; refreshClipEditFields() }
        scField.setOnClickListener { clipEditFocusShortcut = true; refreshClipEditFields() }

        // Built-in compact QWERTY mini-keyboard so user can edit immediately without leaving current app
        val targetBuf = { if (clipEditFocusShortcut) clipEditShortcutBuf else clipEditTextBuf }
        listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm.,").forEachIndexed { rIdx, rowChars ->
            val kr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(2) }
            }
            if (rIdx == 3) {
                val shiftBtn = TextView(this).apply {
                    text = "⇧"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(textPrimary); gravity = Gravity.CENTER; background = keyBg(bgSpecialKey)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f).apply { marginEnd = dp(2) }
                }
                shiftBtn.setOnClickListener {
                    haptic()
                    miniShift = !miniShift
                    shiftBtn.background = keyBg(if (miniShift) accentColor else bgSpecialKey)
                    shiftBtn.setTextColor(if (miniShift) actionKeyText else textPrimary)
                    letterViews.forEach { (ch, tv) -> tv.text = if (miniShift) ch.uppercase() else ch.toString() }
                }
                kr.addView(shiftBtn)
            }
            rowChars.forEach { ch ->
                val tv = TextView(this).apply {
                    text = ch.toString(); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(textPrimary); gravity = Gravity.CENTER; background = keyBg(bgKey)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(2) }
                    setOnClickListener {
                        haptic()
                        val out = if (miniShift && ch.isLetter()) ch.uppercaseChar() else ch
                        targetBuf().append(out)
                        refreshClipEditFields()
                    }
                }
                if (ch.isLetter()) letterViews.add(ch to tv)
                kr.addView(tv)
            }
            if (rIdx == 3) {
                kr.addView(TextView(this).apply {
                    text = "⌫"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(textPrimary); gravity = Gravity.CENTER; background = keyBg(bgSpecialKey)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f)
                    setOnClickListener {
                        haptic()
                        val b = targetBuf()
                        if (b.isNotEmpty()) b.deleteCharAt(b.length - 1)
                        refreshClipEditFields()
                    }
                })
            }
            col.addView(kr)
        }
        // Bottom micro utility bar: - / @ : Space Enter
        val utilRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.9f)
        }
        listOf("-" to 0.9f, "/" to 0.9f, "@" to 0.9f, ":" to 0.9f, "␣" to 3.2f, "↵" to 1.4f).forEach { (lbl, w) ->
            utilRow.addView(TextView(this).apply {
                text = lbl; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (lbl == "↵") actionKeyText else textPrimary); gravity = Gravity.CENTER
                background = keyBg(if (lbl == "↵") accentColor else bgSpecialKey)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w).apply { marginEnd = dp(2) }
                setOnClickListener {
                    haptic()
                    when (lbl) {
                        "␣" -> targetBuf().append(" ")
                        "↵" -> if (!clipEditFocusShortcut) targetBuf().append("\n")
                        else -> targetBuf().append(lbl)
                    }
                    refreshClipEditFields()
                }
            })
        }
        col.addView(utilRow)
        container.addView(col)
    }

    // ==================== GBOARD-STYLE TEXT EDITING (matching 1000834343.jpg) + TAB ====================

    private fun sendEditKey(keyCode: Int) {
        try {
            val ic = currentInputConnection ?: return
            if (selectModeActive) {
                val now = SystemClock.uptimeMillis()
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, KeyEvent.META_SHIFT_ON))
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, KeyEvent.META_SHIFT_ON))
            } else {
                sendDownUpKeyEvents(keyCode)
            }
        } catch (_: Throwable) {}
    }

    private fun renderEditingPanel(container: FrameLayout) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(bgPanel)
            setPadding(dp(6), dp(4), dp(6), dp(6))
        }
        // Header: <- Text editing
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { bottomMargin = dp(4) }
        }
        hdr.addView(FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bgPill) }
            addView(MonoIconView(this@ClipKeyImeService, "back", textPrimary).apply {
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
            })
            setOnClickListener { selectModeActive = false; switchMode(previousKeyMode) }
        })
        hdr.addView(TextView(this).apply {
            text = "Text editing"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(textPrimary); setPadding(dp(12), 0, 0, 0)
        })
        root.addView(hdr)

        // Main 4-column editing area matching 1000834343.jpg
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3.1f)
        }
        // Col 1: Tall "<"
        grid.addView(makeEditTile("<", 1f, bgKey, textPrimary, 20f) { sendEditKey(KeyEvent.KEYCODE_DPAD_LEFT) })

        // Col 2: "^", "Select", "v"
        val midCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        midCol.addView(makeEditTileVert("^", 1f, bgKey, textPrimary, 20f) { sendEditKey(KeyEvent.KEYCODE_DPAD_UP) })
        midCol.addView(makeEditTileVert(
            "Select", 1f,
            if (selectModeActive) accentColor else bgKey,
            if (selectModeActive) actionKeyText else textPrimary,
            14f
        ) {
            selectModeActive = !selectModeActive
            renderActivePanel()
        })
        midCol.addView(makeEditTileVert("v", 1f, bgKey, textPrimary, 20f) { sendEditKey(KeyEvent.KEYCODE_DPAD_DOWN) })
        grid.addView(midCol)

        // Col 3: Tall ">"
        grid.addView(makeEditTile(">", 1f, bgKey, textPrimary, 20f) { sendEditKey(KeyEvent.KEYCODE_DPAD_RIGHT) })

        // Col 4: "Select all" (or "Cut" when Select active), "Copy", "Paste"
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        if (selectModeActive) {
            rightCol.addView(makeEditTileVert("Cut", 1f, bgKey, textPrimary, 14f) {
                performContextMenuAction(android.R.id.cut); selectModeActive = false; renderActivePanel()
            })
        } else {
            rightCol.addView(makeEditTileVert("Select all", 1f, bgKey, textPrimary, 14f) {
                performContextMenuAction(android.R.id.selectAll); selectModeActive = true; renderActivePanel()
            })
        }
        rightCol.addView(makeEditTileVert("Copy", 1f, bgKey, textPrimary, 14f) {
            performContextMenuAction(android.R.id.copy); selectModeActive = false; renderActivePanel()
        })
        rightCol.addView(makeEditTileVert("Paste", 1f, bgKey, textPrimary, 14f) {
            performContextMenuAction(android.R.id.paste)
        })
        grid.addView(rightCol)
        root.addView(grid)

        // Bottom row: STRICT 4 equal columns (1f each) with uniform dp(3) margins so ALL gaps form crisp "+" intersections!
        val bot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 4f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.95f)
        }
        bot.addView(makeEditTile("|<", 1f, bgKey, textPrimary, 16f) { sendEditKey(KeyEvent.KEYCODE_MOVE_HOME) })
        bot.addView(makeEditTile("Tab", 1f, bgSpecialKey, accentColor, 14f) {
            try { sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB) } catch (_: Throwable) {}
        })
        bot.addView(makeEditTile(">|", 1f, bgKey, textPrimary, 16f) { sendEditKey(KeyEvent.KEYCODE_MOVE_END) })
        val bsEdit = makeBackspaceKey(1f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        }
        bot.addView(bsEdit)
        root.addView(bot)

        container.addView(root)
    }

    private fun makeEditTile(label: String, weight: Float, bgCol: Int, fgCol: Int, sp: Float, onClick: () -> Unit): FrameLayout {
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
            background = keyBg(bgCol)
            addView(TextView(this@ClipKeyImeService).apply {
                text = label; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                setTextColor(fgCol); gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            setOnClickListener { try { haptic(); onClick() } catch (_: Throwable) {} }
        }
    }

    private fun makeEditTileVert(label: String, weight: Float, bgCol: Int, fgCol: Int, sp: Float, onClick: () -> Unit): FrameLayout {
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
            background = keyBg(bgCol)
            addView(TextView(this@ClipKeyImeService).apply {
                text = label; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                setTextColor(fgCol); gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            setOnClickListener { try { haptic(); onClick() } catch (_: Throwable) {} }
        }
    }

    // ==================== INLINE TTS (Auto-detect + Language Persona) ====================

    private fun renderTtsPanel(container: FrameLayout) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        col.addView(TextView(this).apply {
            text = "Read aloud (TTS)"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(textPrimary); setPadding(0, 0, 0, dp(10))
        })
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply { bottomMargin = dp(16) }
        }
        listOf("auto" to "Auto", "id-ID" to "Indonesia", "en-US" to "English US", "en-GB" to "English UK").forEach { (code, name) ->
            val sel = prefs.ttsLang == code
            langRow.addView(TextView(this).apply {
                text = name; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (sel) actionKeyText else textPrimary); gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(if (sel) accentColor else bgPill); cornerRadius = dp(16).toFloat() }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
                setOnClickListener { haptic(); prefs.ttsLang = code; renderActivePanel() }
            })
        }
        col.addView(langRow)

        val actRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        }
        actRow.addView(TextView(this).apply {
            text = "Baca teks"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(actionKeyText); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(24).toFloat() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(6) }
            setOnClickListener { haptic(); speakCurrentText() }
        })
        actRow.addView(TextView(this).apply {
            text = "Stop"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(textPrimary); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(24).toFloat() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(6) }
            setOnClickListener { haptic(); try { tts?.stop() } catch (_: Throwable) {} }
        })
        col.addView(actRow)
        container.addView(col)
    }

    // ==================== INLINE STT (Auto-detect + Language Dropdown Pills) ====================

    private fun renderSttPanel(container: FrameLayout) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)).apply { bottomMargin = dp(18) }
        }
        listOf("auto" to "Auto", "id-ID" to "ID", "en-US" to "EN-US", "en-GB" to "EN-UK").forEach { (code, name) ->
            val sel = prefs.voiceLang == code
            langRow.addView(TextView(this).apply {
                text = name; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (sel) actionKeyText else textPrimary); gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(if (sel) accentColor else bgPill); cornerRadius = dp(16).toFloat() }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
                setOnClickListener { haptic(); prefs.voiceLang = code; renderActivePanel() }
            })
        }
        col.addView(langRow)

        col.addView(FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(74), dp(74)).apply { bottomMargin = dp(12) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isListeningStt) accentColor else bgPill)
            }
            addView(MonoIconView(this@ClipKeyImeService, "mic", if (isListeningStt) actionKeyText else textPrimary).apply {
                layoutParams = FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER)
            })
            setOnClickListener {
                haptic()
                if (isListeningStt) stopSttRecognizer() else startSttRecognizer()
                renderActivePanel()
            }
        })

        col.addView(TextView(this).apply {
            text = sttStatusText; typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(textSecondary); gravity = Gravity.CENTER
        })
        container.addView(col)
    }

    private fun openVoiceTypingWithPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Izinkan mikrofon untuk Voice Typing", Toast.LENGTH_SHORT).show()
            try {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("request_mic", true)
                })
            } catch (_: Throwable) {}
            return
        }
        switchMode(MODE_STT)
    }

    private fun startSttRecognizer() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra("request_mic", true)
            })
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            launchVoiceIntentFallback()
            return
        }
        try {
            stopSttRecognizer()
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { isListeningStt = true; sttStatusText = "Mendengarkan..."; if (currentMode == MODE_STT) renderActivePanel() }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { sttStatusText = "Memproses..."; if (currentMode == MODE_STT) renderActivePanel() }
                override fun onError(error: Int) { isListeningStt = false; sttStatusText = "Tekan mikrofon untuk mencoba lagi"; if (currentMode == MODE_STT) renderActivePanel() }
                override fun onResults(results: Bundle?) {
                    isListeningStt = false
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (spoken.isNotBlank()) commitKey("$spoken ")
                    sttStatusText = "Selesai • Tekan mikrofon untuk bicara lagi"
                    if (currentMode == MODE_STT) renderActivePanel()
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                if (prefs.voiceLang != "auto") {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.voiceLang)
                }
            }
            sr.startListening(intent)
        } catch (_: Throwable) {
            launchVoiceIntentFallback()
        }
    }

    private fun stopSttRecognizer() {
        try {
            isListeningStt = false
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Throwable) {}
    }

    private fun launchVoiceIntentFallback() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (prefs.voiceLang != "auto") putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.voiceLang)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(this, "Voice typing unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    // ==================== THEME, RESIZE (matching 1000834330.jpg), TRANSLATE ====================

    private fun renderThemePanel(container: FrameLayout) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(12), dp(14), dp(12), dp(12))
        }
        col.addView(TextView(this).apply {
            text = tr("Pilih Tema", "Choose Theme"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(textPrimary); setPadding(0, 0, 0, dp(12))
        })
        val items = listOf(
            Triple("amoled", "Amoled Theme", 0xFF000000.toInt()),
            Triple("dark", "Dark Theme", 0xFF1B1C1E.toInt()),
            Triple("light", "Light Theme", 0xFFECEFF1.toInt()),
            Triple("system", "Auto (Light/Amoled)", 0xFF282A2D.toInt())
        )
        items.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { bottomMargin = dp(8) }
            }
            pair.forEach { (key, title, swatch) ->
                val sel = prefs.themeMode == key || (key == "system" && prefs.themeMode == "auto")
                row.addView(TextView(this).apply {
                    text = if (sel) "✓ $title" else title
                    typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(if (sel) actionKeyText else if (key == "light") 0xFF1F2328.toInt() else Color.WHITE)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(if (sel) accentColor else swatch)
                        cornerRadius = dp(12).toFloat()
                        setStroke(dp(1), if (sel) accentColor else 0x33FFFFFF)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) }
                    setOnClickListener {
                        haptic()
                        prefs.themeMode = key
                        prefs.bgColorOverride = 0
                        prefs.bgColorEnd = 0
                        resolveTheme()
                        applyLayoutMode()
                        updateTopBarNow()
                        renderActivePanel()
                    }
                })
            }
            col.addView(row)
        }
        container.addView(col)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun renderResizePanel(container: FrameLayout) {
        val frame = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val label = TextView(this).apply {
            text = tr(
                "Tinggi: ${prefs.keyboardHeightScale}%  ·  Posisi bawah: ${prefs.keyboardBottomPaddingDp}dp",
                "Height: ${prefs.keyboardHeightScale}%  ·  Bottom offset: ${prefs.keyboardBottomPaddingDp}dp"
            )
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(textSecondary); gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(16))
        }
        fun refreshLabel() {
            label.text = tr(
                "Tinggi: ${prefs.keyboardHeightScale}%  ·  Posisi bawah: ${prefs.keyboardBottomPaddingDp}dp",
                "Height: ${prefs.keyboardHeightScale}%  ·  Bottom offset: ${prefs.keyboardBottomPaddingDp}dp"
            )
        }

        // Top drag bar: drag up/down to RESIZE keyboard height!
        var rStartY = 0f
        var rStartScale = prefs.keyboardHeightScale
        val topHandle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            addView(View(this@ClipKeyImeService).apply {
                background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(4).toFloat() }
                layoutParams = LinearLayout.LayoutParams(dp(54), dp(5)).apply { bottomMargin = dp(2) }
            })
            addView(TextView(this@ClipKeyImeService).apply {
                text = tr("↕ Seret untuk ubah tinggi", "↕ Drag to resize height")
                setTextColor(accentColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f); gravity = Gravity.CENTER
            })
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { rStartY = ev.rawY; rStartScale = prefs.keyboardHeightScale; true }
                    MotionEvent.ACTION_MOVE -> {
                        val delta = ((rStartY - ev.rawY) / dp(4)).toInt()
                        val next = (rStartScale + delta).coerceIn(75, 135)
                        if (next != prefs.keyboardHeightScale) {
                            prefs.keyboardHeightScale = next
                            refreshLabel()
                            applyLayoutMode()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
        frame.addView(topHandle)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(dp(16), dp(30), dp(16), dp(16))
        }
        col.addView(label)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        }
        row.addView(TextView(this).apply {
            text = tr("↺ Reset", "↺ Reset"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(actionKeyText); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(20).toFloat() }
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener {
                haptic()
                prefs.keyboardHeightScale = 100
                prefs.keyboardBottomPaddingDp = 0
                refreshLabel()
                applyLayoutMode()
            }
        })

        // Center MOVE handle: drag up/down to shift keyboard position vertically!
        var mStartY = 0f
        var mStartPad = prefs.keyboardBottomPaddingDp
        val moveHandle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { setMargins(dp(12), 0, dp(12), 0) }
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accentColor) }
            addView(TextView(this@ClipKeyImeService).apply {
                text = "✛"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(actionKeyText); gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { mStartY = ev.rawY; mStartPad = prefs.keyboardBottomPaddingDp; true }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaDp = ((mStartY - ev.rawY) / resources.displayMetrics.density).toInt()
                        val nextPad = (mStartPad + deltaDp).coerceIn(0, 180)
                        if (nextPad != prefs.keyboardBottomPaddingDp) {
                            prefs.keyboardBottomPaddingDp = nextPad
                            refreshLabel()
                            applyLayoutMode()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
        row.addView(moveHandle)

        row.addView(TextView(this).apply {
            text = tr("✓ Selesai", "✓ Done"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(actionKeyText); gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(20).toFloat() }
            setPadding(dp(20), dp(10), dp(20), dp(10))
            setOnClickListener { haptic(); switchMode(MODE_ABC) }
        })
        col.addView(row)
        col.addView(TextView(this).apply {
            text = tr("Seret tombol ✛ ke atas/bawah untuk menggeser posisi keyboard", "Drag ✛ up/down to reposition keyboard")
            setTextColor(textSecondary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0)
        })
        frame.addView(col)
        container.addView(frame)
    }

    private fun acceptWordSuggestion(wordOut: String) {
        val p2 = lastPrev2Word
        val p1 = lastCompletedWord
        replaceLastWordWith("$wordOut ")
        langModel.recordWord(p2, p1, wordOut)
        lastPrev2Word = p1
        lastCompletedWord = wordOut
        lastTypedWord = ""
        activeWordBeforeLen = 0
        activeWordAfterLen = 0
        scheduleTopBarUpdate()
    }

    private fun buildCursorSpannable(content: String, cursorPos: Int, showCursor: Boolean, prefix: String = ""): CharSequence {
        val safePos = cursorPos.coerceIn(0, content.length)
        if (!showCursor) return prefix + content
        val sb = android.text.SpannableStringBuilder()
        if (prefix.isNotEmpty()) sb.append(prefix)
        sb.append(content.substring(0, safePos))
        val cStart = sb.length
        sb.append("|")
        sb.setSpan(
            android.text.style.ForegroundColorSpan(accentColor),
            cStart, cStart + 1,
            android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        sb.setSpan(
            android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
            cStart, cStart + 1,
            android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        sb.append(content.substring(safePos))
        return sb
    }

    private fun refreshClipEditTopBarFields() {
        val activeStroke = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(10).toFloat(); setStroke(dp(1), accentColor) }
        val idleStroke = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(10).toFloat() }
        clipEditTextCursor = clipEditTextCursor.coerceIn(0, clipEditTextBuf.length)
        clipEditShortcutCursor = clipEditShortcutCursor.coerceIn(0, clipEditShortcutBuf.length)

        clipEditTextScroll?.background = if (!clipEditFocusShortcut) activeStroke else idleStroke
        clipEditTextTv?.apply {
            if (clipEditTextBuf.isEmpty()) {
                text = if (!clipEditFocusShortcut) {
                    buildCursorSpannable(tr("Ketik isi clipboard...", "Type clipboard text..."), 0, true)
                } else {
                    tr("Ketik isi clipboard...", "Type clipboard text...")
                }
                setTextColor(textSecondary)
            } else {
                text = buildCursorSpannable(clipEditTextBuf.toString(), clipEditTextCursor, !clipEditFocusShortcut)
                setTextColor(textPrimary)
            }
            if (!clipEditFocusShortcut) {
                post {
                    val lay = layout ?: return@post
                    val sv = clipEditTextScroll ?: return@post
                    val line = lay.getLineForOffset(clipEditTextCursor.coerceIn(0, text.length))
                    val lineTop = lay.getLineTop(line)
                    val lineBottom = lay.getLineBottom(line)
                    val visTop = sv.scrollY
                    val visBottom = visTop + sv.height - sv.paddingTop - sv.paddingBottom
                    if (lineTop < visTop) {
                        sv.smoothScrollTo(0, lineTop)
                    } else if (lineBottom > visBottom && sv.height > 0) {
                        sv.smoothScrollTo(0, (lineBottom - (sv.height - sv.paddingTop - sv.paddingBottom)).coerceAtLeast(0))
                    }
                }
            }
        }
        val scPrefix = "${tr("Shortcut", "Shortcut")}: "
        clipEditShortcutTv?.apply {
            if (clipEditShortcutBuf.isEmpty()) {
                text = if (clipEditFocusShortcut) {
                    buildCursorSpannable(tr("Shortcut opsional (mis. rek)", "Optional shortcut (e.g. addr)"), 0, true)
                } else {
                    tr("Shortcut opsional (mis. rek)", "Optional shortcut (e.g. addr)")
                }
                setTextColor(textSecondary)
            } else {
                text = buildCursorSpannable(clipEditShortcutBuf.toString(), clipEditShortcutCursor, clipEditFocusShortcut, prefix = scPrefix)
                setTextColor(accentColor)
            }
            background = if (clipEditFocusShortcut) activeStroke else idleStroke
        }
    }

    private fun buildInlineClipEditTopBar(bar: LinearLayout) {
        bar.setPadding(dp(8), dp(6), dp(8), dp(6))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // Header row: Edit Clip / PIN / Cancel / Save
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)).apply { bottomMargin = dp(4) }
        }
        hdr.addView(TextView(this).apply {
            text = if (editingClipItem == null) tr("Clip Baru", "New Clip") else tr("Edit Clip", "Edit Clip")
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val pinTv = TextView(this).apply {
            text = if (clipEditPinned) "PIN ✓" else "PIN"
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (clipEditPinned) accentColor else textSecondary)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        pinTv.setOnClickListener {
            haptic()
            clipEditPinned = !clipEditPinned
            pinTv.text = if (clipEditPinned) "PIN ✓" else "PIN"
            pinTv.setTextColor(if (clipEditPinned) accentColor else textSecondary)
        }
        hdr.addView(pinTv)
        hdr.addView(TextView(this).apply {
            text = tr("Batal", "Cancel"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(textSecondary); setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { haptic(); switchMode(MODE_CLIPBOARD) }
        })
        hdr.addView(TextView(this).apply {
            text = tr("Simpan", "Save"); typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(actionKeyText)
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(12).toFloat() }
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener {
                haptic()
                val newText = clipEditTextBuf.toString()
                val newSc = clipEditShortcutBuf.toString().trim()
                if (newText.isBlank()) {
                    Toast.makeText(this@ClipKeyImeService, tr("Isi clip tidak boleh kosong", "Clip text cannot be empty"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (newSc.isNotEmpty() && isDuplicateShortcut(newSc, excludeClipId = editingClipItem?.id.orEmpty())) {
                    Toast.makeText(
                        this@ClipKeyImeService,
                        tr("Shortcut '$newSc' sudah ada! Gunakan shortcut lain.", "Shortcut '$newSc' already exists! Please use another."),
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                val existing = editingClipItem
                if (existing == null) {
                    syncManager.pushClip(newText, newSc, force = true, pinned = clipEditPinned)
                } else {
                    syncManager.updateClip(existing.copy(pinned = clipEditPinned), newText, newSc)
                }
                Toast.makeText(this@ClipKeyImeService, tr("Tersimpan & sync!", "Saved & synced!"), Toast.LENGTH_SHORT).show()
                switchMode(MODE_CLIPBOARD)
            }
        })
        col.addView(hdr)

        // Scrollable & tap-to-cursor Clip Text editor (above real full keyboard!)
        val textScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(88)).apply { bottomMargin = dp(4) }
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        val textField = TextView(this).apply {
            typeface = fontRegular; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            minHeight = dp(70)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        var tfDownX = 0f
        var tfDownY = 0f
        var tfMoved = false
        textField.setOnTouchListener { v, ev ->
            val tv = v as TextView
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tfDownX = ev.x
                    tfDownY = ev.y
                    tfMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.y - tfDownY) > dp(8) || abs(ev.x - tfDownX) > dp(10)) {
                        tfMoved = true
                    }
                    false
                }
                MotionEvent.ACTION_UP -> {
                    if (!tfMoved) {
                        haptic()
                        val wasFocused = !clipEditFocusShortcut
                        clipEditFocusShortcut = false
                        val lay = tv.layout
                        if (lay != null && clipEditTextBuf.isNotEmpty()) {
                            val line = lay.getLineForVertical((ev.y - tv.totalPaddingTop).toInt().coerceAtLeast(0))
                            val rawOff = lay.getOffsetForHorizontal(line, (ev.x - tv.totalPaddingLeft).coerceAtLeast(0f))
                            val adjusted = if (wasFocused && rawOff > clipEditTextCursor) rawOff - 1 else rawOff
                            clipEditTextCursor = adjusted.coerceIn(0, clipEditTextBuf.length)
                        } else {
                            clipEditTextCursor = clipEditTextBuf.length
                        }
                        refreshClipEditTopBarFields()
                    }
                    true
                }
                else -> false
            }
        }
        textScroll.addView(textField)
        clipEditTextScroll = textScroll
        clipEditTextTv = textField
        col.addView(textScroll)

        // Tappable Shortcut input with tap-to-cursor
        val scField = TextView(this).apply {
            typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        scField.setOnTouchListener { v, ev ->
            val tv = v as TextView
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                haptic()
                val wasFocused = clipEditFocusShortcut
                clipEditFocusShortcut = true
                val prefixLen = "${tr("Shortcut", "Shortcut")}: ".length
                val lay = tv.layout
                if (lay != null && clipEditShortcutBuf.isNotEmpty()) {
                    val rawOff = lay.getOffsetForHorizontal(0, (ev.x - tv.totalPaddingLeft).coerceAtLeast(0f))
                    val noPrefix = (rawOff - prefixLen).coerceAtLeast(0)
                    val adjusted = if (wasFocused && noPrefix > clipEditShortcutCursor) noPrefix - 1 else noPrefix
                    clipEditShortcutCursor = adjusted.coerceIn(0, clipEditShortcutBuf.length)
                } else {
                    clipEditShortcutCursor = clipEditShortcutBuf.length
                }
                refreshClipEditTopBarFields()
            }
            true
        }
        clipEditShortcutTv = scField
        col.addView(scField)

        bar.addView(col)
        refreshClipEditTopBarFields()
    }

    private fun buildInlineGifSearchTopBar(bar: LinearLayout) {
        bar.setPadding(dp(6), dp(3), dp(6), dp(3))
        bar.addView(FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bgPill) }
            addView(MonoIconView(this@ClipKeyImeService, "back", textPrimary).apply {
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
            })
            setOnClickListener {
                haptic()
                expressionTab = EXPR_GIF
                switchMode(MODE_EXPRESSION)
            }
        })
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(bgPill)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), accentColor)
            }
            setPadding(dp(12), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(6) }
        }
        pill.addView(MonoIconView(this, "search", textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15))
        })
        val queryTv = TextView(this).apply {
            text = if (gifSearchBuf.isEmpty()) tr("Telusuri Tenor...", "Search Tenor...") else "${gifSearchBuf}|"
            typeface = fontRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(if (gifSearchBuf.isEmpty()) textSecondary else textPrimary)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.START
            setPadding(dp(8), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        gifSearchTextView = queryTv
        pill.addView(queryTv)
        pill.addView(TextView(this).apply {
            text = "✕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(textSecondary)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            setOnClickListener {
                haptic()
                if (gifSearchBuf.isNotEmpty()) {
                    gifSearchBuf.setLength(0)
                    refreshGifSearchField()
                } else {
                    expressionTab = EXPR_GIF
                    switchMode(MODE_EXPRESSION)
                }
            }
        })
        pill.addView(TextView(this).apply {
            text = tr("Cari", "Go")
            typeface = fontMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(actionKeyText)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(14).toFloat() }
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener {
                haptic()
                submitGifSearch()
            }
        })
        bar.addView(pill)
    }

    private fun refreshGifSearchField() {
        val tv = gifSearchTextView ?: return
        tv.text = if (gifSearchBuf.isEmpty()) tr("Telusuri Tenor...", "Search Tenor...") else "${gifSearchBuf}|"
        tv.setTextColor(if (gifSearchBuf.isEmpty()) textSecondary else textPrimary)
    }

    private fun submitGifSearch() {
        val q = gifSearchBuf.toString().trim().ifEmpty { gifCategory }
        gifActiveQuery = q
        gifSearchOpen = false
        tenorResults = emptyList()
        expressionTab = EXPR_GIF
        fetchTenorGifs(q)
        switchMode(MODE_EXPRESSION)
    }

    private fun buildInlineTranslateTopBar(bar: LinearLayout) {
        bar.addView(makeToolbarButton("back") { switchMode(MODE_ABC) })
        val langs = listOf("en" to "English", "id" to "Indonesian", "es" to "Spanish", "ja" to "Japanese", "zh-CN" to "Chinese", "ko" to "Korean")
        bar.addView(TextView(this).apply {
            text = "Detect → $translateTargetName"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(accentColor); background = GradientDrawable().apply { setColor(bgPill); cornerRadius = dp(14).toFloat() }
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                val next = langs[(langs.indexOfFirst { it.first == translateTargetLang }.coerceAtLeast(0) + 1) % langs.size]
                translateTargetLang = next.first; translateTargetName = next.second; updateTopBarNow()
            }
        })
        val preview = TextView(this).apply {
            text = translatePreview.ifBlank { "Type here to translate" }; typeface = fontRegular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(textSecondary); maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) }
        }
        bar.addView(preview)
        bar.addView(TextView(this).apply {
            text = "Go"; typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(actionKeyText); background = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(14).toFloat() }
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { translateCurrentText(preview) }
        })
    }

    private fun translateCurrentText(preview: TextView) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(500, 0)?.toString()?.trim().orEmpty()
        if (before.isEmpty()) { preview.text = "No text"; return }
        preview.text = "Translating..."
        val target = translateTargetLang
        netExec.execute {
            try {
                val enc = URLEncoder.encode(before, "UTF-8")
                val conn = (URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$target&dt=t&q=$enc").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000; readTimeout = 5000; setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() }).getJSONArray(0)
                val sb = StringBuilder()
                for (i in 0 until arr.length()) sb.append(arr.getJSONArray(i).getString(0))
                val out = sb.toString()
                mainHandler.post {
                    try {
                        ic.deleteSurroundingText(before.length, 0); ic.commitText(out, 1)
                        translatePreview = out; preview.text = out
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {
                mainHandler.post { preview.text = "Translate failed" }
            }
        }
    }

    // ==================== INPUT HELPERS ====================

    private fun commitKey(text: String) {
        if (currentMode == MODE_GIF_SEARCH) {
            gifSearchBuf.append(text)
            refreshGifSearchField()
            return
        }
        if (currentMode == MODE_CLIP_EDIT) {
            if (clipEditFocusShortcut) {
                val pos = clipEditShortcutCursor.coerceIn(0, clipEditShortcutBuf.length)
                clipEditShortcutBuf.insert(pos, text)
                clipEditShortcutCursor = pos + text.length
            } else {
                val pos = clipEditTextCursor.coerceIn(0, clipEditTextBuf.length)
                clipEditTextBuf.insert(pos, text)
                clipEditTextCursor = pos + text.length
            }
            refreshClipEditTopBarFields()
            return
        }
        try {
            val ic = currentInputConnection ?: return
            ic.commitText(text, 1)
            if (text.length == 1 && (text[0].isLetterOrDigit() || text[0] == '_')) {
                lastTypedWord += text
            } else {
                lastTypedWord = ""
            }
            if (text.endsWith(".") || text.endsWith("!") || text.endsWith("?")) updateAutoCapitalization()
            scheduleTopBarUpdate()
        } catch (_: Throwable) {}
    }

    private fun replaceLastWordWithClip(item: ClipboardItem) {
        syncManager.loadFullText(item) { full -> replaceLastWordWith(full) }
    }

    private fun replaceLastWordWith(replacement: String) {
        try {
            val ic = currentInputConnection ?: return
            val delBefore = if (activeWordBeforeLen > 0) activeWordBeforeLen else lastTypedWord.length
            val delAfter = activeWordAfterLen
            if (delBefore > 0 || delAfter > 0) ic.deleteSurroundingText(delBefore, delAfter)
            val afterChar = ic.getTextAfterCursor(1, 0)?.toString().orEmpty()
            val finalText = if (replacement.endsWith(" ") && afterChar == " ") replacement.dropLast(1) else replacement
            undoStack.addLast(finalText)
            if (undoStack.size > 15) undoStack.removeFirst()
            ic.commitText(finalText, 1)
            lastTypedWord = ""
            activeWordBeforeLen = 0
            activeWordAfterLen = 0
            scheduleTopBarUpdate()
        } catch (_: Throwable) {}
    }

    private fun handleSpaceTap() {
        val now = SystemClock.uptimeMillis()
        if (prefs.doubleSpacePeriod && now - lastSpaceTapTime < 350L && lastTypedWord.isEmpty()) {
            try {
                val ic = currentInputConnection ?: return
                val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
                if (before.endsWith(" ") && !before.endsWith("  ")) {
                    ic.deleteSurroundingText(1, 0); ic.commitText(". ", 1)
                    updateAutoCapitalization(); lastSpaceTapTime = 0L; return
                }
            } catch (_: Throwable) {}
        }
        lastSpaceTapTime = now
        val finished = lastTypedWord.trim()
        if (finished.isNotEmpty()) {
            langModel.recordWord(lastPrev2Word, lastCompletedWord, finished)
            lastPrev2Word = lastCompletedWord
            lastCompletedWord = finished
        }
        commitKey(" ")
    }

    private fun handleEnterAction() {
        if (currentMode == MODE_GIF_SEARCH) {
            submitGifSearch()
            return
        }
        if (currentMode == MODE_CLIP_EDIT) {
            if (!clipEditFocusShortcut) {
                val pos = clipEditTextCursor.coerceIn(0, clipEditTextBuf.length)
                clipEditTextBuf.insert(pos, "\n")
                clipEditTextCursor = pos + 1
                refreshClipEditTopBarFields()
            }
            return
        }
        try {
            val ic = currentInputConnection ?: return
            if (shouldEnterInsertNewline()) {
                ic.commitText("\n", 1)
            } else {
                when (currentImeAction) {
                    EditorInfo.IME_ACTION_SEARCH -> {
                        if (!ic.performEditorAction(EditorInfo.IME_ACTION_SEARCH)) {
                            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                        }
                    }
                    EditorInfo.IME_ACTION_GO,
                    EditorInfo.IME_ACTION_NEXT,
                    EditorInfo.IME_ACTION_DONE,
                    EditorInfo.IME_ACTION_SEND -> {
                        if (!ic.performEditorAction(currentImeAction)) {
                            ic.commitText("\n", 1)
                        }
                    }
                    else -> ic.commitText("\n", 1)
                }
            }
            lastTypedWord = ""
            scheduleTopBarUpdate()
        } catch (_: Throwable) {}
    }

    private fun performDelete() {
        if (currentMode == MODE_GIF_SEARCH) {
            if (gifSearchBuf.isNotEmpty()) {
                gifSearchBuf.deleteCharAt(gifSearchBuf.length - 1)
                refreshGifSearchField()
            }
            return
        }
        if (currentMode == MODE_CLIP_EDIT) {
            if (clipEditFocusShortcut) {
                val pos = clipEditShortcutCursor.coerceIn(0, clipEditShortcutBuf.length)
                if (pos > 0) {
                    clipEditShortcutBuf.deleteCharAt(pos - 1)
                    clipEditShortcutCursor = pos - 1
                    refreshClipEditTopBarFields()
                }
            } else {
                val pos = clipEditTextCursor.coerceIn(0, clipEditTextBuf.length)
                if (pos > 0) {
                    clipEditTextBuf.deleteCharAt(pos - 1)
                    clipEditTextCursor = pos - 1
                    refreshClipEditTopBarFields()
                }
            }
            return
        }
        try {
            val ic = currentInputConnection ?: return
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) { undoStack.addLast(selected.toString()); ic.commitText("", 1) }
            else ic.deleteSurroundingText(1, 0)
            if (lastTypedWord.isNotEmpty()) lastTypedWord = lastTypedWord.dropLast(1)
            scheduleTopBarUpdate()
        } catch (_: Throwable) {}
    }

    private fun deletePreviousWord() {
        try {
            val ic = currentInputConnection ?: return
            val before = ic.getTextBeforeCursor(40, 0)?.toString().orEmpty()
            if (before.isEmpty()) return
            val idx = before.trimEnd().lastIndexOf(' ')
            val count = if (idx >= 0) before.length - idx - 1 else before.length
            if (count > 0) ic.deleteSurroundingText(count, 0)
            lastTypedWord = ""
        } catch (_: Throwable) {}
    }

    private fun performUndo() {
        try {
            val ic = currentInputConnection ?: return
            if (!ic.performContextMenuAction(android.R.id.undo)) {
                undoStack.removeLastOrNull()?.let { ic.commitText(it, 1) }
            }
        } catch (_: Throwable) {}
    }

    private fun performContextMenuAction(actionId: Int) {
        try { currentInputConnection?.performContextMenuAction(actionId) } catch (_: Throwable) {}
    }

    private fun updateAutoCapitalization() {
        if (!prefs.autoCapitalization) return
        try {
            val ic = currentInputConnection ?: return
            val newShifted = ic.getCursorCapsMode(currentInputType) != 0
            if (newShifted != shifted && !capsLock) {
                shifted = newShifted
                if (currentMode == MODE_ABC) refreshShiftVisuals()
            }
        } catch (_: Throwable) {}
    }

    private fun toggleLanguage() {
        val langs = prefs.enabledLanguages.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (langs.size > 1) {
            prefs.activeLanguage = langs[(langs.indexOf(prefs.activeLanguage) + 1) % langs.size]
            renderActivePanel()
        } else {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showInputMethodPicker()
        }
    }

    private fun speakCurrentText() {
        try {
            if (!ttsReady) return
            val ic = currentInputConnection ?: return
            val txt = ic.getSelectedText(0)?.toString() ?: ic.getTextBeforeCursor(500, 0)?.toString().orEmpty()
            if (txt.isNotBlank()) {
                applyTtsSettings(txt)
                tts?.speak(txt, TextToSpeech.QUEUE_FLUSH, null, "clipkey_tts")
            }
        } catch (_: Throwable) {}
    }

    private fun openAutofillSettings() {
        try { startActivity(Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) } catch (_: Throwable) {}
    }

    private fun openSettingsActivity() {
        try { startActivity(Intent(this, MainActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) } catch (_: Throwable) {}
    }

    // ==================== MULTI-ROW ALT POPUP & SAFE PREVIEW ====================

    private fun showKeyPreview(anchor: View, label: String) {
        if (anchor.windowToken == null || !anchor.isAttachedToWindow) return
        try {
            val strokeColor = if (isDarkTheme()) 0x66FFFFFF else 0x44000000
            val tv = previewTextView ?: TextView(this).apply {
                typeface = fontMedium; setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                gravity = Gravity.CENTER; elevation = dp(10).toFloat()
            }.also { previewTextView = it }
            tv.text = label
            tv.setTextColor(textPrimary)
            tv.background = GradientDrawable().apply { setColor(bgKey); cornerRadius = dp(12).toFloat(); setStroke(dp(1), strokeColor) }
            val w = dp(52); val h = dp(56)
            val popup = previewPopup ?: PopupWindow(tv, w, h, false).apply {
                isTouchable = false
                isFocusable = false
                isClippingEnabled = false
                inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) isAttachedInDecor = false
                elevation = dp(10).toFloat()
            }.also { previewPopup = it }
            val loc = IntArray(2)
            anchor.getLocationInWindow(loc)
            val screenLoc = IntArray(2)
            anchor.getLocationOnScreen(screenLoc)
            val screenW = (anchor.rootView?.width ?: resources.displayMetrics.widthPixels).coerceAtLeast(w + dp(8))
            val x = (loc[0] + (anchor.width - w) / 2).coerceIn(dp(4), (screenW - w - dp(4)).coerceAtLeast(dp(4)))
            // Allow negative window-Y so preview floats cleanly ABOVE the key & top toolbar (clamped to physical screen top only!)
            val minWinY = -(screenLoc[1] - loc[1]) + dp(4)
            val y = (loc[1] - h - dp(8)).coerceAtLeast(minWinY)
            if (popup.isShowing) popup.update(x, y, w, h) else popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            mainHandler.removeCallbacks(previewAutoHideRunnable)
            mainHandler.postDelayed(previewAutoHideRunnable, 750L)
        } catch (_: Throwable) { safeDismissPopup(previewPopup) }
    }

    private fun showAltPopup(anchor: View, alts: List<String>) {
        if (anchor.windowToken == null || !anchor.isAttachedToWindow || alts.isEmpty()) return
        try {
            val loc = IntArray(2)
            anchor.getLocationInWindow(loc)
            val screenLoc = IntArray(2)
            anchor.getLocationOnScreen(screenLoc)
            val winW = (anchor.rootView?.width ?: resources.displayMetrics.widthPixels).coerceAtLeast(1)
            val keyCenterX = loc[0] + anchor.width / 2f
            // Screen-space anchor matches event.rawX / event.rawY on Android IME windows!
            altAnchorCenterX = screenLoc[0] + anchor.width / 2f
            altAnchorCenterY = screenLoc[1] + anchor.height / 2f
            altDragUnlocked = false

            val maxCols = if (alts.size > 5) 5 else alts.size
            val cols = maxCols.coerceAtLeast(1)
            val rows = ((alts.size - 1) / cols) + 1
            val ratio = keyCenterX / winW.toFloat()

            // Screen divided into 3 zones: LEFT (<0.35), CENTER (0.35..0.65), RIGHT (>0.65)
            val zone = when {
                ratio < 0.35f -> 0 // LEFT: default at bottom-left, others right & above
                ratio > 0.65f -> 2 // RIGHT: default at bottom-right, others left & above
                else -> 1          // CENTER: default at bottom-center, others left/right & above
            }
            altZone = zone
            altCols = cols
            altRows = rows

            // Build 2D grid (rows x cols) from BOTTOM row upward!
            val matrix: Array<Array<String?>> = Array(rows) { arrayOfNulls<String?>(cols) }
            val defaultRow = rows - 1
            val bottomRowFill = alts.size.coerceAtMost(cols)
            val defaultCol = when (zone) {
                0 -> 0
                2 -> cols - 1
                else -> (bottomRowFill / 2).coerceIn(0, cols - 1)
            }

            // Place default char (alts[0] = top-right hint / superscript) in its zone's bottom anchor cell
            matrix[defaultRow][defaultCol] = alts[0]
            var nextAlt = 1

            // Fill remaining cells on BOTTOM row first (moving outward from default)
            when (zone) {
                0 -> {
                    for (c in 1 until cols) if (nextAlt < alts.size) matrix[defaultRow][c] = alts[nextAlt++]
                }
                2 -> {
                    for (c in cols - 2 downTo 0) if (nextAlt < alts.size) matrix[defaultRow][c] = alts[nextAlt++]
                }
                else -> {
                    // Alternate left & right around center default for natural Gboard balance
                    var dist = 1
                    while (nextAlt < alts.size && (defaultCol - dist >= 0 || defaultCol + dist < cols)) {
                        if (defaultCol - dist >= 0 && nextAlt < alts.size) matrix[defaultRow][defaultCol - dist] = alts[nextAlt++]
                        if (defaultCol + dist < cols && nextAlt < alts.size) matrix[defaultRow][defaultCol + dist] = alts[nextAlt++]
                        dist++
                    }
                }
            }

            // Fill UPPER row(s) going upward from row defaultRow-1 down to 0
            for (r in defaultRow - 1 downTo 0) {
                when (zone) {
                    2 -> {
                        for (c in cols - 1 downTo 0) if (nextAlt < alts.size) matrix[r][c] = alts[nextAlt++]
                    }
                    else -> {
                        for (c in 0 until cols) if (nextAlt < alts.size) matrix[r][c] = alts[nextAlt++]
                    }
                }
            }

            // Flatten populated cells into activeAltChars + altRowSlots lookup matrix
            val flatChars = mutableListOf<String>()
            val slotsList = mutableListOf<List<Int>>()
            var defFlatIdx = 0
            for (r in 0 until rows) {
                val rSlots = mutableListOf<Int>()
                for (c in 0 until cols) {
                    val ch = matrix[r][c]
                    if (ch != null) {
                        val idx = flatChars.size
                        flatChars.add(ch)
                        rSlots.add(idx)
                        if (r == defaultRow && c == defaultCol) defFlatIdx = idx
                    } else {
                        rSlots.add(-1)
                    }
                }
                slotsList.add(rSlots)
            }

            activeAltChars = flatChars
            altRowSlots = slotsList
            altDefaultRow = defaultRow
            altDefaultCol = defaultCol
            altDefaultIndex = defFlatIdx
            selectedAltIndex = defFlatIdx

            val cellW = dp(42)
            val cellH = dp(44)
            val pad = dp(8)
            val gap = dp(3)
            altCellWPx = cellW
            altCellHPx = cellH
            altPadPx = pad
            altGapPx = gap

            val strokeColor = if (isDarkTheme()) 0x66FFFFFF else 0x44000000
            val grid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                elevation = dp(14).toFloat()
            }
            altGridLayout = grid
            grid.setPadding(pad, pad, pad, pad)
            grid.background = GradientDrawable().apply {
                setColor(if (isDarkTheme()) 0xFF2D2F31.toInt() else Color.WHITE)
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), strokeColor)
            }
            altCellViews.clear()
            altRowViews.clear()

            for (r in 0 until rows) {
                val rowView = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                for (c in 0 until cols) {
                    val mappedIdx = slotsList[r][c]
                    if (mappedIdx >= 0) {
                        val ch = flatChars[mappedIdx]
                        val isDef = (mappedIdx == altDefaultIndex)
                        val cell = TextView(this).apply {
                            text = when (ch) { "EMOJI" -> "😀"; "SETTINGS" -> "⚙"; else -> ch }
                            typeface = fontMedium
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (ch.length > 2) 15f else 21f)
                            setTextColor(if (isDef) actionKeyText else textPrimary)
                            gravity = Gravity.CENTER
                            includeFontPadding = false
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(if (isDef) accentColor else Color.TRANSPARENT)
                            }
                            layoutParams = LinearLayout.LayoutParams(cellW, cellH).apply {
                                if (c < cols - 1) marginEnd = gap
                            }
                        }
                        altCellViews.add(cell)
                        rowView.addView(cell)
                    } else {
                        // Empty invisible spacer to keep columns strictly aligned vertically!
                        rowView.addView(View(this).apply {
                            layoutParams = LinearLayout.LayoutParams(cellW, cellH).apply {
                                if (c < cols - 1) marginEnd = gap
                            }
                        })
                    }
                }
                altRowViews.add(rowView)
                grid.addView(rowView)
            }

            val estW = pad * 2 + cols * cellW + (cols - 1) * gap
            val estH = pad * 2 + rows * cellH
            safeDismissPopup(altPopup)
            val popup = PopupWindow(grid, estW, estH, false).apply {
                isTouchable = false
                isFocusable = false
                isClippingEnabled = false
                inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) isAttachedInDecor = false
                elevation = dp(14).toFloat()
            }
            altPopup = popup

            // Align default cell's horizontal center directly above the pressed key's center!
            val defCellCenterOffsetInPopup = pad + defaultCol * (cellW + gap) + cellW / 2
            val rawX = (keyCenterX - defCellCenterOffsetInPopup).toInt()
            val x = rawX.coerceIn(dp(6), (winW - estW - dp(6)).coerceAtLeast(dp(6)))
            // Allow negative window-Y so popup floats ABOVE the pressed key & top toolbar (clamped to physical screen top only!)
            val minWinY = -(screenLoc[1] - loc[1]) + dp(4)
            val y = (loc[1] - estH - dp(8)).coerceAtLeast(minWinY)
            // Store exact SCREEN-space popup origin so event.rawX / event.rawY hit-test EVERY row to the pixel!
            altPopupX = screenLoc[0] + (x - loc[0])
            altPopupY = screenLoc[1] + (y - loc[1])
            altPopupW = estW
            altPopupH = estH

            popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        } catch (_: Throwable) { safeDismissPopup(altPopup); activeAltChars = emptyList() }
    }

    private fun highlightAltOption(selectedIdx: Int) {
        altCellViews.forEachIndexed { idx, tv ->
            val isSel = idx == selectedIdx
            tv.setTextColor(if (isSel) actionKeyText else textPrimary)
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isSel) accentColor else Color.TRANSPARENT)
            }
        }
    }

    private fun isDarkTheme(): Boolean =
        (Color.red(bgPanel) * 0.299 + Color.green(bgPanel) * 0.587 + Color.blue(bgPanel) * 0.114) < 128.0

    private fun safeDismissPopup(popup: PopupWindow?) {
        try { if (popup != null && popup.isShowing) popup.dismiss() } catch (_: Throwable) {}
    }

    private fun keyBg(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(6).toFloat() }

    private fun blendPressed(color: Int) = Color.argb(
        Color.alpha(color), (Color.red(color) + 32).coerceAtMost(255),
        (Color.green(color) + 32).coerceAtMost(255), (Color.blue(color) + 32).coerceAtMost(255)
    )

    private fun haptic() {
        if (!prefs.vibration) return
        try {
            val v = vibrator
            if (v != null && v.hasVibrator()) {
                val ms = prefs.vibrationStrengthMs.toLong().coerceIn(5L, 60L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                else @Suppress("DEPRECATION") v.vibrate(ms)
            } else {
                rootFrame?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        } catch (_: Throwable) {}
    }

    private fun playKeySound() {
        if (!prefs.soundEnabled) return
        try { audioManager?.playSoundEffect(AudioManager.FX_KEY_CLICK, (prefs.soundVolume / 100f).coerceIn(0f, 1f)) } catch (_: Throwable) {}
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
