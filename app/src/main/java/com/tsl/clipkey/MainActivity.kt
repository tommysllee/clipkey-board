package com.tsl.clipkey

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var syncManager: ClipboardSyncManager
    private lateinit var langModel: LanguageModelManager
    private lateinit var content: LinearLayout
    private lateinit var headerTitle: TextView
    private lateinit var backBtn: TextView

    private var cachedClips: List<ClipboardItem> = emptyList()
    private var cachedDict: List<DictEntry> = emptyList()

    private enum class Screen {
        ROOT, LANGUAGES, PREFERENCES, THEME, VOICE, CLIPBOARD, DICTIONARY, TOOLBAR, PRIVACY
    }

    private var currentScreen = Screen.ROOT
    private var backCallback: OnBackPressedCallback? = null
    private var previewInputRef: EditText? = null
    private var lastRenderedLang: String = ""

    private val prefsChangeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "active_language") {
            runOnUiThread {
                val cur = prefs.activeLanguage
                if (cur != lastRenderedLang) {
                    lastRenderedLang = cur
                    previewInputRef?.hint = tr("Ketik di sini untuk preview keyboard...", "Type here to preview keyboard...")
                    renderScreen(currentScreen)
                }
            }
        }
    }

    private fun tr(id: String, en: String): String = if (prefs.activeLanguage == "id") id else en

    private val micPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Toast.makeText(this, if (granted) "Izin mikrofon aktif!" else "Izin mikrofon ditolak", Toast.LENGTH_SHORT).show()
    }

    @Suppress("DEPRECATION")
    private val signInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(res.data)
        try {
            val acc = task.result
            val idToken = acc?.idToken ?: run {
                Toast.makeText(this, "Token Google tidak ditemukan", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val cred = GoogleAuthProvider.getCredential(idToken, null)
            FirebaseAuth.getInstance().signInWithCredential(cred)
                .addOnSuccessListener {
                    Toast.makeText(this, "Login berhasil: ${acc.email}", Toast.LENGTH_SHORT).show()
                    startCloudListeners()
                    renderScreen(currentScreen)
                }
                .addOnFailureListener { e ->
                    Toast.makeText(this, "Login Firebase gagal: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                }
        } catch (e: Exception) {
            Toast.makeText(this, "Google Sign-In gagal: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        syncManager = ClipboardSyncManager(this)
        langModel = LanguageModelManager(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111111"))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(10))
            setBackgroundColor(Color.parseColor("#181818"))
        }
        backBtn = TextView(this).apply {
            text = "←"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(6), dp(2), dp(14), dp(2))
            setOnClickListener { renderScreen(Screen.ROOT) }
        }
        headerTitle = TextView(this).apply {
            text = "ClipKey Settings"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(backBtn)
        bar.addView(headerTitle)
        root.addView(bar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(92))
        }
        scroll.addView(content)
        root.addView(scroll)

        // Inline collapsible keyboard preview input bar (toggled by floating keyboard button)
        val previewBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1D1F21"))
            setPadding(dp(12), dp(8), dp(8), dp(8))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val previewInput = EditText(this).apply {
            hint = tr("Ketik di sini untuk preview keyboard...", "Type here to preview keyboard...")
            setHintTextColor(Color.parseColor("#9AA0A6"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setBackgroundColor(Color.TRANSPARENT)
            maxLines = 3
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewInputRef = previewInput
        val closePreviewBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#9AA0A6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        previewBar.addView(previewInput)
        previewBar.addView(closePreviewBtn)
        root.addView(previewBar, 1)

        val outer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        outer.addView(root)

        // Persistent bottom-right floating Keyboard Preview button (visible on Settings & ALL subpages!)
        val kbFab = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2EBD85"))
                cornerRadius = dp(16).toFloat()
            }
            elevation = dp(8).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(54), dp(54), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(20), dp(22))
            }
            addView(MonoIconView(this@MainActivity, "keyboard", Color.parseColor("#101314")).apply {
                layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
            })
            setOnClickListener {
                previewBar.visibility = View.VISIBLE
                previewInput.requestFocus()
                previewInput.postDelayed({
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(previewInput, InputMethodManager.SHOW_IMPLICIT)
                }, 80L)
            }
        }
        closePreviewBtn.setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(previewInput.windowToken, 0)
            previewBar.visibility = View.GONE
        }
        outer.addView(kbFab)

        setContentView(outer)
        lastRenderedLang = prefs.activeLanguage
        try {
            getSharedPreferences("clipkey_prefs", Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(prefsChangeListener)
        } catch (_: Throwable) {}
        startCloudListeners()
        renderScreen(Screen.ROOT)

        val cb = object : OnBackPressedCallback(currentScreen != Screen.ROOT) {
            override fun handleOnBackPressed() {
                if (currentScreen != Screen.ROOT) {
                    renderScreen(Screen.ROOT)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        backCallback = cb
        onBackPressedDispatcher.addCallback(this, cb)

        if (intent?.getBooleanExtra("request_mic", false) == true) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("request_mic", false)) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onResume() {
        super.onResume()
        val cur = prefs.activeLanguage
        if (cur != lastRenderedLang) {
            lastRenderedLang = cur
            previewInputRef?.hint = tr("Ketik di sini untuk preview keyboard...", "Type here to preview keyboard...")
            renderScreen(currentScreen)
        }
    }

    override fun onDestroy() {
        try {
            getSharedPreferences("clipkey_prefs", Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(prefsChangeListener)
        } catch (_: Throwable) {}
        langModel.forcePushIfDirty()
        langModel.stopListening()
        syncManager.stopListening()
        super.onDestroy()
    }

    private fun startCloudListeners() {
        syncManager.startListeningClips(
            onUpdate = { items ->
                cachedClips = items
                runOnUiThread { if (currentScreen == Screen.CLIPBOARD || currentScreen == Screen.ROOT) renderScreen(currentScreen) }
            },
            onError = {}
        )
        langModel.startListening { runOnUiThread { if (currentScreen == Screen.PRIVACY) renderScreen(Screen.PRIVACY) } }
        syncManager.startListeningDictionary { entries ->
            cachedDict = entries
            runOnUiThread { if (currentScreen == Screen.DICTIONARY) renderScreen(currentScreen) }
        }
    }

    private fun renderScreen(s: Screen) {
        currentScreen = s
        backCallback?.isEnabled = (s != Screen.ROOT)
        content.removeAllViews()
        backBtn.visibility = if (s == Screen.ROOT) View.GONE else View.VISIBLE
        headerTitle.text = when (s) {
            Screen.ROOT -> tr("Pengaturan ClipKey", "ClipKey Settings")
            Screen.LANGUAGES -> tr("Bahasa", "Languages")
            Screen.PREFERENCES -> tr("Preferensi", "Preferences")
            Screen.THEME -> tr("Tema", "Theme")
            Screen.VOICE -> tr("Dikte suara & TTS", "Voice typing & TTS")
            Screen.CLIPBOARD -> tr("Clipboard (Tanpa batas)", "Clipboard (Unlimited)")
            Screen.DICTIONARY -> tr("Kamus & Pintasan", "Dictionary & Shortcuts")
            Screen.TOOLBAR -> tr("Ikon toolbar", "Toolbar icons")
            Screen.PRIVACY -> tr("Privasi & Tentang", "Privacy & About")
        }
        when (s) {
            Screen.ROOT -> buildRoot()
            Screen.LANGUAGES -> buildLanguages()
            Screen.PREFERENCES -> buildPreferences()
            Screen.THEME -> buildTheme()
            Screen.VOICE -> buildVoice()
            Screen.CLIPBOARD -> buildClipboard()
            Screen.DICTIONARY -> buildDictionary()
            Screen.TOOLBAR -> buildToolbar()
            Screen.PRIVACY -> buildPrivacy()
        }
    }

    private fun buildRoot() {
        addSectionTitle(tr("Persiapan Cepat", "Quick Setup"))
        addMenuRow(tr("1. Aktifkan ClipKey di Pengaturan Sistem", "1. Enable ClipKey in System Settings"), tr("Nyalakan keyboard ClipKey", "Turn on ClipKey keyboard")) {
            try { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) } catch (_: Exception) {}
        }
        addMenuRow(tr("2. Pilih ClipKey sebagai Keyboard", "2. Switch Keyboard to ClipKey"), tr("Jadikan ClipKey metode input aktif", "Choose ClipKey as active input method")) {
            try { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() } catch (_: Exception) {}
        }

        addSectionTitle(tr("Akun Google & Sinkronisasi Cloud", "Google Account & Cloud Sync"))
        if (syncManager.isSignedIn()) {
            addMenuRow(tr("Masuk sebagai: ", "Signed in: ") + (syncManager.userEmail() ?: ""), tr("${cachedClips.size} clip tersinkron · Ketuk untuk keluar", "${cachedClips.size} clips synced · Tap to Sign Out")) {
                AlertDialog.Builder(this)
                    .setTitle("Sign out?")
                    .setMessage("Data clipboard tetap tersimpan aman di Firebase.")
                    .setPositiveButton("Sign out") { _, _ ->
                        FirebaseAuth.getInstance().signOut()
                        @Suppress("DEPRECATION")
                        GoogleSignIn.getClient(this, GoogleSignInOptions.DEFAULT_SIGN_IN).signOut()
                        renderScreen(Screen.ROOT)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        } else {
            addMenuRow(tr("Masuk dengan Google", "Sign in with Google"), tr("Sinkronisasi clipboard tanpa batas real-time via Firestore", "Real-time unlimited clipboard sync via Firestore")) {
                startGoogleSignIn()
            }
        }

        addSectionTitle(tr("Pengaturan", "Settings"))
        addMenuRow(tr("Bahasa", "Languages"), if (prefs.activeLanguage == "id") "Indonesia" else "English (US)") { renderScreen(Screen.LANGUAGES) }
        addMenuRow(tr("Preferensi", "Preferences"), tr("Baris angka, ukuran font, getar, tekan lama", "Number row, font size, vibration, long press")) { renderScreen(Screen.PREFERENCES) }
        addMenuRow(tr("Tema", "Theme"), "Amoled Theme, Dark Theme, Light Theme, Auto (Light/Amoled)") { renderScreen(Screen.THEME) }
        addMenuRow(tr("Dikte suara & TTS", "Voice typing & TTS"), tr("Izin mikrofon, bahasa & suara Baca Keras", "Mic permission, Read Aloud language & voice")) { renderScreen(Screen.VOICE) }
        addMenuRow(tr("Clipboard", "Clipboard"), tr("${cachedClips.size} item · Tanpa batas clip & karakter + pintasan", "${cachedClips.size} items · Unlimited count & chars + shortcuts")) { renderScreen(Screen.CLIPBOARD) }
        addMenuRow(tr("Kamus & Pintasan", "Dictionary"), tr("${cachedDict.size} frasa pintasan pribadi", "${cachedDict.size} personal shortcut phrases")) { renderScreen(Screen.DICTIONARY) }
        addMenuRow(tr("Ikon toolbar", "Toolbar icons"), tr("Atur ikon bilah atas (maks 5)", "Customize top strip icons (max 5)")) { renderScreen(Screen.TOOLBAR) }
        addMenuRow(tr("Privasi & Tentang", "Privacy & About"), "ClipKey v2.6.24 (versionCode 36)") { renderScreen(Screen.PRIVACY) }
    }

    @Suppress("DEPRECATION")
    private fun startGoogleSignIn() {
        try {
            val webClientId = getString(resources.getIdentifier("default_web_client_id", "string", packageName))
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(webClientId)
                .requestEmail()
                .build()
            signInLauncher.launch(GoogleSignIn.getClient(this, gso).signInIntent)
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal memulai Google Sign-In: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun buildLanguages() {
        addSectionTitle(tr("Pilih Bahasa Antarmuka (2 Pilihan)", "Choose UI Language (2 Options)"))
        val langs = listOf("id" to "Indonesia", "en" to "English (US)")
        langs.forEach { (code, label) ->
            val sel = prefs.activeLanguage == code
            addMenuRow(
                if (sel) "✓ $label" else label,
                if (sel) tr("Aktif saat ini", "Currently active") else tr("Ketuk untuk memilih", "Tap to select")
            ) {
                prefs.activeLanguage = code
                renderScreen(Screen.LANGUAGES)
            }
        }
        addSectionTitle(tr("Tombol", "Keys"))
        addSwitchRow(tr("Tampilkan tombol ganti bahasa", "Show language switch key"), tr("Tombol bola dunia di baris bawah", "Globe key on bottom row"), prefs.showLanguageSwitchKey) { prefs.showLanguageSwitchKey = it }
    }

    private fun buildPreferences() {
        addSectionTitle(tr("Tombol", "Keys"))
        addSwitchRow(tr("Baris angka", "Number row"), tr("Selalu tampilkan angka di atas huruf", "Always show numbers above letters"), prefs.showNumberRow) { prefs.showNumberRow = it }
        addSwitchRow(tr("Baris angka untuk kata sandi", "Number row for passwords"), tr("Tampilkan angka di kolom kata sandi", "Show numbers on password inputs"), prefs.showNumberRowForPasswords) { prefs.showNumberRowForPasswords = it }
        addSwitchRow(tr("Tombol emoji", "Show emoji switch key"), tr("Menggantikan tombol bola dunia di baris bawah", "Replaces globe key on bottom row"), prefs.showEmojiKey) { prefs.showEmojiKey = it }
        addSwitchRow(tr("Tombol koma", "Show comma key"), tr("Koma di sebelah ?123", "Comma beside ?123"), prefs.showCommaKey) { prefs.showCommaKey = it }
        addSwitchRow(tr("Tombol titik", "Show period key"), tr("Titik di sebelah Enter", "Period beside Enter"), prefs.showPeriodKey) { prefs.showPeriodKey = it }
        addSwitchRow(tr("Tekan lama untuk simbol", "Long press for symbols"), tr("Tampilkan petunjuk simbol & popup karakter", "Show hint chars & alternate popup"), prefs.showSymbolHints) { prefs.showSymbolHints = it }

        addSectionTitle(tr("Tampilan", "Appearance"))
        addMenuRow(tr("Ukuran font", "Font size"), tr("${prefs.fontSizeSp} sp (ketuk untuk ubah)", "${prefs.fontSizeSp} sp (tap to cycle)")) {
            val sizes = listOf(18, 20, 22, 24, 26, 28)
            prefs.fontSizeSp = sizes[(sizes.indexOf(prefs.fontSizeSp) + 1) % sizes.size]
            renderScreen(Screen.PREFERENCES)
        }
        addMenuRow(tr("Tinggi keyboard", "Keyboard height"), tr("${prefs.keyboardHeightScale}% (ketuk untuk ubah)", "${prefs.keyboardHeightScale}% (tap to cycle)")) {
            val scales = listOf(88, 95, 100, 108, 115, 125)
            prefs.keyboardHeightScale = scales[(scales.indexOf(prefs.keyboardHeightScale) + 1) % scales.size]
            renderScreen(Screen.PREFERENCES)
        }

        addSectionTitle(tr("Tata Letak & Gestur", "Layout & Gestures"))
        addSwitchRow(tr("Bilah saran", "Show suggestion strip"), tr("Toolbar atas dan ekspansi pintasan", "Top toolbar and shortcut expansions"), prefs.showSuggestionStrip) { prefs.showSuggestionStrip = it }
        addSwitchRow(tr("Saran kata berikutnya", "Next-word suggestions"), tr("Prediksi kata berikutnya setelah spasi/klik kata", "Predict next word after space or tapping a word"), prefs.nextWordSuggestions) { prefs.nextWordSuggestions = it }
        addSwitchRow(tr("Spasi ganda jadi titik", "Double-space period"), tr("Ketuk spasi dua kali untuk '. '", "Double tap space to insert '. '"), prefs.doubleSpacePeriod) { prefs.doubleSpacePeriod = it }
        addSwitchRow(tr("Kapitalisasi otomatis", "Auto-capitalization"), tr("Huruf besar di awal kalimat", "Capitalize first letter of sentences"), prefs.autoCapitalization) { prefs.autoCapitalization = it }
        addSwitchRow(tr("Hapus geser", "Glide delete"), tr("Geser kiri dari hapus untuk menghapus kata", "Swipe left from backspace to delete word"), prefs.glideDelete) { prefs.glideDelete = it }
        addSwitchRow(tr("Kontrol kursor geser", "Glide cursor control"), tr("Geser pada spasi untuk memindahkan kursor", "Slide on spacebar to move cursor"), prefs.glideCursor) { prefs.glideCursor = it }

        addSectionTitle(tr("Ketukan Tombol", "Key tap"))
        addSwitchRow(tr("Suara saat mengetik", "Sound on keypress"), tr("Putar suara klik", "Play click audio"), prefs.soundEnabled) { prefs.soundEnabled = it }
        addSwitchRow(tr("Getar saat mengetik", "Haptic feedback on keypress"), tr("Getar singkat saat menekan tombol", "Vibrate briefly on tap"), prefs.vibration) { prefs.vibration = it }
        addSwitchRow(tr("Popup saat tombol ditekan", "Popup on keypress"), tr("Pratinjau karakter yang ditekan", "Preview pressed character"), prefs.keyPopup) { prefs.keyPopup = it }
        addMenuRow(tr("Durasi tekan lama", "Key long-press delay"), tr("${prefs.longPressMs} ms (ketuk untuk ubah)", "${prefs.longPressMs} ms (tap to cycle)")) {
            val delays = listOf(200, 250, 300, 350, 420, 500)
            prefs.longPressMs = delays[(delays.indexOf(prefs.longPressMs) + 1) % delays.size]
            renderScreen(Screen.PREFERENCES)
        }
    }

    private fun addThemePreviewGrid(items: List<Triple<String, Int, Int>>, onPick: (String) -> Unit, isSelected: (String) -> Boolean, keys: List<String>) {
        // 3 columns per row, rounded Gboard mini-keyboard preview cards
        keys.indices.chunked(3).forEach { rowIndices ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
            }
            for (c in 0 until 3) {
                val idx = rowIndices.getOrNull(c)
                if (idx == null) {
                    row.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
                } else {
                    val key = keys[idx]
                    val (label, bgCol, dotCol) = items[idx]
                    val selected = isSelected(key)
                    val cardWrap = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            setMargins(dp(4), 0, dp(4), 0)
                        }
                        setOnClickListener { onPick(key) }
                    }
                    val preview = android.widget.FrameLayout(this).apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64))
                        background = GradientDrawable().apply {
                            setColor(bgCol)
                            cornerRadius = dp(12).toFloat()
                            setStroke(dp(if (selected) 2 else 1), if (selected) prefs.accentColor else 0x33FFFFFF)
                        }
                    }
                    // Tiny mini-spacebar
                    preview.addView(View(this).apply {
                        background = GradientDrawable().apply {
                            setColor(if (bgCol == Color.WHITE || bgCol == 0xFFECEFF1.toInt()) 0xFFCFD4D9.toInt() else 0xFF42454A.toInt())
                            cornerRadius = dp(3).toFloat()
                        }
                        layoutParams = android.widget.FrameLayout.LayoutParams(dp(36), dp(6), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                            bottomMargin = dp(9)
                        }
                    })
                    // Tiny accent Enter dot
                    preview.addView(View(this).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(dotCol)
                        }
                        layoutParams = android.widget.FrameLayout.LayoutParams(dp(10), dp(10), Gravity.BOTTOM or Gravity.END).apply {
                            setMargins(0, 0, dp(8), dp(7))
                        }
                    })
                    if (selected) {
                        preview.addView(TextView(this).apply {
                            text = "✓"
                            setTextColor(if (bgCol == Color.WHITE || bgCol == 0xFFECEFF1.toInt()) 0xFF101314.toInt() else Color.WHITE)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                            gravity = Gravity.CENTER
                            layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        })
                    }
                    cardWrap.addView(preview)
                    cardWrap.addView(TextView(this).apply {
                        text = label
                        setTextColor(if (selected) prefs.accentColor else Color.parseColor("#CCCCCC"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        gravity = Gravity.CENTER
                        setPadding(0, dp(4), 0, 0)
                    })
                    row.addView(cardWrap)
                }
            }
            content.addView(row)
        }
    }

    private fun buildTheme() {
        addSectionTitle(tr("Pilih Tema Keyboard", "Choose Keyboard Theme"))
        val defaultItems = listOf(
            Triple("Amoled Theme", 0xFF000000.toInt(), prefs.accentColor),
            Triple("Dark Theme", 0xFF1B1C1E.toInt(), prefs.accentColor),
            Triple("Light Theme", 0xFFECEFF1.toInt(), prefs.accentColor),
            Triple("Auto (Light/Amoled)", 0xFF282A2D.toInt(), prefs.accentColor)
        )
        val defaultKeys = listOf("amoled", "dark", "light", "system")
        // 2x2 grid for the 4 clean themes
        defaultKeys.indices.chunked(2).forEach { rowIndices ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
            }
            for (idx in rowIndices) {
                val key = defaultKeys[idx]
                val (label, bgCol, dotCol) = defaultItems[idx]
                val selected = when (key) {
                    "amoled" -> prefs.themeMode == "amoled"
                    "dark" -> prefs.themeMode == "dark"
                    "light" -> prefs.themeMode == "light"
                    "system" -> prefs.themeMode == "system" || prefs.themeMode == "auto"
                    else -> false
                }
                val cardWrap = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(5), 0, dp(5), 0)
                    }
                    setOnClickListener {
                        prefs.themeMode = key
                        prefs.bgColorOverride = 0
                        prefs.bgColorEnd = 0
                        renderScreen(Screen.THEME)
                        Toast.makeText(this@MainActivity, tr("Tema diubah: $label", "Theme changed: $label"), Toast.LENGTH_SHORT).show()
                    }
                }
                val preview = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(84))
                    background = if (key == "system") {
                        GradientDrawable(
                            GradientDrawable.Orientation.LEFT_RIGHT,
                            intArrayOf(0xFFECEFF1.toInt(), 0xFFECEFF1.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt())
                        ).apply {
                            cornerRadius = dp(14).toFloat()
                            setStroke(dp(if (selected) 2 else 1), if (selected) prefs.accentColor else 0x44FFFFFF)
                        }
                    } else {
                        GradientDrawable().apply {
                            setColor(bgCol)
                            cornerRadius = dp(14).toFloat()
                            setStroke(dp(if (selected) 2 else 1), if (selected) prefs.accentColor else 0x44FFFFFF)
                        }
                    }
                }
                preview.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        setColor(if (key == "light") 0xFFCFD4D9.toInt() else 0xFF42454A.toInt())
                        cornerRadius = dp(3).toFloat()
                    }
                    layoutParams = FrameLayout.LayoutParams(dp(48), dp(7), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                        bottomMargin = dp(11)
                    }
                })
                preview.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(dotCol)
                    }
                    layoutParams = FrameLayout.LayoutParams(dp(12), dp(12), Gravity.BOTTOM or Gravity.END).apply {
                        setMargins(0, 0, dp(10), dp(9))
                    }
                })
                if (selected) {
                    preview.addView(TextView(this).apply {
                        text = "✓"
                        setTextColor(if (key == "light") 0xFF101314.toInt() else Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        gravity = Gravity.CENTER
                        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    })
                }
                cardWrap.addView(preview)
                cardWrap.addView(TextView(this).apply {
                    text = label
                    setTextColor(if (selected) prefs.accentColor else Color.parseColor("#E0E0E0"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                })
                row.addView(cardWrap)
            }
            content.addView(row)
        }
    }

    private fun buildVoice() {
        addSwitchRow(tr("Gunakan dikte suara", "Use voice typing"), tr("Tampilkan ikon mikrofon di bilah atas", "Enable microphone icon in top strip"), prefs.voiceTypingEnabled) { on ->
            prefs.voiceTypingEnabled = on
            if (on && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        addMenuRow(tr("Bahasa dikte suara", "Voice typing language"), prefs.voiceLang) {
            val langs = listOf("id-ID", "en-US", "auto")
            prefs.voiceLang = langs[(langs.indexOf(prefs.voiceLang) + 1) % langs.size]
            renderScreen(Screen.VOICE)
        }
        addMenuRow(tr("Berikan Izin Mikrofon", "Grant Microphone Permission"), tr("Diperlukan untuk Speech-to-Text", "Required for Speech-to-Text")) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        addSectionTitle(tr("Baca Keras (TTS)", "Read Aloud (TTS)"))
        val ttsLangs = listOf("id-ID" to "Indonesian", "en-US" to "English (US)", "en-GB" to "English (UK)", "ja-JP" to "Japanese", "zh-CN" to "Chinese", "ko-KR" to "Korean")
        addMenuRow(tr("Bahasa Baca Keras", "Read Aloud language"), prefs.ttsLang) {
            val labels = ttsLangs.map { "${it.second} (${it.first})" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Read Aloud language")
                .setSingleChoiceItems(labels, ttsLangs.indexOfFirst { it.first == prefs.ttsLang }.coerceAtLeast(0)) { d, i ->
                    prefs.ttsLang = ttsLangs[i].first; prefs.ttsVoiceName = ""; d.dismiss(); renderScreen(Screen.VOICE)
                }.setNegativeButton("Cancel", null).show()
        }
        addMenuRow(tr("Suara Baca Keras", "Read Aloud voice"), if (prefs.ttsVoiceName.isBlank()) tr("Default sistem", "System default") else prefs.ttsVoiceName) {
            var temp: TextToSpeech? = null
            temp = TextToSpeech(this) { st ->
                runOnUiThread {
                    if (st != TextToSpeech.SUCCESS) return@runOnUiThread
                    val prefix = prefs.ttsLang.substringBefore("-").lowercase()
                    val all = try { temp?.voices?.toList().orEmpty() } catch (_: Exception) { emptyList() }
                    val list = all.filter { it.locale?.language?.lowercase() == prefix }.ifEmpty { all.take(20) }
                    val labels = (listOf("System default") + list.map { "${it.name} (${it.locale?.toLanguageTag() ?: ""})" }).toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle("Choose TTS Voice")
                        .setSingleChoiceItems(labels, 0) { d, i ->
                            prefs.ttsVoiceName = if (i == 0) "" else list[i - 1].name
                            d.dismiss(); temp?.shutdown(); renderScreen(Screen.VOICE)
                        }.setNegativeButton("Cancel") { _, _ -> temp?.shutdown() }.show()
                }
            }
        }
    }

    private fun buildClipboard() {
        addSwitchRow(tr("Auto-sync tiap 5 menit", "Auto-sync every 5 minutes"), tr("Cadangan sinkronisasi selain Firestore real-time", "Fallback sync alongside real-time Firestore"), prefs.clipAutoSync5Min) { prefs.clipAutoSync5Min = it }
        addMenuRow(tr("↻ Sinkron Sekarang", "↻ Sync Now"), tr("${cachedClips.size} item · Jumlah & karakter tanpa batas", "${cachedClips.size} items · Unlimited count & unlimited chars")) {
            syncManager.forceFetchClips { items ->
                cachedClips = items
                runOnUiThread { Toast.makeText(this, "Synced ${items.size} items!", Toast.LENGTH_SHORT).show(); renderScreen(Screen.CLIPBOARD) }
            }
        }
        addMenuRow(tr("＋ Tambah Item Clipboard (+ Pintasan)", "＋ Add Clipboard Item (+ Shortcut)"), tr("Tanpa batas min/maks karakter", "No min/max character limit")) { showClipEditDialog(ClipboardItem()) }
        addMenuRow(tr("Ekspor Clipboard (JSON)", "Export Clipboard (JSON)"), tr("Salin cadangan JSON ke clipboard HP", "Copy JSON backup to device clipboard")) {
            val arr = JSONArray()
            cachedClips.forEach {
                arr.put(JSONObject().put("text", it.text).put("shortcut", it.shortcut).put("pinned", it.pinned))
            }
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ClipKey JSON", arr.toString()))
            Toast.makeText(this, "Exported ${cachedClips.size} items", Toast.LENGTH_SHORT).show()
        }
        addSectionTitle(tr("Clip Tersimpan (${cachedClips.size})", "Saved Clips (${cachedClips.size})"))
        cachedClips.take(50).forEach { item ->
            val meta = (if (item.pinned) "📌 " else "") + (if (item.shortcut.isNotBlank()) "⚡${item.shortcut} · " else "") + "${item.displayLength} chars"
            addMenuRow(item.text.replace("\n", " ").take(60), meta) { showClipEditDialog(item) }
        }
    }

    private fun isDuplicateShortcut(sc: String, excludeClipId: String = "", excludeDictId: String = ""): Boolean {
        val norm = sc.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return false
        val inClips = cachedClips.any { it.id != excludeClipId && it.shortcut.trim().lowercase(Locale.ROOT) == norm }
        val inDict = cachedDict.any { it.id != excludeDictId && it.shortcut.trim().lowercase(Locale.ROOT) == norm }
        return inClips || inDict
    }

    private fun showClipEditDialog(item: ClipboardItem) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(6)) }
        val sc = EditText(this).apply { hint = "Shortcut (optional, e.g. almt)"; setText(item.shortcut) }
        val txt = EditText(this).apply { hint = "Clipboard text (unlimited chars)"; setText(item.text); minLines = 3 }
        box.addView(sc); box.addView(txt)
        AlertDialog.Builder(this)
            .setTitle(if (item.id.isBlank()) "Add Clipboard Item" else "Edit Clipboard Item")
            .setView(box)
            .setPositiveButton(tr("Simpan", "Save")) { _, _ ->
                val t = txt.text.toString()
                val newSc = sc.text.toString().trim()
                if (newSc.isNotEmpty() && isDuplicateShortcut(newSc, excludeClipId = item.id)) {
                    Toast.makeText(
                        this,
                        tr("Shortcut '$newSc' sudah ada! Gunakan shortcut lain.", "Shortcut '$newSc' already exists! Please use another."),
                        Toast.LENGTH_LONG
                    ).show()
                    return@setPositiveButton
                }
                if (t.isNotEmpty()) {
                    if (item.id.isBlank()) syncManager.pushClip(t, newSc, force = true)
                    else syncManager.updateClip(item, t, newSc)
                }
            }
            .setNeutralButton(if (item.id.isBlank()) null else "Delete") { _, _ -> if (item.id.isNotBlank()) syncManager.deleteItem(item) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildDictionary() {
        addMenuRow(tr("＋ Tambah Frasa Pintasan", "＋ Add Shortcut Phrase"), tr("Ekspansi otomatis pintasan dari bilah saran atas", "Expand shortcut automatically from top strip")) {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(6)) }
            val sc = EditText(this).apply { hint = "Shortcut (e.g. rek)" }
            val ph = EditText(this).apply { hint = "Full phrase"; minLines = 2 }
            box.addView(sc); box.addView(ph)
            AlertDialog.Builder(this).setTitle("New Shortcut").setView(box)
                .setPositiveButton(tr("Simpan", "Save")) { _, _ ->
                    val newSc = sc.text.toString().trim()
                    if (newSc.isNotEmpty() && isDuplicateShortcut(newSc)) {
                        Toast.makeText(
                            this,
                            tr("Shortcut '$newSc' sudah ada! Gunakan shortcut lain.", "Shortcut '$newSc' already exists! Please use another."),
                            Toast.LENGTH_LONG
                        ).show()
                        return@setPositiveButton
                    }
                    if (newSc.isNotBlank() && ph.text.isNotBlank()) {
                        syncManager.saveDictEntry(DictEntry(phrase = ph.text.toString(), shortcut = newSc))
                    }
                }.setNegativeButton("Cancel", null).show()
        }
        cachedDict.forEach { e ->
            addMenuRow("${e.shortcut} → ${e.phrase.take(40)}", "Tap to delete") {
                syncManager.deleteDictEntry(e)
            }
        }
    }

    private fun buildToolbar() {
        addSectionTitle(tr("Atur ikon toolbar atas (5 pertama tampil di bilah atas)", "Toggle top toolbar icons (first 5 shown in top bar)"))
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
        val active = prefs.toolbarOrder.split(",").map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
        val labelMap = all.toMap()
        // Show active icons first with up/down reorder buttons
        if (active.isNotEmpty()) {
            addSectionTitle(tr("Urutan Bilah Atas (${active.size} dipilih)", "Top Bar Order (${active.size} selected)"))
            active.forEachIndexed { idx, id ->
                val label = labelMap[id] ?: id
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(10), dp(10), dp(10))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#1D1D1D"))
                        cornerRadius = dp(12).toFloat()
                    }
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(6)
                    }
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val statusText = if (idx < 5) tr("Tampil di bilah atas (#${idx + 1})", "Shown in top bar (#${idx + 1})")
                    else tr("Di Quick Tools (posisi #${idx + 1})", "In Quick Tools (position #${idx + 1})")
                textCol.addView(TextView(this).apply { text = label; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f) })
                textCol.addView(TextView(this).apply { text = statusText; setTextColor(if (idx < 5) Color.parseColor("#7FD2CE") else Color.parseColor("#9AA0A6")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
                row.addView(textCol)
                row.addView(TextView(this).apply {
                    text = "↑"; setTextColor(if (idx > 0) Color.WHITE else Color.parseColor("#444444"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setPadding(dp(10), dp(4), dp(10), dp(4))
                    setOnClickListener {
                        if (idx > 0) {
                            val tmp = active[idx - 1]; active[idx - 1] = active[idx]; active[idx] = tmp
                            prefs.toolbarOrder = active.joinToString(",")
                            renderScreen(Screen.TOOLBAR)
                        }
                    }
                })
                row.addView(TextView(this).apply {
                    text = "↓"; setTextColor(if (idx < active.lastIndex) Color.WHITE else Color.parseColor("#444444"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setPadding(dp(10), dp(4), dp(10), dp(4))
                    setOnClickListener {
                        if (idx < active.lastIndex) {
                            val tmp = active[idx + 1]; active[idx + 1] = active[idx]; active[idx] = tmp
                            prefs.toolbarOrder = active.joinToString(",")
                            renderScreen(Screen.TOOLBAR)
                        }
                    }
                })
                row.addView(TextView(this).apply {
                    text = "✕"; setTextColor(Color.parseColor("#FF8A80"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setPadding(dp(10), dp(4), dp(6), dp(4))
                    setOnClickListener {
                        active.remove(id)
                        prefs.toolbarOrder = active.joinToString(",")
                        renderScreen(Screen.TOOLBAR)
                    }
                })
                content.addView(row)
            }
        }
        val inactive = all.filter { !active.contains(it.first) }
        if (inactive.isNotEmpty()) {
            addSectionTitle(tr("Tambahkan ke Bilah Atas", "Add to Top Bar"))
            inactive.forEach { (id, label) ->
                addSwitchRow(label, tr("Saat ini hanya di Quick Tools", "Currently in Quick Tools only"), false) { on ->
                    if (on && !active.contains(id)) {
                        active.add(id)
                        prefs.toolbarOrder = active.joinToString(",")
                        renderScreen(Screen.TOOLBAR)
                    }
                }
            }
        }
    }

    private fun buildPrivacy() {
        addMenuRow("ClipKey Version", "2.6.24 (versionCode 36) · Signed Release") {}
        addMenuRow("Firebase Sync Scope", "users/{uid}/clips & language_model — owner-only Firestore rules") {}
        val (uCnt, bCnt, tCnt) = langModel.stats()
        addMenuRow(
            tr("Model Pembelajaran Bahasa (Cloud Sync)", "Language Learning Model (Cloud Sync)"),
            tr("$uCnt kata · $bCnt bigram · $tCnt trigram (ID & EN) · Ketuk untuk reset", "$uCnt words · $bCnt bigrams · $tCnt trigrams (ID & EN) · Tap to reset")
        ) {
            AlertDialog.Builder(this)
                .setTitle(tr("Reset pembelajaran bahasa?", "Reset language learning?"))
                .setMessage(tr("Hapus riwayat prediksi kata lokal & cloud akun ini?", "Clear local & cloud word predictions for this account?"))
                .setPositiveButton(tr("Reset", "Reset")) { _, _ ->
                    langModel.resetAll {
                        Toast.makeText(this, tr("Model bahasa direset", "Language model reset"), Toast.LENGTH_SHORT).show()
                        renderScreen(Screen.PRIVACY)
                    }
                }
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .show()
        }

        addSectionTitle(tr("Tentang Pembuat", "Credits"))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1D1D1D"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        val titleLine = tr("Didukung AI & Dibuat oleh Tommy SL", "AI-Powered and Created by Tommy SL")
        card.addView(TextView(this).apply {
            text = titleLine
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dp(4))
        })
        val igRaw = "Instagram: @tommyslsba"
        val igSpan = SpannableString(igRaw)
        val igStart = igRaw.indexOf("@tommyslsba")
        if (igStart >= 0) {
            igSpan.setSpan(URLSpan("https://www.instagram.com/tommyslsba/"), igStart, igStart + "@tommyslsba".length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        card.addView(TextView(this).apply {
            text = igSpan
            movementMethod = LinkMovementMethod.getInstance()
            setTextColor(Color.parseColor("#CCCCCC"))
            setLinkTextColor(Color.parseColor("#7FD2CE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, 0, 0, dp(12))
        })
        val bio1 = tr(
            "Tommy SL adalah seorang konsultan keuangan dan penikmat kehidupan yang kerap menjadi tempat orang membawa masalah yang sulit mereka pecahkan sendiri. Ia membantu mendiagnosis akar persoalan yang sebenarnya lalu merumuskan solusi yang paling tepat—bukan sebagai penjual produk tertentu, melainkan sebagai rekan yang jujur memberi tahu apakah kamu memang membutuhkannya atau tidak.",
            "Tommy SL is a financial consultant and a life enthusiast. People bring him the problems they cannot solve alone. He diagnoses what is actually wrong and works out what would fix it, not as a salesperson for any product, but as the person who tells you whether you need one at all."
        )
        card.addView(TextView(this).apply {
            text = bio1
            setTextColor(Color.parseColor("#CCCCCC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(dp(2).toFloat(), 1.15f)
            setPadding(0, 0, 0, dp(10))
        })
        val bio2 = tr(
            "Adapun TSL Consulting merupakan layanan profesional untuk membenahi dan mengembangkan sistem bisnis serta keuangan. Layanan utama kami mencakup AI Agents, Bisnis, Asuransi, Struktur Keuangan, dan Sistem.",
            "As for TSL Consulting is a professional service for improving business and financial systems. We primarily provide services in AI Agents, Business, Insurance, Financial Structures, and Systems."
        )
        card.addView(TextView(this).apply {
            text = bio2
            setTextColor(Color.parseColor("#CCCCCC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(dp(2).toFloat(), 1.15f)
        })
        content.addView(card)
    }

    private fun addSectionTitle(title: String) {
        content.addView(TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#7FD2CE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(4), dp(14), dp(4), dp(6))
        })
    }

    private fun addMenuRow(title: String, subtitle: String, onClick: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1D1D1D"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = title; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        if (subtitle.isNotBlank()) {
            row.addView(TextView(this).apply {
                text = subtitle; setTextColor(Color.parseColor("#9AA0A6")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(0, dp(2), 0, 0)
            })
        }
        content.addView(row)
    }

    private fun addSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1D1D1D"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply { text = title; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f) })
        textCol.addView(TextView(this).apply { text = subtitle; setTextColor(Color.parseColor("#9AA0A6")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isOn -> onChange(isOn) }
        }
        row.addView(textCol)
        row.addView(sw)
        content.addView(row)
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
