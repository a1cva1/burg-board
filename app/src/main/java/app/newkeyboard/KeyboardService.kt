package app.newkeyboard

import android.content.ClipData
import android.view.DragEvent
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.view.inputmethod.InputContentInfo
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.PopupWindow
import android.widget.TextView
import org.json.JSONArray
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * From-scratch full-feature keyboard.
 * Panels: clipboard, text editing, themes, emoji, GIF, Translate.
 * Letter rows come from Layouts (GitHub-downloaded JSON, cached, with a
 * bundled fallback). Bangla engine plugs into [onLetter] once its mode
 * is chosen — see README.
 */
class KeyboardService : InputMethodService() {

    private enum class Panel { NONE, MENU, CLIPBOARD, EDIT, THEME, EMOJI, GIF, TRANSLATE, SETTINGS }

    private data class Theme(val name: String, val bg: Int, val key: Int, val text: Int)

    // Default theme is White. User can change it in Settings, including
    // System (follows the phone's light/dark mode). No theme icon on the strip.
    private val whiteTheme = Theme("White", Color.parseColor("#F1F3F4"), Color.WHITE, Color.parseColor("#3C4043"))
    private val darkTheme = Theme("Dark", Color.parseColor("#232528"), Color.parseColor("#34373B"), Color.parseColor("#C9CCD1"))
    private val themes = listOf(
        whiteTheme,
        darkTheme,
        Theme("Ocean", Color.parseColor("#0D2B45"), Color.parseColor("#14507E"), Color.parseColor("#D3E3F2")),
        Theme("Forest", Color.parseColor("#12291C"), Color.parseColor("#1E4D33"), Color.parseColor("#CFE8D8")),
        Theme("Rose", Color.parseColor("#33141F"), Color.parseColor("#5C2438"), Color.parseColor("#F2D3DE"))
    )

    private var shifted = false
    private var capsLock = false
    private var lastShiftTap = 0L
    private var gifTyping = false
    private var selectedPinSlot = 0
    private var lastEndedWord = false
    private var symbols = 0 // 0 = letters, 1 = ?123 page, 2 = =< page (Gboard)
    // Only English is bundled. Other languages are downloaded packs;
    // this toggles between bundled English and the active downloaded pack.
    private var usePack = false
    private var avroBuffer = ""
    private var emojiTabGif = false
    private var gifQuery = ""
    private var gifStatus = "Search Tenor GIFs"
    private var gifResults: List<Pair<String, String>> = emptyList()
    private var selecting = false
    private var panel = Panel.NONE
    private var root: LinearLayout? = null
    private var header: LinearLayout? = null
    private var body: LinearLayout? = null
    private var emojiCategory = 0
    private var keyPopup: PopupWindow? = null
    private val handler = Handler(Looper.getMainLooper())

    private var currentWord = ""
    private var menuOpen = false
    private var voiceStatus = ""
    private val suggestionButtons = mutableListOf<Button>()

    private var translateTarget = "bn" // bn or en
    private var translateResult = ""
    private var translateStatus = "Select text (or copy something), then tap Translate."

    private val clipboard: ClipboardManager
        get() = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { captureClip() }

    override fun onCreate() {
        super.onCreate()
        Crash.install(this)
        clipboard.addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        clipboard.removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(6))
        }
        header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        view.addView(header)
        view.addView(body)
        root = view
        render()
        return view
    }

    override fun onStartInputView(info: android.view.inputmethod.EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        shifted = false
        capsLock = false
        gifTyping = false
        symbols = 0
        panel = Panel.NONE
        captureClip()
        render()
    }

    private fun theme(): Theme {
        val mode = getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
            .getString("theme_mode", "White") ?: "White"
        if (mode == "System") {
            val night = resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            return if (night) darkTheme else whiteTheme
        }
        return themes.firstOrNull { it.name == mode } ?: whiteTheme
    }

    private fun layout(): Layouts.Layout =
        if (usePack) Layouts.activePack(this) ?: Layouts.bundledEnglish
        else Layouts.bundledEnglish

    private fun isBangla(): Boolean = layout().id.startsWith("bn")

    private fun prefBool(key: String, default: Boolean): Boolean =
        getSharedPreferences(Layouts.PREFS, MODE_PRIVATE).getBoolean(key, default)

    private fun setPrefBool(key: String, value: Boolean) {
        getSharedPreferences(Layouts.PREFS, MODE_PRIVATE).edit().putBoolean(key, value).apply()
    }

    private fun kbScale(): Float =
        getSharedPreferences(Layouts.PREFS, MODE_PRIVATE).getFloat("kb_scale", 1.0f)

    private fun scaledDp(value: Int): Int = dp((value * kbScale()).toInt().coerceAtLeast(28))

    // ---------- rendering ----------

    private fun render() = renderInternal(full = true)

    /** Body-only render: header (toolbar/suggestions) stays untouched,
     *  so switching ABC/?123 or opening a panel does not blink. */
    private fun renderBody() = renderInternal(full = false)

    private fun renderInternal(full: Boolean) {
        val view = root ?: return
        val headerView = header ?: return
        val bodyView = body ?: return
        view.setBackgroundColor(theme().bg)
        if (full) {
            headerView.removeAllViews()
            headerView.addView(topBar())
            if (gifTyping) headerView.addView(gifSearchBar())
        }
        bodyView.removeAllViews()
        if (panel != Panel.NONE) {
            bodyView.addView(panelView())
            bodyView.addView(bottomRow())
            return
        }
        when (symbols) {
            1 -> { // Gboard ?123 page, key for key
                bodyView.addView(row(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")))
                bodyView.addView(row(listOf("@", "#", "\$", "_", "&", "-", "+", "(", ")", "/")))
                bodyView.addView(symbolThirdRow("=<", listOf("*", "\"", "'", ":", ";", "!", "?")))
            }
            2 -> { // Gboard =< page, key for key
                bodyView.addView(row(listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ")))
                bodyView.addView(row(listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\")))
                bodyView.addView(symbolThirdRow("?123", listOf("%", "©", "®", "™", "✓", "[", "]")))
            }
            else -> {
                if (prefBool("number_row", false)) {
                    bodyView.addView(row(
                        if (isBangla()) listOf("১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯", "০")
                        else listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                    ))
                }
                val current = layout()
                val rows = if (shifted && current.shiftRows.isNotEmpty()) {
                    current.shiftRows
                } else {
                    current.rows
                }
                rows.dropLast(1).forEachIndexed { index, labels ->
                    bodyView.addView(row(labels, weightPad = if (index == 1) 0.5f else 0f))
                }
                bodyView.addView(thirdRow(rows.last()))
            }
        }
        bodyView.addView(bottomRow())
    }

    // ---------- customizable toolbar pins (Gboard-style) ----------

    private val pinTools = listOf(
        "clipboard", "edit", "translate", "emoji", "theme", "settings", "globe"
    )

    private fun pinAt(slot: Int): String {
        val defaults = listOf("clipboard", "emoji", "translate")
        return getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
            .getString("pin_$slot", defaults[slot]) ?: defaults[slot]
    }

    private fun setPin(slot: Int, tool: String) {
        getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
            .edit().putString("pin_$slot", tool).apply()
    }

    private fun pinIcon(tool: String): Int = when (tool) {
        "edit" -> R.drawable.ic_edit
        "translate" -> R.drawable.ic_translate
        "emoji" -> R.drawable.ic_emoji
        "theme" -> R.drawable.ic_theme
        "settings" -> R.drawable.ic_settings
        "globe" -> R.drawable.ic_globe
        else -> R.drawable.ic_clipboard
    }

    private fun openPinTool(tool: String) {
        when (tool) {
            "edit" -> panel = Panel.EDIT
            "translate" -> panel = Panel.TRANSLATE
            "emoji" -> panel = Panel.EMOJI
            "theme" -> panel = Panel.THEME
            "settings" -> panel = Panel.SETTINGS
            "globe" -> {
                if (Layouts.activePack(this) == null) {
                    voiceStatus = "Only English is built in. Download a language pack in the app (menu > Open app)."
                    panel = Panel.MENU
                } else {
                    usePack = !usePack
                    avroBuffer = ""
                    currentWord = ""
                }
            }
            else -> { captureClip(); panel = Panel.CLIPBOARD }
        }
        render()
    }

    /** One pinned toolbar icon. Long-press and drag to reorder slots. */
    private fun pinKey(slot: Int): ImageButton {
        val tool = pinAt(slot)
        val button = iconKey(pinIcon(tool), 0.72f, heightDp = 46, transparent = true) {
            openPinTool(tool)
        }
        button.setOnLongClickListener { view ->
            val data = ClipData.newPlainText("pin", slot.toString())
            view.startDragAndDrop(data, View.DragShadowBuilder(view), slot, 0)
            true
        }
        button.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DROP -> {
                    val from = event.localState as? Int
                    if (from != null && from != slot) {
                        val a = pinAt(from)
                        val b = pinAt(slot)
                        setPin(from, b)
                        setPin(slot, a)
                        render()
                    }
                    true
                }
                else -> true
            }
        }
        return button
    }

    private fun topBar(): LinearLayout {
        val layout = rowContainer()
        layout.addView(iconKey(R.drawable.ic_menu, 0.8f, heightDp = 46, transparent = true) {
            panel = if (panel == Panel.MENU) Panel.NONE else Panel.MENU
            renderBody()
        })
        // Three pinned options, always visible (even while typing).
        repeat(3) { slot -> layout.addView(pinKey(slot)) }
        suggestionButtons.clear()
        if (prefBool("suggestions", true)) {
            repeat(3) {
                val button = key("", 1.15f, heightDp = 46, transparent = true) { }
                button.setOnClickListener {
                    val word = button.text.toString()
                    if (word.isNotBlank()) {
                        if (currentWord.isNotEmpty()) {
                            currentInputConnection
                                ?.deleteSurroundingText(currentWord.length, 0)
                        }
                        currentWord = ""
                        commit("$word ")
                    }
                }
                suggestionButtons.add(button)
                layout.addView(button)
            }
            updateSuggestions()
        } else {
            layout.addView(spacer(3.45f))
        }
        layout.addView(iconKey(R.drawable.ic_mic, 0.8f, heightDp = 46, transparent = true) {
            startVoiceTyping()
        })
        return layout
    }

    /** Feature options, shown only while the menu toggle is open. */
    private fun menuRow(): LinearLayout {
        val layout = rowContainer()
        if (voiceStatus.isNotEmpty()) {
            layout.addView(key(voiceStatus, 4f, heightDp = 46, transparent = true) { })
            return layout
        }
        fun tool(icon: Int, target: Panel) {
            layout.addView(iconKey(icon, 1f, heightDp = 46, transparent = true) {
                menuOpen = false
                panel = if (panel == target) Panel.NONE else target
                if (panel == Panel.CLIPBOARD) captureClip()
                render()
            })
        }
        layout.addView(iconKey(R.drawable.ic_globe, 1f, heightDp = 46, transparent = true) {
            if (Layouts.activePack(this) == null) {
                voiceStatus = "Only English is built in. Download a language pack in the app."
            } else {
                usePack = !usePack
                avroBuffer = ""
            }
            currentWord = ""
            render()
        })
        tool(R.drawable.ic_clipboard, Panel.CLIPBOARD)
        tool(R.drawable.ic_edit, Panel.EDIT)
        tool(R.drawable.ic_translate, Panel.TRANSLATE)
        tool(R.drawable.ic_settings, Panel.SETTINGS)
        return layout
    }

    private fun startVoiceTyping() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            voiceStatus = "Voice typing not available on this phone"
            menuOpen = true
            render()
            return
        }
        voiceStatus = "Listening… speak now"
        menuOpen = true
        render()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (text.isNotBlank()) commit("$text ")
                voiceStatus = ""
                recognizer.destroy()
                render()
            }
            override fun onError(error: Int) {
                voiceStatus = "Voice typing failed. Check mic permission in the app."
                recognizer.destroy()
                render()
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (isBangla()) "bn-BD" else "en-US")
        }
        recognizer.startListening(intent)
    }

    private fun updateSuggestions() {
        if (suggestionButtons.isEmpty()) return
        val dictionary = if (isBangla()) banglaWords else englishWords
        val prefix = currentWord.lowercase()
        val matches = if (prefix.isEmpty()) {
            dictionary.take(3)
        } else {
            dictionary.filter { it.lowercase().startsWith(prefix) && it.lowercase() != prefix }
                .take(3)
        }
        val shown = if (prefix.isEmpty()) {
            // After space / full stop / comma the options stay: predict
            // likely next words instead of going blank.
            if (isBangla()) listOf("আমি", "আর", "ধন্যবাদ")
            else if (lastEndedWord) listOf("I", "the", "thanks")
            else matches
        } else {
            (matches + listOf(currentWord)).distinct().take(3)
        }
        suggestionButtons.forEachIndexed { index, button ->
            button.text = shown.getOrElse(index) { "" }
        }
    }

    /** Nav bar inside every panel: back + jump straight to any other
     *  option, so you never have to close a panel to reach the next one. */
    private fun panelNav(): LinearLayout {
        val nav = rowContainer()
        nav.addView(key("←", 0.9f, heightDp = 44, transparent = true) {
            panel = Panel.NONE
            render()
        })
        fun tool(icon: Int, target: Panel) {
            nav.addView(iconKey(icon, 1f, heightDp = 44, transparent = true) {
                if (target == Panel.CLIPBOARD) captureClip()
                panel = target
                render()
            })
        }
        tool(R.drawable.ic_menu, Panel.MENU)
        tool(R.drawable.ic_clipboard, Panel.CLIPBOARD)
        tool(R.drawable.ic_edit, Panel.EDIT)
        tool(R.drawable.ic_translate, Panel.TRANSLATE)
        tool(R.drawable.ic_emoji, Panel.EMOJI)
        tool(R.drawable.ic_settings, Panel.SETTINGS)
        return nav
    }

    private fun panelView(): View {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(panelNav())
        when (panel) {
            Panel.MENU -> fillMenu(content)
            Panel.CLIPBOARD -> fillClipboard(content)
            Panel.EDIT -> fillEdit(content)
            Panel.THEME -> fillTheme(content)
            Panel.EMOJI, Panel.GIF -> fillEmojiGifSection(content)
            Panel.TRANSLATE -> fillTranslate(content)
            Panel.SETTINGS -> fillSettings(content)
            Panel.NONE -> Unit
        }
        return ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, scaledDp(216)
            )
            addView(content)
        }
    }

    private fun panelText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(theme().text)
        textSize = 15f
        setPadding(dp(12), dp(12), dp(12), dp(12))
    }

    /**
     * Full menu section inside the keyboard: every option in one place,
     * each one changeable right here.
     */
    private fun fillMenu(content: LinearLayout) {
        fun optionRow(left: Pair<String, () -> Unit>, right: Pair<String, () -> Unit>) {
            val row = rowContainer()
            row.addView(key(left.first, 1f, heightDp = 56) { left.second() })
            row.addView(key(right.first, 1f, heightDp = 56) { right.second() })
            content.addView(row)
        }
        fun toggleOption(label: String, prefKey: String, default: Boolean): Pair<String, () -> Unit> {
            val on = prefBool(prefKey, default)
            return "$label: ${if (on) "ON" else "OFF"}" to {
                setPrefBool(prefKey, !on)
                render()
            }
        }
        val themeMode = getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
            .getString("theme_mode", "White") ?: "White"
        val sizeLabel = when (kbScale()) {
            0.85f -> "S"; 1.15f -> "L"; 1.3f -> "XL"; else -> "M"
        }
        optionRow(
            "Language: ${layout().name}" to {
                if (Layouts.activePack(this) == null) {
                    voiceStatus = "Only English is built in. Download a language pack in the app (Open app below)."
                } else {
                    usePack = !usePack
                    avroBuffer = ""
                    currentWord = ""
                }
                render()
            },
            "Clipboard" to { captureClip(); panel = Panel.CLIPBOARD; render() }
        )
        optionRow(
            "Text editing" to { panel = Panel.EDIT; render() },
            "Translate" to { panel = Panel.TRANSLATE; render() }
        )
        optionRow(
            "Emoji / GIF" to { panel = Panel.EMOJI; render() },
            "Theme: $themeMode" to { panel = Panel.THEME; render() }
        )
        optionRow(
            "Keyboard size: $sizeLabel" to {
                val next = when (kbScale()) {
                    0.85f -> 1.0f; 1.0f -> 1.15f; 1.15f -> 1.3f; else -> 0.85f
                }
                getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
                    .edit().putFloat("kb_scale", next).apply()
                render()
            },
            toggleOption("Number row", "number_row", false)
        )
        optionRow(
            toggleOption("Suggestions", "suggestions", true),
            toggleOption("Key popup", "key_popup", true)
        )
        optionRow(
            "Settings" to { panel = Panel.SETTINGS; render() },
            "Open app" to {
                startActivity(Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        )
        content.addView(panelText(
            "Toolbar pins — tap a slot, then tap a tool to pin it. " +
                "On the bar itself, long-press a pin and drag to reorder."
        ))
        val slots = rowContainer()
        repeat(3) { slot ->
            slots.addView(iconKey(
                pinIcon(pinAt(slot)), 1f, heightDp = 52,
                highlight = slot == selectedPinSlot
            ) {
                selectedPinSlot = slot
                render()
            })
        }
        content.addView(slots)
        val tools = rowContainer()
        for (tool in pinTools) {
            tools.addView(iconKey(pinIcon(tool), 1f, heightDp = 52, transparent = true) {
                setPin(selectedPinSlot, tool)
                render()
            })
        }
        content.addView(tools)
        if (voiceStatus.isNotEmpty()) {
            content.addView(panelText(voiceStatus))
            voiceStatus = ""
        }
    }

    private fun fillSettings(content: LinearLayout) {
        fun toggle(label: String, prefKey: String, default: Boolean) {
            val on = prefBool(prefKey, default)
            content.addView(key("$label: ${if (on) "ON" else "OFF"}", 1f, heightDp = 52) {
                setPrefBool(prefKey, !on)
                render()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
                ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
            })
        }
        toggle("Number row", "number_row", false)
        toggle("Word suggestions", "suggestions", true)
        toggle("Key popup", "key_popup", true)
        content.addView(panelText("Keyboard size"))
        val sizes = rowContainer()
        for ((label, scale) in listOf("S" to 0.85f, "M" to 1.0f, "L" to 1.15f, "XL" to 1.3f)) {
            val active = kbScale() == scale
            sizes.addView(key(if (active) "$label ✓" else label, 1f, heightDp = 48) {
                getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
                    .edit().putFloat("kb_scale", scale).apply()
                render()
            })
        }
        content.addView(sizes)
        content.addView(key("Open Burg Board app (languages, updates, bug report)", 1f, heightDp = 52) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
            ).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
        })
        content.addView(key("Theme", 1f, heightDp = 52) {
            panel = Panel.THEME
            render()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
            ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        })
    }

    // ---------- clipboard ----------

    private fun captureClip() {
        val text = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()
            ?.takeIf { it.isNotBlank() } ?: return
        val history = clipHistory().toMutableList()
        history.remove(text)
        history.add(0, text)
        saveClipHistory(history.take(30))
    }

    private fun clipHistory(): List<String> {
        val raw = getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
            .getString("clip_history", "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            List(array.length()) { array.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveClipHistory(items: List<String>) {
        getSharedPreferences(Layouts.PREFS, MODE_PRIVATE).edit()
            .putString("clip_history", JSONArray(items).toString()).apply()
    }

    private fun fillClipboard(content: LinearLayout) {
        val history = clipHistory()
        if (history.isEmpty()) {
            content.addView(panelText("Clipboard is empty. Copy something and it will show here."))
            return
        }
        for (item in history) {
            content.addView(key(item.replace("\n", " ").take(60), 1f, heightDp = 48) {
                commit(item)
                panel = Panel.NONE
                render()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
                ).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dp(12), 0, dp(12), 0)
            })
        }
        content.addView(key("Clear clipboard history", 1f, heightDp = 48) {
            saveClipHistory(emptyList())
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            render()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
        })
    }

    // ---------- text editing ----------

    private fun fillEdit(content: LinearLayout) {
        val arrows = rowContainer()
        arrows.addView(key("←", 1f) { moveCursor(KeyEvent.KEYCODE_DPAD_LEFT) })
        arrows.addView(key("↑", 1f) { moveCursor(KeyEvent.KEYCODE_DPAD_UP) })
        arrows.addView(key("↓", 1f) { moveCursor(KeyEvent.KEYCODE_DPAD_DOWN) })
        arrows.addView(key("→", 1f) { moveCursor(KeyEvent.KEYCODE_DPAD_RIGHT) })
        content.addView(arrows)

        val actions = rowContainer()
        actions.addView(key(if (selecting) "Select: ON" else "Select: OFF", 1.4f) {
            selecting = !selecting
            render()
        })
        actions.addView(key("Copy", 1f) { contextAction(android.R.id.copy) })
        actions.addView(key("Cut", 1f) { contextAction(android.R.id.cut) })
        actions.addView(key("Paste", 1f) { contextAction(android.R.id.paste) })
        content.addView(actions)

        val more = rowContainer()
        more.addView(key("Select all", 1f) { contextAction(android.R.id.selectAll) })
        more.addView(key("Delete", 1f) { backspace() })
        more.addView(key("Enter", 1f) { enter() })
        content.addView(more)
    }

    private fun moveCursor(keyCode: Int) {
        val ic = currentInputConnection ?: return
        val meta = if (selecting) KeyEvent.META_SHIFT_ON else 0
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, meta))
    }

    private fun contextAction(action: Int) {
        currentInputConnection?.performContextMenuAction(action)
    }

    // ---------- themes ----------

    private fun fillTheme(content: LinearLayout) {
        val current = getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
            .getString("theme_mode", "White")
        for (mode in listOf("White", "Dark", "System", "Ocean", "Forest", "Rose")) {
            content.addView(key(
                if (mode == current) "$mode ✓" else mode, 1f, heightDp = 52
            ) {
                getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
                    .edit().putString("theme_mode", mode).apply()
                render()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
                ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
            })
        }
    }

    // ---------- emoji ----------

    /**
     * Emoji/GIF section like Gboard: opened from the emoji key left of the
     * spacebar, with Emoji | GIF tabs. GIF search is Tenor (same as Gboard).
     */
    private fun fillEmojiGifSection(content: LinearLayout) {
        val tabs = rowContainer()
        tabs.addView(key(if (!emojiTabGif) "Emoji ✓" else "Emoji", 1f, heightDp = 46, transparent = true) {
            emojiTabGif = false
            render()
        })
        tabs.addView(key(if (emojiTabGif) "GIF ✓" else "GIF", 1f, heightDp = 46, transparent = true) {
            emojiTabGif = true
            render()
        })
        content.addView(tabs)
        if (!emojiTabGif) {
            fillEmojiGrid(content)
        } else {
            fillGifSearch(content)
        }
    }

    private val emojiCategories: List<Pair<String, List<String>>> = listOf(
        "😀" to listOf(
            "😀","😃","😄","😁","😆","😅","🤣","😂","🙂","🙃","🫠","😉","😊","😇","🥰","😍",
            "🤩","😘","😗","☺️","😚","😙","🥲","😋","😛","😜","🤪","😝","🤑","🤗","🤭","🫢",
            "🫣","🤫","🤔","🫡","🤐","🤨","😐","😑","😶","🫥","😶‍🌫️","😏","😒","🙄","😬","😮‍💨",
            "🤥","🫨","🙂‍↔️","🙂‍↕️","😌","😔","😪","🤤","😴","😷","🤒","🤕","🤢","🤮","🤧","🥵",
            "🥶","🥴","😵","😵‍💫","🤯","🤠","🥳","🥸","😎","🤓","🧐","😕","🫤","😟","🙁","☹️",
            "😮","😯","😲","😳","🥺","🥹","😦","😧","😨","😰","😥","😢","😭","😱","😖","😣",
            "😞","😓","😩","😫","🥱","😤","😡","😠","🤬","😈","👿","💀","☠️","💩","🤡","👹",
            "👺","👻","👽","👾","🤖","😺","😸","😹","😻","😼","😽","🙀","😿","😾","🙈","🙉",
            "🙊","💋","💌","💘","💝","💖","💗","💓","💞","💕","💟","❣️","💔","❤️‍🔥","❤️‍🩹","❤️",
            "🩷","🧡","💛","💚","💙","🩵","💜","🤎","🖤","🩶","🤍","💯","💢","💥","💫","💦",
            "💨","🕳️","💬","👁️‍🗨️","🗨️","🗯️","💭","💤"
        ),
        "👋" to listOf(
            "👋","🤚","🖐️","✋","🖖","🫱","🫲","🫳","🫴","🫷","🫸","👌","🤌","🤏","✌️","🤞",
            "🫰","🤟","🤘","🤙","👈","👉","👆","🖕","👇","☝️","🫵","👍","👎","✊","👊","🤛",
            "🤜","👏","🙌","🫶","👐","🤲","🤝","🙏","✍️","💅","🤳","💪","🦾","🦿","🦵","🦶",
            "👂","🦻","👃","🧠","🫀","🫁","🦷","🦴","👀","👁️","👅","👄","🫦","👶","🧒","👦",
            "👧","🧑","👱","👨","🧔","👩","🧓","👴","👵","🙍","🙎","🙅","🙆","💁","🙋","🧏",
            "🙇","🤦","🤷","👮","🕵️","💂","🥷","👷","🫅","🤴","👸","👳","👲","🧕","🤵","👰",
            "🤰","🫃","🤱","👼","🎅","🤶","🦸","🦹","🧙","🧚","🧛","🧜","🧝","🧞","🧟","🧌"
        ),
        "🐶" to listOf(
            "🐶","🐱","🐭","🐹","🐰","🦊","🦝","🐻","🐼","🐻‍❄️","🐨","🐯","🦁","🐮","🐷","🐽",
            "🐸","🐵","🙈","🙉","🙊","🐒","🐔","🐧","🐦","🐤","🐣","🐥","🦆","🦅","🦉","🦇",
            "🐺","🐗","🐴","🦄","🐝","🪱","🐛","🦋","🐌","🐞","🐜","🪰","🪲","🪳","🦟","🦗",
            "🕷️","🕸️","🦂","🐢","🐍","🦎","🦖","🦕","🐙","🦑","🦐","🦞","🦀","🐡","🐠","🐟",
            "🐬","🐳","🐋","🦈","🐊","🐅","🐆","🦓","🦍","🦧","🐘","🦛","🦏","🐪","🐫","🦒",
            "🦘","🦬","🐃","🐂","🐄","🐎","🐖","🐏","🐑","🦙","🐐","🦌","🐕","🐩","🦮","🐕‍🦺",
            "🐈","🐈‍⬛","🪶","🐓","🦃","🦤","🦚","🦜","🦢","🦩","🕊️","🐇","🦝","🦨","🦡","🦫",
            "🦦","🦥","🐁","🐀","🐿️","🦔","🌵","🎄","🌲","🌳","🌴","🪵","🌱","🌿","☘️","🍀",
            "🎍","🪴","🎋","🍃","🍂","🍁","🍄","🐚","🪨","🌾","💐","🌷","🌹","🥀","🌺","🌸",
            "🌼","🌻","🪷","🌞","🌝","🌛","🌜","🌚","🌕","🌖","🌗","🌘","🌑","🌒","🌓","🌔",
            "🌙","🌎","🌍","🌏","🪐","💫","⭐","🌟","✨","⚡","☄️","💥","🔥","🌪️","🌈","☀️",
            "🌤️","⛅","🌥️","☁️","🌦️","🌧️","⛈️","🌩️","🌨️","❄️","☃️","⛄","🌬️","💨","💧","💦",
            "☔","☂️","🌊","🌫️"
        ),
        "🍔" to listOf(
            "🍏","🍎","🍐","🍊","🍋","🍋‍🟩","🍌","🍉","🍇","🍓","🫐","🍈","🍒","🍑","🥭","🍍",
            "🥥","🥝","🍅","🍆","🥑","🥦","🥬","🥒","🌶️","🫑","🌽","🥕","🫒","🧄","🧅","🥔",
            "🍠","🫚","🥐","🥯","🍞","🥖","🥨","🧀","🥚","🍳","🧈","🥞","🧇","🥓","🥩","🍗",
            "🍖","🦴","🌭","🍔","🍟","🍕","🫓","🥪","🥙","🧆","🌮","🌯","🫔","🥗","🥘","🫕",
            "🥫","🍝","🍜","🍲","🍛","🍣","🍱","🥟","🦪","🍤","🍙","🍚","🍘","🍥","🥠","🥮",
            "🍢","🍡","🍧","🍨","🍦","🥧","🧁","🍰","🎂","🍮","🍭","🍬","🍫","🍿","🍩","🍪",
            "🌰","🥜","🍯","🥛","🍼","🫖","☕","🍵","🧃","🥤","🧋","🍶","🍺","🍻","🥂","🍷",
            "🥃","🍸","🍹","🧉","🍾","🫗","🥄","🍴","🍽️","🥣","🥡","🥢","🧂"
        ),
        "✈️" to listOf(
            "🚗","🚕","🚙","🚌","🚎","🏎️","🚓","🚑","🚒","🚐","🛻","🚚","🚛","🚜","🦽","🦼",
            "🛴","🚲","🛵","🏍️","🛺","🚨","🚔","🚍","🚘","🚖","🚡","🚠","🚟","🚃","🚋","🚞",
            "🚝","🚄","🚅","🚈","🚂","🚆","🚇","🚊","🚉","✈️","🛫","🛬","🛩️","💺","🛰️","🚀",
            "🛸","🚁","🛶","⛵","🚤","🛥️","🛳️","⛴️","🚢","⚓","🪝","⛽","🚧","🚦","🚥","🗺️",
            "🗿","🗽","🗼","🏰","🏯","🏟️","🎡","🎢","🎠","⛲","⛱️","🏖️","🏝️","🏜️","🌋","⛰️",
            "🏔️","🗻","🏕️","⛺","🏠","🏡","🏘️","🏚️","🏗️","🏭","🏢","🏬","🏣","🏤","🏥","🏦",
            "🏨","🏪","🏫","🏩","💒","🏛️","⛪","🕌","🕍","🛕","🕋","⛩️","🛤️","🛣️","🗾","🎑",
            "🏞️","🌅","🌄","🌠","🎇","🎆","🌇","🌆","🏙️","🌃","🌌","🌉","🌁"
        ),
        "⚽" to listOf(
            "⚽","🏀","🏈","⚾","🥎","🎾","🏐","🏉","🥏","🎱","🪀","🏓","🏸","🏒","🏑","🥍",
            "🏏","🪃","🥅","⛳","🪁","🛝","🏹","🎣","🤿","🥊","🥋","🎽","🛹","🛼","🛷","⛸️",
            "🥌","🎿","⛷️","🏂","🪂","🏋️","🤼","🤸","⛹️","🤺","🤾","🏌️","🏇","🧘","🏄","🏊",
            "🤽","🚣","🧗","🚵","🚴","🏆","🥇","🥈","🥉","🏅","🎖️","🏵️","🎗️","🎫","🎟️","🎪",
            "🤹","🎭","🩰","🎨","🎬","🎤","🎧","🎼","🎹","🥁","🪘","🎷","🎺","🪗","🎸","🪕",
            "🎻","🎲","♟️","🎯","🎳","🎮","🎰","🧩","⌚","📱","📲","💻","⌨️","🖥️","🖨️","🖱️",
            "🖲️","🕹️","🗜️","💽","💾","💿","📀","📼","📷","📸","📹","🎥","📽️","🎞️","📞","☎️",
            "📟","📠","📺","📻","🎙️","🎚️","🎛️","🧭","⏱️","⏲️","⏰","🕰️","⌛","⏳","📡","🔋",
            "🪫","🔌","💡","🔦","🕯️","🪔","🧯","🛢️","💸","💵","💴","💶","💷","🪙","💰","💳",
            "💎","⚖️","🪜","🧰","🪛","🔧","🔨","⚒️","🛠️","⛏️","🪚","🔩","⚙️","🪤","🧱","⛓️",
            "🧲","🔫","💣","🧨","🪓","🔪","🗡️","⚔️","🛡️","🚬","⚰️","🪦","⚱️","🏺","🔮","📿",
            "🧿","💈","⚗️","🔭","🔬","🕳️","🩹","🩺","💊","💉","🩸","🧬","🦠","🧫","🧪","🌡️",
            "🧹","🪠","🧺","🧻","🚽","🚰","🚿","🛁","🛀","🧼","🪥","🪒","🧽","🧴","🛎️","🔑",
            "🗝️","🚪","🪑","🛋️","🛏️","🛌","🧸","🪆","🖼️","🪞","🪟","🛍️","🛒","🎁","🎈","🎏",
            "🎀","🪄","🪅","🎊","🎉","🎎","🏮","🎐","🧧","✉️","📩","📨","📧","💌","📥","📤",
            "📦","🏷️","🪧","📪","📫","📬","📭","📮","📯","📜","📃","📄","📑","🧾","📊","📈",
            "📉","🗒️","🗓️","📆","📅","🗑️","📇","🗃️","🗳️","🗄️","📋","📁","📂","🗂️","🗞️","📰",
            "📓","📔","📒","📕","📗","📘","📙","📚","📖","🔖","🧷","🔗","📎","🖇️","📐","📏",
            "🧮","📌","📍","✂️","🖊️","🖋️","✒️","🖌️","🖍️","📝","✏️","🔍","🔎","🔏","🔐","🔒",
            "🔓","❤️","🧡","💛","💚","💙","💜","🖤","🤍","🤎","💔","❣️","💕","💞","💓","💗",
            "💖","💘","💝","💟","☮️","✝️","☪️","🕉️","☸️","✡️","🔯","🕎","☯️","☦️","🛐","⛎",
            "♈","♉","♊","♋","♌","♍","♎","♏","♐","♑","♒","♓","🆔","⚛️","🉑","☢️",
            "☣️","📴","📳","🈶","🈚","🈸","🈺","🈷️","✴️","🆚","💮","🉐","㊙️","㊗️","🈴","🈵",
            "🈹","🈲","🅰️","🅱️","🆎","🆑","🅾️","🆘","❌","⭕","🛑","⛔","📛","🚫","💯","💢",
            "♨️","🚷","🚯","🚳","🚱","🔞","📵","🚭","❗","❕","❓","❔","‼️","⁉️","🔅","🔆",
            "〽️","⚠️","🚸","🔱","⚜️","🔰","♻️","✅","🈯","💹","❇️","✳️","❎","🌐","💠","Ⓜ️",
            "🌀","💤","🏧","🚾","♿","🅿️","🛗","🈳","🈂️","🛂","🛃","🛄","🛅","🚹","🚺","🚼",
            "⚧️","🚻","🚮","🎦","📶","🈁","🔣","ℹ️","🔤","🔡","🔠","🆖","🆗","🆙","🆒","🆕",
            "🆓","0️⃣","1️⃣","2️⃣","3️⃣","4️⃣","5️⃣","6️⃣","7️⃣","8️⃣","9️⃣","🔟","🔢","#️⃣","*️⃣","⏏️",
            "▶️","⏸️","⏯️","⏹️","⏺️","⏭️","⏮️","⏩","⏪","⏫","⏬","◀️","🔼","🔽","➡️","⬅️",
            "⬆️","⬇️","↗️","↘️","↙️","↖️","↕️","↔️","↪️","↩️","⤴️","⤵️","🔀","🔁","🔂","🔄",
            "🔃","🎵","🎶","➕","➖","➗","✖️","🟰","♾️","💲","💱","™️","©️","®️","👁️‍🗨️","🔚",
            "🔙","🔛","🔝","🔜","〰️","➰","➿","✔️","☑️","🔘","🔴","🟠","🟡","🟢","🔵","🟣",
            "⚫","⚪","🟤","🔺","🔻","🔸","🔹","🔶","🔷","🔳","🔲","▪️","▫️","◾","◽","◼️",
            "◻️","🟥","🟧","🟨","🟩","🟦","🟪","⬛","⬜","🟫","🔈","🔇","🔉","🔊","🔔","🔕",
            "📣","📢","💬","💭","🗯️","♠️","♣️","♥️","♦️","🃏","🎴","🀄","🕐","🕑","🕒","🕓",
            "🕔","🕕","🕖","🕗","🕘","🕙","🕚","🕛","🕜","🕝","🕞","🕟","🕠","🕡","🕢","🕣",
            "🕤","🕥","🕦","🕧"
        ),
        "🏳️" to listOf(
            "🏁","🚩","🎌","🏴","🏳️","🏳️‍🌈","🏳️‍⚧️","🏴‍☠️","🇧🇩","🇮🇳","🇵🇰","🇳🇵","🇱🇰","🇲🇻","🇧🇹","🇦🇫",
            "🇺🇸","🇬🇧","🇨🇦","🇦🇺","🇩🇪","🇫🇷","🇮🇹","🇪🇸","🇵🇹","🇳🇱","🇧🇪","🇨🇭","🇦🇹","🇸🇪","🇳🇴","🇩🇰",
            "🇫🇮","🇮🇪","🇵🇱","🇨🇿","🇸🇰","🇭🇺","🇷🇴","🇧🇬","🇬🇷","🇹🇷","🇷🇺","🇺🇦","🇯🇵","🇰🇷","🇨🇳","🇹🇼",
            "🇭🇰","🇸🇬","🇲🇾","🇮🇩","🇹🇭","🇻🇳","🇵🇭","🇲🇲","🇰🇭","🇱🇦","🇸🇦","🇦🇪","🇶🇦","🇰🇼","🇴🇲","🇧🇭",
            "🇮🇶","🇮🇷","🇮🇱","🇵🇸","🇪🇬","🇳🇬","🇰🇪","🇿🇦","🇲🇦","🇩🇿","🇹🇳","🇧🇷","🇦🇷","🇨🇱","🇵🇪","🇨🇴",
            "🇲🇽","🇳🇿"
        )
    )

    private fun fillEmojiGrid(content: LinearLayout) {
        // Category bar, like Gboard
        val cats = rowContainer()
        emojiCategories.forEachIndexed { index, (icon, _) ->
            cats.addView(key(
                if (index == emojiCategory) "$icon ✓" else icon,
                1f, heightDp = 46, transparent = true
            ) {
                emojiCategory = index
                renderBody()
            })
        }
        content.addView(cats)
        val emojis = emojiCategories[emojiCategory].second
        emojis.chunked(8).forEach { chunk ->
            val layout = rowContainer()
            for (emoji in chunk) {
                layout.addView(key(emoji, 1f, heightDp = 48) { commit(emoji) })
            }
            repeat(8 - chunk.size) { layout.addView(spacer(1f)) }
            content.addView(layout)
        }
    }

    /** Search bar shown above the MAIN keyboard while typing a GIF query. */
    private fun gifSearchBar(): LinearLayout {
        val bar = rowContainer()
        bar.addView(iconKey(R.drawable.ic_search, 0.8f, heightDp = 46, transparent = true) {
            finishGifSearch()
        })
        bar.addView(key(
            if (gifQuery.isEmpty()) "Search Tenor GIFs…" else gifQuery,
            4f, heightDp = 46, transparent = true
        ) { })
        bar.addView(key("Search", 1.4f, heightDp = 46) { finishGifSearch() })
        bar.addView(key("✕", 0.8f, heightDp = 46, transparent = true) {
            gifTyping = false
            panel = Panel.EMOJI
            emojiTabGif = true
            render()
        })
        return bar
    }

    private fun finishGifSearch() {
        gifTyping = false
        panel = Panel.EMOJI
        emojiTabGif = true
        searchTenor()
    }

    private fun fillGifSearch(content: LinearLayout) {
        // Only a search icon/bar here. Tapping it opens the MAIN keyboard
        // to type the query — no separate mini keyboard.
        val bar = rowContainer()
        bar.addView(iconKey(R.drawable.ic_search, 0.9f, heightDp = 50, transparent = true) {
            gifTyping = true
            panel = Panel.NONE
            render()
        })
        bar.addView(key(
            if (gifQuery.isEmpty()) gifStatus else gifQuery,
            5f, heightDp = 50, transparent = true
        ) {
            gifTyping = true
            panel = Panel.NONE
            render()
        })
        content.addView(bar)
        // Tenor results grid (preview images, tap to send the GIF)
        gifResults.chunked(4).forEach { chunk ->
            val layout = rowContainer()
            for ((previewUrl, gifUrl) in chunk) {
                val button = ImageButton(this).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(theme().key)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(84), 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                    setOnClickListener { sendGif(gifUrl) }
                }
                layout.addView(button)
                Thread {
                    try {
                        val bytes = URL(previewUrl).openStream().use { it.readBytes() }
                        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        handler.post { button.setImageBitmap(bitmap) }
                    } catch (e: Exception) {
                        // preview failed; button stays blank
                    }
                }.start()
            }
            content.addView(layout)
        }
    }

    private fun searchTenor() {
        val apiKey = getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)
            .getString(Layouts.KEY_TENOR_KEY, "").orEmpty()
        if (apiKey.isBlank()) {
            gifStatus = "Add your Tenor API key in the app first (free from Google Cloud)."
            render()
            return
        }
        if (gifQuery.isBlank()) return
        gifStatus = "Searching Tenor…"
        render()
        val query = URLEncoder.encode(gifQuery.trim(), "UTF-8")
        Thread {
            val results = try {
                val url = "https://tenor.googleapis.com/v2/search?q=$query" +
                    "&key=$apiKey&client_key=burg_board&limit=12&media_filter=tinygif,gif"
                val connection = URL(url).openConnection() as HttpsURLConnection
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val items = org.json.JSONObject(body).getJSONArray("results")
                List(items.length()) { i ->
                    val formats = items.getJSONObject(i).getJSONObject("media_formats")
                    Pair(
                        formats.getJSONObject("tinygif").getString("url"),
                        formats.getJSONObject("gif").getString("url")
                    )
                }
            } catch (e: Exception) {
                emptyList()
            }
            handler.post {
                gifResults = results
                gifStatus = if (results.isEmpty()) {
                    "No GIFs found. Check the Tenor key / internet."
                } else {
                    "Tap a GIF to send it"
                }
                render()
            }
        }.start()
    }

    private fun sendGif(gifUrl: String) {
        Thread {
            try {
                val file = java.io.File(cacheDir, "shared-${System.currentTimeMillis()}.gif")
                URL(gifUrl).openStream().use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                val uri = Uri.parse("content://app.newkeyboard.gifprovider/${file.name}")
                val info = InputContentInfo(uri, android.content.ClipDescription("GIF", arrayOf("image/gif")), null)
                handler.post {
                    val sent = currentInputConnection?.commitContent(
                        info,
                        android.view.inputmethod.InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                        null
                    ) ?: false
                    if (!sent) {
                        gifStatus = "This app does not accept GIFs here."
                        render()
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    gifStatus = "GIF download failed."
                    render()
                }
            }
        }.start()
    }

    // ---------- translate ----------

    private fun fillTranslate(content: LinearLayout) {
        content.addView(panelText(translateStatus))
        if (translateResult.isNotEmpty()) {
            content.addView(panelText(translateResult))
        }
        val actions = rowContainer()
        actions.addView(key(
            if (translateTarget == "bn") "→ বাংলা" else "→ English", 1f
        ) {
            translateTarget = if (translateTarget == "bn") "en" else "bn"
            render()
        })
        actions.addView(key("Translate", 1.4f) { runTranslate() })
        actions.addView(key("Insert result", 1.4f) {
            if (translateResult.isNotEmpty()) {
                commit(translateResult)
                panel = Panel.NONE
                render()
            }
        })
        content.addView(actions)
    }

    private fun runTranslate() {
        val selected = currentInputConnection?.getSelectedText(0)?.toString()
        val source = selected?.takeIf { it.isNotBlank() }
            ?: clipHistory().firstOrNull()
        if (source.isNullOrBlank()) {
            translateStatus = "Nothing to translate. Select text or copy something first."
            render()
            return
        }
        translateStatus = "Translating…"
        render()
        val target = translateTarget
        Thread {
            val result = try {
                val query = URLEncoder.encode(source, "UTF-8")
                val url = "https://translate.googleapis.com/translate_a/single" +
                    "?client=gtx&sl=auto&tl=$target&dt=t&q=$query"
                val connection = URL(url).openConnection() as HttpsURLConnection
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val segments = JSONArray(body).getJSONArray(0)
                buildString {
                    for (i in 0 until segments.length()) {
                        append(segments.getJSONArray(i).optString(0))
                    }
                }
            } catch (e: Exception) {
                ""
            }
            handler.post {
                if (result.isBlank()) {
                    translateStatus = "Translation failed. Check internet and try again."
                } else {
                    translateStatus = "Done:"
                    translateResult = result
                }
                render()
            }
        }.start()
    }

    // ---------- letter rows ----------

    private fun thirdRow(labels: List<String>): LinearLayout {
        val layout = rowContainer()
        layout.addView(iconKey(
            R.drawable.ic_shift, 1.5f,
            highlight = capsLock || shifted
        ) {
            val now = System.currentTimeMillis()
            if (now - lastShiftTap < 350) {
                // Double tap: caps lock, like Gboard
                capsLock = !capsLock
                shifted = capsLock
            } else if (capsLock) {
                capsLock = false
                shifted = false
            } else {
                shifted = !shifted
            }
            lastShiftTap = now
            render()
        })
        for (label in labels) {
            if (layout().type != "avro" && isBangla()) {
                layout.addView(key(displayLabel(label), 1f) {
                    commit(label)
                    if (shifted && !capsLock) {
                        shifted = false
                        render()
                    }
                })
            } else {
                layout.addView(letterKey(label))
            }
        }
        layout.addView(backspaceKey(1.5f))
        return layout
    }

    private fun symbolThirdRow(toggleLabel: String, labels: List<String>): LinearLayout {
        val layout = rowContainer()
        layout.addView(key(toggleLabel, 1.5f) {
            symbols = if (symbols == 1) 2 else 1
            renderBody()
        })
        for (label in labels) {
            layout.addView(key(label, 1f) { commit(label) })
        }
        layout.addView(backspaceKey(1.5f))
        return layout
    }

    /** Bottom row: ?123 , emoji [spacebar dead centre] . enter.
     *  Emoji icon sits left of the spacebar like Gboard; weights keep
     *  the spacebar centred. Emoji key opens the emoji/GIF section. */
    private fun bottomRow(): LinearLayout {
        val layout = rowContainer()
        layout.addView(key(if (symbols == 0) "?123" else "ABC", 1.0f) {
            symbols = if (symbols == 0) 1 else 0
            panel = Panel.NONE
            renderBody()
        })
        layout.addView(key(",", 0.65f) { commit(",") })
        layout.addView(iconKey(R.drawable.ic_emoji, 0.85f, iconPaddingDp = 3) {
            panel = if (panel == Panel.EMOJI) Panel.NONE else Panel.EMOJI
            renderBody()
        })
        layout.addView(key(layout().name, 3.8f) { commit(" ") })
        layout.addView(key(".", 0.75f) { commit(".") })
        layout.addView(iconKey(R.drawable.ic_enter, 1.75f, iconPaddingDp = 7) { enter() })
        return layout
    }

    private fun row(labels: List<String>, weightPad: Float = 0f): LinearLayout {
        val layout = rowContainer()
        if (weightPad > 0f) layout.addView(spacer(weightPad))
        for (label in labels) {
            if (!isBangla() && label.length == 1 && label[0].isLetter()) {
                layout.addView(letterKey(label))
            } else {
                layout.addView(key(displayLabel(label), 1f) {
                    commit(label)
                    if (isBangla() && shifted && !capsLock) {
                        shifted = false
                        render()
                    }
                })
            }
        }
        if (weightPad > 0f) layout.addView(spacer(weightPad))
        return layout
    }

    /** Vowel signs look broken alone on a key; show the full vowel like
     *  Gboard does, but still commit the sign itself. */
    private fun displayLabel(label: String): String = when (label) {
        "ৃ" -> "ঋ"; "ু" -> "উ"; "ি" -> "ই"; "া" -> "আ"; "ো" -> "ও"; "ে" -> "এ"
        "ূ" -> "ঊ"; "ী" -> "ঈ"; "ৌ" -> "ঔ"; "ৈ" -> "ঐ"
        else -> label
    }

    private fun letterKey(letter: String): Button {
        val shown = if (shifted) letter.uppercase() else letter
        return key(shown, 1f) { onLetter(letter) }
    }

    /** Single entry point for letters — the Bangla engine will hook in here. */
    private fun onLetter(letter: String) {
        if (layout().type == "avro") {
            avroBuffer += if (shifted) letter.uppercase() else letter
            currentInputConnection?.setComposingText(Avro.convert(avroBuffer), 1)
            if (shifted && !capsLock) {
                shifted = false
                render()
            }
            return
        }
        commit(if (shifted || capsLock) letter.uppercase() else letter)
        if (shifted && !capsLock) {
            shifted = false
            render()
        }
    }

    private fun backspaceKey(weight: Float): ImageButton {
        val button = iconKey(R.drawable.ic_backspace, weight) { backspace() }
        var repeating: Runnable? = null
        button.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    val runnable = object : Runnable {
                        override fun run() {
                            backspace()
                            handler.postDelayed(this, 50)
                        }
                    }
                    repeating = runnable
                    handler.postDelayed(runnable, 450)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    repeating?.let { handler.removeCallbacks(it) }
                    repeating = null
                }
            }
            false // let the normal click (single delete) still fire
        }
        return button
    }

    private fun iconKey(
        icon: Int,
        weight: Float,
        heightDp: Int = 50,
        transparent: Boolean = false,
        iconPaddingDp: Int = 9,
        highlight: Boolean = false,
        action: () -> Unit
    ): ImageButton {
        val theme = theme()
        return ImageButton(this).apply {
            setImageResource(icon)
            setColorFilter(theme.text)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp))
            background = if (transparent) null else GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
                setColor(if (highlight) theme.bg else theme.key)
                if (highlight) setStroke(dp(2), theme.text)
            }
            layoutParams = LinearLayout.LayoutParams(0, scaledDp(heightDp), weight).apply {
                setMargins(dp(1), dp(2), dp(1), dp(2))
            }
            setOnClickListener { action() }
        }
    }

    private val englishWords = listOf(
        "the", "and", "you", "that", "have", "for", "with", "this", "will", "your",
        "from", "they", "know", "want", "been", "good", "much", "some", "time", "very",
        "when", "come", "here", "just", "like", "long", "make", "many", "more", "only",
        "over", "such", "take", "than", "them", "well", "were", "hello", "thanks", "please",
        "sorry", "today", "tomorrow", "morning", "night", "love", "happy", "keyboard", "phone"
    )
    private val banglaWords = listOf(
        "আমি", "তুমি", "আপনি", "কেমন", "আছো", "ভালো", "ধন্যবাদ", "আজকে", "কালকে", "এখন",
        "কোথায়", "কেন", "কী", "হ্যাঁ", "না", "ঠিক", "আছে", "হবে", "করো", "যাও",
        "আসো", "খাবো", "বাংলা", "ঢাকা", "সিলেট", "বন্ধু", "ভাই", "মা", "বাবা", "কাজ"
    )

    // ---------- primitives ----------

    private fun key(
        label: String,
        weight: Float,
        heightDp: Int = 50,
        transparent: Boolean = false,
        action: () -> Unit
    ): Button {
        val theme = theme()
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = if (label.length > 2) 14f else 21f
            setTextColor(theme.text)
            background = if (transparent) null else GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
                setColor(theme.key)
            }
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(0, scaledDp(heightDp), weight).apply {
                setMargins(dp(1), dp(2), dp(1), dp(2))
            }
            setOnClickListener { action() }
            if (!transparent && label.length == 1 && prefBool("key_popup", true)) {
                setOnTouchListener { view, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> showKeyPopup(view, label)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hideKeyPopup()
                    }
                    false
                }
            }
        }
    }

    /** Gboard-style circular key preview floating above the pressed key. */
    private fun showKeyPopup(anchor: View, label: String) {
        hideKeyPopup()
        val theme = theme()
        val bubble = TextView(this).apply {
            text = label
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(theme.text)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(theme.key)
                setStroke(dp(1), theme.bg)
            }
        }
        val size = dp(62)
        val popup = PopupWindow(bubble, size, size, false).apply {
            isTouchable = false
            isClippingEnabled = false
        }
        val location = IntArray(2)
        anchor.getLocationInWindow(location)
        val x = location[0] + anchor.width / 2 - size / 2
        val y = location[1] - size - dp(6)
        try {
            popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            keyPopup = popup
        } catch (e: Exception) {
            keyPopup = null
        }
    }

    private fun hideKeyPopup() {
        try { keyPopup?.dismiss() } catch (e: Exception) { }
        keyPopup = null
    }

    private fun rowContainer(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun spacer(weight: Float): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, dp(56), weight)
    }

    private fun commit(text: String) {
        if (gifTyping) {
            gifQuery += text
            render()
            return
        }
        if (avroBuffer.isNotEmpty() && text == " ") {
            currentInputConnection?.commitText(Avro.convert(avroBuffer) + " ", 1)
            avroBuffer = ""
            currentWord = ""
            updateSuggestions()
            return
        }
        currentInputConnection?.commitText(text, 1)
        lastEndedWord = text in listOf(" ", ".", ",", "!", "?")
        currentWord = when {
            text.length == 1 && (text[0].isLetter() || text[0].code in 0x0980..0x09FF) ->
                currentWord + text
            else -> ""
        }
        updateSuggestions()
    }

    private fun backspace() {
        if (gifTyping) {
            gifQuery = gifQuery.dropLast(1)
            render()
            return
        }
        currentInputConnection?.deleteSurroundingText(1, 0)
        if (avroBuffer.isNotEmpty()) {
            avroBuffer = avroBuffer.dropLast(1)
            currentInputConnection?.setComposingText(Avro.convert(avroBuffer), 1)
        }
        if (currentWord.isNotEmpty()) currentWord = currentWord.dropLast(1)
        updateSuggestions()
    }

    private fun enter() {
        if (gifTyping) {
            finishGifSearch()
            return
        }
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
