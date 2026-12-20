package org.folio.reader

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import kotlin.concurrent.thread

private enum class Screen {
    READER, EDIT, PAGES, SAVED, ADDRESS, MENU, PUBLISH, KEY, COMPOSER, GEMINI_INPUT
}

private enum class SourceKind { LOCAL, MIRROR, GEMINI }
private enum class RenderMode { FOLIO, GEMINI, PLAIN, IMAGE }

private data class Palette(
    val bg: Int, val surface: Int, val surface2: Int, val text: Int,
    val muted: Int, val accent: Int, val accentSoft: Int, val border: Int,
    val ok: Int, val warn: Int, val bad: Int, val lightBars: Boolean
)

private data class HistEntry(
    val kind: SourceKind,
    val uri: String,
    val mirrorState: MirrorState?
)

private data class MirrorState(
    val baseUrl: String,
    val pinnedKey: String,
    val manifest: ParsedManifest,
    val sigOk: Boolean,
    val sigReason: String
)

class MainActivity : Activity() {
    private val REQ_IMPORT_FILE = 42
    private val REQ_FORM_FILE = 43

    private lateinit var pages: LinkedHashMap<String, String>
    private lateinit var prefs: Prefs
    private lateinit var bookmarks: MutableList<Bookmark>

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var topLine: View
    private lateinit var panelHost: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var backBtn: TextView
    private lateinit var pagesBtn: TextView
    private lateinit var editBtn: TextView
    private lateinit var bmBtn: TextView
    private lateinit var menuBtn: TextView

    private var readerScroll: ScrollView? = null
    private var readerBmIcon: TextView? = null
    private var publishStatusView: TextView? = null
    private val anchorViews = mutableMapOf<String, View>()

    private var screen: Screen = Screen.READER
    private var sourceKind: SourceKind = SourceKind.LOCAL
    private var renderMode: RenderMode = RenderMode.FOLIO
    private var currentUri = "folio://local/index.folio"
    private var currentRaw = ""
    private var currentBitmap: Bitmap? = null
    private var currentTitle = "Folio"
    private var currentBadge = "Local"
    private var currentBadgeKind = ""
    private var mirror: MirrorState? = null
    private val history = ArrayDeque<HistEntry>()

    // Inline editor state
    private var editingPath = "/index.folio"
    private var editDraft = ""
    private var editPreviewMode = false
    private var confirmDeletePending = false
    private var confirmResetPending = false

    // Composer / text/folio-form state
    private var composerUri = "/guestbook.form"
    private var composerLabel = "Submit"
    private var formPickedFileName = ""
    private var formPickedFileSize = 0

    // Gemini input (10/11) prompt state
    private var gemPromptUrl = ""
    private var gemPromptText = ""
    private var gemPromptSecret = false

    // Publish status state
    private var publishStatusText = ""
    private var publishBusy = false
    private var publishResultUrl = ""
    private var publishResultKey = ""

    // Key host-id derivation preview
    private var keyPreviewHost = "example.org"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pages = FolioCore.loadPages(this)
        prefs = FolioCore.loadPrefs(this)
        bookmarks = FolioCore.loadBookmarks(this)

        buildShell()
        showLocal("/index.folio", null)
        intent?.data?.toString()?.let { handleDeepLink(it) }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.data?.toString()?.let { handleDeepLink(it) }
    }

    private fun handleDeepLink(uri: String) {
        when {
            uri.startsWith("gemini://", true) -> navigate(uri)
            uri.startsWith("folio://local", true) -> navigate(uri)
            uri.startsWith("folio://", true) -> resolveFolioHost(uri)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun palette(): Palette = when (prefs.theme) {
        "light" -> Palette(
            Color.parseColor("#FAFAFA"), Color.parseColor("#F1F2F4"), Color.parseColor("#E6E8EC"),
            Color.parseColor("#1C1F24"), Color.parseColor("#606773"), Color.parseColor("#2457A6"),
            Color.argb(26, 36, 87, 166), Color.parseColor("#DDE0E6"), Color.parseColor("#1F6B3A"),
            Color.parseColor("#965B00"), Color.parseColor("#B02626"), true
        )
        "dark" -> Palette(
            Color.parseColor("#17181B"), Color.parseColor("#212328"), Color.parseColor("#2B2E35"),
            Color.parseColor("#E6E4DE"), Color.parseColor("#9899A2"), Color.parseColor("#9BB8F5"),
            Color.argb(34, 155, 184, 245), Color.parseColor("#31343C"), Color.parseColor("#79C993"),
            Color.parseColor("#E6B467"), Color.parseColor("#EB7F7F"), false
        )
        "amoled" -> Palette(
            Color.parseColor("#000000"), Color.parseColor("#0E0E10"), Color.parseColor("#18181B"),
            Color.parseColor("#E8E6E0"), Color.parseColor("#8C8D94"), Color.parseColor("#9EC0FF"),
            Color.argb(36, 158, 192, 255), Color.parseColor("#242429"), Color.parseColor("#76CC91"),
            Color.parseColor("#E8B86B"), Color.parseColor("#ED8282"), false
        )
        else -> Palette(
            Color.parseColor("#F6F1E7"), Color.parseColor("#EFE8DA"), Color.parseColor("#E6DCC8"),
            Color.parseColor("#2A241D"), Color.parseColor("#6F6354"), Color.parseColor("#7A4B2A"),
            Color.argb(28, 122, 75, 42), Color.parseColor("#D8CCB5"), Color.parseColor("#2E6B3F"),
            Color.parseColor("#9A5A14"), Color.parseColor("#9C2B2B"), true
        )
    }

    private fun bodyTypeface(): Typeface = when (prefs.font) {
        "sans" -> Typeface.SANS_SERIF
        "mono" -> Typeface.MONOSPACE
        else -> Typeface.SERIF
    }

    private fun box(fill: Int, stroke: Int, radiusDp: Int, strokePx: Int = 2): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokePx > 0) setStroke(strokePx, stroke)
        }

    private fun divider(p: Palette, vMarginDp: Int = 12): View = View(this).apply {
        setBackgroundColor(p.border)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1).coerceAtLeast(1)).apply {
            topMargin = dp(vMarginDp)
            bottomMargin = dp(vMarginDp)
        }
    }

    private fun buildShell() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }
        rootLayout.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bar = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bar.left, bar.top, bar.right, bar.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
            }
            insets
        }
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        topLine = View(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 1) }
        panelHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(5), dp(4), dp(5))
        }
        fun navTab(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(2), dp(8), dp(2), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
        backBtn = navTab("←\nBack") { goBack() }
        pagesBtn = navTab("▤\nPages") { openScreen(Screen.PAGES) }
        editBtn = navTab("✎\nEdit") { beginInlineEdit() }
        bmBtn = navTab("★\nSaved") { openScreen(Screen.SAVED) }
        menuBtn = navTab("Aa\nMenu") { confirmResetPending = false; openScreen(Screen.MENU) }
        listOf(backBtn, pagesBtn, editBtn, bmBtn, menuBtn).forEach { bottomBar.addView(it) }

        rootLayout.addView(topBar)
        rootLayout.addView(topLine)
        rootLayout.addView(panelHost)
        rootLayout.addView(bottomBar)
        setContentView(rootLayout)
    }

    @Suppress("DEPRECATION")
    private fun applyPalette() {
        val p = palette()
        rootLayout.setBackgroundColor(p.bg)
        topBar.setBackgroundColor(p.bg)
        topLine.setBackgroundColor(p.border)
        panelHost.setBackgroundColor(p.bg)
        bottomBar.setBackgroundColor(p.bg)
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (p.lightBars) mask else 0, mask)
        }
        bottomBar.visibility = if (screen == Screen.EDIT) View.GONE else View.VISIBLE
        backBtn.setTextColor(p.text)
        pagesBtn.setTextColor(if (screen == Screen.PAGES) p.accent else p.text)
        editBtn.setTextColor(if (screen == Screen.EDIT) p.accent else p.text)
        bmBtn.setTextColor(if (screen == Screen.SAVED) p.accent else p.text)
        menuBtn.setTextColor(if (screen in setOf(Screen.MENU, Screen.PUBLISH, Screen.KEY)) p.accent else p.text)

        backBtn.alpha = if (history.isEmpty() && screen == Screen.READER) 0.35f else 1f
        backBtn.isEnabled = history.isNotEmpty() || screen != Screen.READER
        editBtn.alpha = if (sourceKind != SourceKind.LOCAL) 0.35f else 1f
        editBtn.isEnabled = sourceKind == SourceKind.LOCAL
    }

    private fun openScreen(next: Screen) {
        screen = next
        renderCurrentScreen()
    }

    private fun renderCurrentScreen() {
        applyPalette()
        topBar.removeAllViews()
        panelHost.removeAllViews()
        readerBmIcon = null
        publishStatusView = null
        val p = palette()
        when (screen) {
            Screen.READER -> renderReaderScreen(p)
            Screen.EDIT -> renderEditScreen(p)
            Screen.PAGES -> renderPagesScreen(p)
            Screen.SAVED -> renderSavedScreen(p)
            Screen.ADDRESS -> renderAddressScreen(p)
            Screen.MENU -> renderMenuScreen(p)
            Screen.PUBLISH -> renderPublishScreen(p)
            Screen.KEY -> renderKeyScreen(p)
            Screen.COMPOSER -> renderComposerScreen(p)
            Screen.GEMINI_INPUT -> renderGeminiInputScreen(p)
        }
    }

    /* ---------- Shared widgets ---------- */

    private fun headerBackButton(p: Palette, onTap: () -> Unit): TextView = TextView(this).apply {
        text = "←"
        setTextColor(p.text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setPadding(dp(8), dp(4), dp(14), dp(4))
        setOnClickListener { onTap() }
    }

    private fun topTitle(title: String, p: Palette): TextView = TextView(this).apply {
        text = title
        setTextColor(p.text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    }

    private fun pillAction(label: String, p: Palette, primary: Boolean = false, onTap: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(if (primary) p.bg else p.text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setPadding(dp(13), dp(6), dp(13), dp(6))
        background = box(if (primary) p.accent else p.surface, if (primary) p.accent else p.border, 99, 1)
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(6) }
        setOnClickListener { onTap() }
    }

    private fun fieldLabel(label: String, p: Palette): TextView = TextView(this).apply {
        text = label.uppercase(Locale.ROOT)
        setTextColor(p.muted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(12)
            bottomMargin = dp(4)
        }
    }

    private fun styledInput(
        hintText: String,
        value: String,
        p: Palette,
        inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT
    ): EditText = EditText(this).apply {
        hint = hintText
        setHintTextColor(p.muted)
        setText(value)
        setTextColor(p.text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        typeface = Typeface.SANS_SERIF
        inputType = inputTypeFlags
        setPadding(dp(13), dp(10), dp(13), dp(10))
        background = box(p.surface, p.border, 10, 2)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    }

    private fun actionBtn(
        label: String,
        p: Palette,
        primary: Boolean = false,
        danger: Boolean = false,
        onTap: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        val fg = when {
            primary -> p.bg
            danger -> p.bad
            else -> p.text
        }
        val bgCol = if (primary) p.accent else p.surface
        val strokeCol = when {
            primary -> p.accent
            danger -> p.bad
            else -> p.border
        }
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        background = box(bgCol, strokeCol, 10, 2)
        setOnClickListener { onTap() }
    }

    private fun scrollablePanel(p: Palette): Pair<ScrollView, LinearLayout> {
        val sv = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            setBackgroundColor(p.bg)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(30))
        }
        sv.addView(col)
        return sv to col
    }

    /* ---------- 1. READER SCREEN ---------- */

    private fun renderReaderScreen(p: Palette) {
        val badgeColor = when (currentBadgeKind) {
            "ok" -> p.ok; "warn" -> p.warn; "bad" -> p.bad; else -> p.muted
        }
        val addrPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(10), dp(2))
            background = box(p.surface, p.border, 99, 2)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        addrPill.addView(TextView(this).apply {
            text = currentBadge
            setTextColor(badgeColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = box(p.bg, badgeColor, 99, 1)
            setOnClickListener { openScreen(Screen.ADDRESS) }
        })
        addrPill.addView(EditText(this).apply {
            setText(currentUri)
            setTextColor(p.text)
            setHintTextColor(p.muted)
            hint = "gemini://, folio://, or /path"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.MONOSPACE
            setBackgroundColor(Color.TRANSPARENT)
            isSingleLine = true
            setSelectAllOnFocus(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(8), dp(7), dp(4), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    val raw = v.text.toString().trim()
                    val imm = this@MainActivity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.hideSoftInputFromWindow(v.windowToken, 0)
                    v.clearFocus()
                    rootLayout.requestFocus()
                    if (raw.isNotEmpty()) submitAddress(raw)
                    true
                } else false
            }
        })
        val bmIcon = TextView(this).apply {
            text = if (bookmarks.any { it.uri == currentUri }) "★" else "☆"
            setTextColor(p.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setPadding(dp(12), dp(4), dp(6), dp(4))
            setOnClickListener { toggleBookmark() }
        }
        readerBmIcon = bmIcon
        topBar.addView(addrPill)
        topBar.addView(bmIcon)

        val (sv, col) = scrollablePanel(p)
        readerScroll = sv
        currentTitle = when (renderMode) {
            RenderMode.IMAGE -> {
                currentBitmap?.let { bmp ->
                    col.addView(ImageView(this).apply {
                        setImageBitmap(bmp)
                        adjustViewBounds = true
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    })
                }
                currentUri.substringAfterLast('/').ifEmpty { "Image" }
            }
            RenderMode.PLAIN -> {
                val hs = HorizontalScrollView(this)
                hs.addView(TextView(this).apply {
                    text = currentRaw
                    setTextColor(p.text)
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setLineSpacing(0f, 1.3f)
                })
                col.addView(hs)
                currentUri.substringAfterLast('/').ifEmpty { "Plain Text" }
            }
            RenderMode.GEMINI -> renderGemtextInto(currentRaw, col, p)
            RenderMode.FOLIO -> renderFolioInto(currentRaw, col, p)
        }
        panelHost.addView(sv)
        rootLayout.requestFocus()
    }

    private fun renderGemtextInto(raw: String, container: LinearLayout, p: Palette): String {
        val tf = bodyTypeface()
        val sz = prefs.sizeSp.toFloat()
        container.removeAllViews()
        anchorViews.clear()
        val seen = mutableMapOf<String, Int>()
        var firstH1 = ""
        val lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.startsWith(FolioCore.FENCE) -> {
                    val cap = l.substring(3).trim()
                    val buf = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].startsWith(FolioCore.FENCE)) {
                        buf.add(lines[i]); i++
                    }
                    if (i < lines.size) i++
                    container.addView(makePreBlock(cap, buf.joinToString("\n"), p))
                }
                l.startsWith("=>") -> {
                    val rest = l.substring(2).trim()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(rest)
                    if (m != null) {
                        val rawLink = m.groupValues[1]
                        val lbl = m.groupValues[2].ifBlank { rawLink }
                        val resolved = FolioCore.resolveUri(currentUri, rawLink)
                        val isExt = resolved.startsWith("http://", true) || resolved.startsWith("https://", true)
                        container.addView(makeLinkCard(if (isExt) "↗" else "=>", lbl, if (lbl != rawLink) rawLink else "", false, p) {
                            navigate(resolved)
                        })
                    }
                    i++
                }
                l.startsWith("#") -> {
                    val level = l.takeWhile { it == '#' }.length.coerceAtMost(3)
                    val txt = l.substring(level).trim()
                    if (level == 1 && firstH1.isEmpty()) firstH1 = txt
                    val slug = FolioCore.slugify(txt, seen)
                    val tv = TextView(this).apply {
                        text = txt
                        setTextColor(p.text)
                        typeface = Typeface.create(tf, Typeface.BOLD)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, when (level) { 1 -> sz * 1.45f; 2 -> sz * 1.2f; else -> sz * 1.07f })
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(if (container.childCount == 0) 2 else 14)
                            bottomMargin = dp(6)
                        }
                    }
                    anchorViews[slug] = tv
                    container.addView(tv)
                    i++
                }
                l.startsWith("* ") -> {
                    container.addView(TextView(this).apply {
                        text = "•  ${l.substring(2)}"
                        setTextColor(p.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, sz)
                        typeface = tf
                        setLineSpacing(0f, 1.26f)
                        setPadding(dp(8), dp(1), 0, dp(4))
                    })
                    i++
                }
                l.startsWith(">") -> {
                    container.addView(TextView(this).apply {
                        text = l.removePrefix(">").trimStart()
                        setTextColor(p.muted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, sz * 0.96f)
                        typeface = Typeface.create(tf, Typeface.ITALIC)
                        setPadding(dp(12), dp(6), dp(10), dp(6))
                        background = box(p.surface, p.accent, 6, 2)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(4); bottomMargin = dp(8)
                        }
                    })
                    i++
                }
                l.isBlank() -> {
                    container.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(8)) })
                    i++
                }
                else -> {
                    container.addView(TextView(this).apply {
                        text = l
                        setTextColor(p.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, sz)
                        typeface = tf
                        setLineSpacing(0f, 1.28f)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(2) }
                    })
                    i++
                }
            }
        }
        return firstH1.ifEmpty { currentUri.substringAfterLast('/').ifEmpty { currentUri } }
    }

    private fun makePreBlock(cap: String, body: String, p: Palette): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = box(p.surface, p.border, 10)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(6); bottomMargin = dp(12)
            }
        }
        if (cap.isNotEmpty()) {
            wrap.addView(TextView(this).apply {
                text = cap
                setTextColor(p.muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.MONOSPACE
                setBackgroundColor(p.surface2)
                setPadding(dp(12), dp(5), dp(12), dp(5))
            })
        }
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        hs.addView(TextView(this).apply {
            text = body
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(12), dp(10), dp(12), dp(10))
        })
        wrap.addView(hs)
        return wrap
    }

    private fun buildInlineSpannable(text: String, p: Palette): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length) { sb.append(text[i + 1]); i += 2; continue }
            if (ch == '`') {
                val end = text.indexOf('`', i + 1)
                if (end != -1) {
                    val s = sb.length
                    sb.append(text.substring(i + 1, end))
                    sb.setSpan(TypefaceSpan("monospace"), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(p.accent), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1; continue
                }
            }
            if (ch == '*' && i + 1 < text.length && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    val s = sb.length
                    sb.append(text.substring(i + 2, end))
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2; continue
                }
            }
            if (ch == '*' && i + 1 < text.length && text[i + 1] != ' ') {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && text[end - 1] != ' ') {
                    val s = sb.length
                    sb.append(text.substring(i + 1, end))
                    sb.setSpan(StyleSpan(Typeface.ITALIC), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1; continue
                }
            }
            if (ch == '[') {
                val cb = text.indexOf(']', i + 1)
                if (cb != -1 && cb + 1 < text.length && text[cb + 1] == '(') {
                    val cp = text.indexOf(')', cb + 2)
                    if (cp != -1) {
                        val lbl = text.substring(i + 1, cb)
                        val href = text.substring(cb + 2, cp).trim()
                        if (FolioCore.isSafeUrl(href)) {
                            val s = sb.length
                            sb.append(lbl.ifEmpty { href })
                            sb.setSpan(object : ClickableSpan() {
                                override fun onClick(widget: View) { navigate(href) }
                            }, s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sb.setSpan(ForegroundColorSpan(p.accent), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            sb.setSpan(UnderlineSpan(), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            i = cp + 1; continue
                        }
                    }
                }
            }
            sb.append(ch); i++
        }
        return sb
    }

    private fun renderFolioInto(raw: String, container: LinearLayout, p: Palette): String {
        val tf = bodyTypeface()
        val sz = prefs.sizeSp.toFloat()
        container.removeAllViews()
        anchorViews.clear()
        val doc = FolioCore.parseFrontmatter(raw)
        val seen = mutableMapOf<String, Int>()
        var firstH1 = ""

        if (doc.meta.isNotEmpty()) {
            val metaBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(6), dp(10), dp(6))
                background = box(p.surface, p.border, 10, 1)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(16) }
            }
            val top = listOfNotNull(
                doc.meta["author"],
                doc.meta["date"],
                doc.meta["lang"]?.uppercase(Locale.ROOT)
            ).joinToString(" · ")
            if (top.isNotEmpty()) {
                metaBox.addView(TextView(this).apply {
                    text = top
                    setTextColor(p.muted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                })
            }
            doc.meta["summary"]?.let {
                metaBox.addView(TextView(this).apply {
                    text = it
                    setTextColor(p.muted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.SANS_SERIF
                    setPadding(0, dp(2), 0, 0)
                })
            }
            container.addView(metaBox)
        }

        val para = mutableListOf<String>()
        fun flushPara() {
            if (para.isEmpty()) return
            val joined = buildString {
                para.forEachIndexed { idx, l ->
                    val br = l.endsWith("\\")
                    val clean = if (br) l.dropLast(1) else l
                    if (idx > 0 && !para[idx - 1].endsWith("\\")) append(' ')
                    append(clean)
                    if (br && idx < para.lastIndex) append('\n')
                }
            }
            container.addView(TextView(this).apply {
                text = buildInlineSpannable(joined, p)
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = Color.TRANSPARENT
                setTextColor(p.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sz)
                typeface = tf
                setLineSpacing(0f, 1.32f)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            })
            para.clear()
        }

        val lines = doc.lines
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.isBlank() -> { flushPara(); i++ }
                Regex("^-{3,}$").matches(l.trim()) -> { flushPara(); container.addView(divider(p, 14)); i++ }
                l.startsWith(FolioCore.FENCE) -> {
                    flushPara()
                    val cap = l.substring(3).trim()
                    val buf = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].startsWith(FolioCore.FENCE)) { buf.add(lines[i]); i++ }
                    if (i < lines.size) i++
                    container.addView(makePreBlock(cap, buf.joinToString("\n"), p))
                }
                Regex("^#{1,3}\\s+").containsMatchIn(l) -> {
                    flushPara()
                    val level = l.takeWhile { it == '#' }.length
                    val txt = l.substring(level).trim()
                    if (level == 1 && firstH1.isEmpty()) firstH1 = txt
                    val slug = FolioCore.slugify(txt, seen)
                    val tv = TextView(this).apply {
                        text = txt
                        setTextColor(p.text)
                        typeface = Typeface.create(tf, Typeface.BOLD)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, when (level) { 1 -> sz * 1.48f; 2 -> sz * 1.22f; else -> sz * 1.07f })
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(if (container.childCount == 0) 2 else 14)
                            bottomMargin = dp(8)
                        }
                    }
                    anchorViews[slug] = tv
                    container.addView(tv)
                    i++
                }
                l.startsWith("=> ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && FolioCore.isSafeUrl(m.groupValues[1])) {
                        val uri = m.groupValues[1]
                        val lbl = m.groupValues[2].ifBlank { uri }
                        container.addView(makeLinkCard("=>", lbl, if (lbl != uri) uri else "", false, p) { navigate(uri) })
                    }
                    i++
                }
                l.startsWith("=? ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && FolioCore.isSafeUrl(m.groupValues[1])) {
                        val targetU = m.groupValues[1]
                        val targetL = m.groupValues[2].ifBlank { "Submit to $targetU" }
                        container.addView(makeLinkCard("=?", targetL, "POST $targetU", true, p) {
                            composerUri = targetU
                            composerLabel = targetL
                            formPickedFileName = ""
                            formPickedFileSize = 0
                            openScreen(Screen.COMPOSER)
                        })
                    }
                    i++
                }
                l.startsWith("=! ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && FolioCore.isSafeUrl(m.groupValues[1])) {
                        container.addView(makeMediaCard(m.groupValues[1], m.groupValues[2].ifBlank { "Media" }, p))
                    }
                    i++
                }
                l.startsWith(">") -> {
                    flushPara()
                    val q = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith(">")) { q.add(lines[i].removePrefix(">").trimStart()); i++ }
                    container.addView(TextView(this).apply {
                        text = buildInlineSpannable(q.joinToString(" "), p)
                        setTextColor(p.muted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, sz * 0.96f)
                        typeface = Typeface.create(tf, Typeface.ITALIC)
                        setPadding(dp(14), dp(8), dp(12), dp(8))
                        background = box(p.surface, p.accent, 8, 2)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(6); bottomMargin = dp(12)
                        }
                    })
                }
                l.startsWith("|") -> {
                    flushPara()
                    val rows = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith("|")) { rows.add(lines[i]); i++ }
                    val split: (String) -> List<String> = { r -> r.trim().trim('|').split("|").map { it.trim() } }
                    val hasSep = rows.size >= 2 && Regex("^\\|?[\\s:-]+(\\|[\\s:-]+)+\\|?$").matches(rows[1].trim())
                    val hs = HorizontalScrollView(this).apply {
                        background = box(p.bg, p.border, 10)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(6); bottomMargin = dp(14)
                        }
                    }
                    val tbl = TableLayout(this)
                    if (hasSep) {
                        val tr = TableRow(this).apply { setBackgroundColor(p.surface) }
                        split(rows[0]).forEach {
                            tr.addView(TextView(this).apply {
                                text = it
                                setTextColor(p.text)
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                                setPadding(dp(12), dp(8), dp(12), dp(8))
                            })
                        }
                        tbl.addView(tr)
                    }
                    for (r in (if (hasSep) 2 else 0) until rows.size) {
                        val tr = TableRow(this)
                        split(rows[r]).forEach {
                            tr.addView(TextView(this).apply {
                                text = buildInlineSpannable(it, p)
                                setTextColor(p.text)
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                                typeface = Typeface.SANS_SERIF
                                setPadding(dp(12), dp(7), dp(12), dp(7))
                            })
                        }
                        tbl.addView(tr)
                    }
                    hs.addView(tbl)
                    container.addView(hs)
                }
                Regex("^\\s{0,2}(-\\s+|\\d+\\.\\s+)").containsMatchIn(l) -> {
                    flushPara()
                    val col = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
                    }
                    while (i < lines.size && Regex("^\\s{0,2}(-\\s+|\\d+\\.\\s+)").containsMatchIn(lines[i])) {
                        val rawLine = lines[i]
                        val indent = rawLine.takeWhile { it == ' ' }.length
                        val trimmed = rawLine.trimStart()
                        val marker = if (trimmed.startsWith("-")) "•" else trimmed.substringBefore(".") + "."
                        val itemText = trimmed.replace(Regex("^(-|\\d+\\.)\\s+"), "")
                        col.addView(TextView(this).apply {
                            text = buildInlineSpannable("$marker  $itemText", p)
                            movementMethod = LinkMovementMethod.getInstance()
                            setTextColor(p.text)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, sz)
                            typeface = tf
                            setLineSpacing(0f, 1.25f)
                            setPadding(dp(if (indent >= 2) 28 else 8), dp(2), 0, dp(4))
                        })
                        i++
                    }
                    container.addView(col)
                }
                else -> { para.add(l); i++ }
            }
        }
        flushPara()
        return doc.meta["title"] ?: firstH1.ifEmpty { currentUri.substringAfterLast('/') }
    }

    // Flat, borderless link row using only the => / =? / ↗ denoter
    private fun makeLinkCard(
        sigil: String,
        label: String,
        sub: String,
        isForm: Boolean,
        p: Palette,
        onTap: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(2), dp(6), dp(2), dp(6))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(1)
                bottomMargin = dp(2)
            }
            setOnClickListener { onTap() }
        }
        row.addView(TextView(this).apply {
            text = sigil
            setTextColor(p.accent)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(2), dp(8), 0)
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = label
            setTextColor(if (isForm) p.accent else p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, prefs.sizeSp.toFloat())
            typeface = bodyTypeface()
            setLineSpacing(0f, 1.2f)
        })
        if (sub.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = sub
                setTextColor(p.muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.MONOSPACE
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        row.addView(col)
        return row
    }

    private fun makeMediaCard(uri: String, alt: String, p: Palette): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = box(p.surface, p.border, 12)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(8); bottomMargin = dp(12)
            }
        }
        val header = TextView(this).apply {
            text = "▣  $alt\nTap to load · $uri"
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.SANS_SERIF
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        var loadedView: View? = null
        header.setOnClickListener {
            if (loadedView != null) {
                card.removeView(loadedView); loadedView = null
                header.text = "▣  $alt\nTap to load · $uri"; return@setOnClickListener
            }
            if (uri == "demo:noise-diagram") {
                val diag = TextView(this).apply {
                    text = "[Noise XX/IK]\n  Ed25519 + AEAD\n       ↓\n[F/1 Framing]\n  GET / HEAD / POST\n       ↓\n[text/folio]\n  Verified hash"
                    gravity = Gravity.CENTER
                    setTextColor(p.accent)
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setBackgroundColor(p.bg)
                    setPadding(dp(14), dp(16), dp(14), dp(16))
                }
                loadedView = diag; card.addView(diag)
                header.text = "▣  $alt\nTap to hide"; return@setOnClickListener
            }
            val resolved = if (uri.startsWith("http") || uri.startsWith("gemini://", true)) uri
            else if (sourceKind == SourceKind.MIRROR && mirror != null) mirror!!.baseUrl.trimEnd('/') + FolioCore.normalizePath(uri)
            else uri
            header.text = "▣  Loading $uri..."
            thread {
                try {
                    val bytes = if (resolved.startsWith("gemini://", true)) {
                        val r = FolioCore.GeminiClient.fetch(resolved)
                        if (r.status != 20) throw IllegalStateException("Gemini ${r.status}: ${r.meta}")
                        r.body
                    } else FolioCore.httpGetBytes(resolved)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalStateException("Unsupported image")
                    runOnUiThread {
                        val iv = ImageView(this).apply {
                            setImageBitmap(bmp); adjustViewBounds = true
                            setBackgroundColor(p.bg); setPadding(dp(8), dp(8), dp(8), dp(8))
                            contentDescription = alt
                        }
                        loadedView = iv; card.addView(iv); header.text = "▣  $alt\nTap to hide"
                    }
                } catch (e: Exception) {
                    runOnUiThread { header.text = "▣  Could not load ($uri): ${e.message}" }
                }
            }
        }
        card.addView(header)
        return card
    }

    /* ---------- 2. INLINE EDITOR ---------- */

    private fun beginInlineEdit(pathOverride: String? = null) {
        if (sourceKind != SourceKind.LOCAL && pathOverride == null) {
            toast("Remote pages are read-only"); return
        }
        editingPath = FolioCore.normalizePath(pathOverride ?: currentUri.removePrefix("folio://local"))
        editDraft = pages[editingPath] ?: ""
        editPreviewMode = false
        confirmDeletePending = false
        openScreen(Screen.EDIT)
    }

    private fun renderEditScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { confirmDeletePending = false; openScreen(Screen.READER) })
        topBar.addView(topTitle(editingPath, p))
        topBar.addView(pillAction(if (editPreviewMode) "Write" else "Preview", p) {
            editPreviewMode = !editPreviewMode; renderCurrentScreen()
        })
        topBar.addView(pillAction("Save", p, primary = true) {
            pages[editingPath] = editDraft
            FolioCore.savePages(this, pages)
            sourceKind = SourceKind.LOCAL; mirror = null; renderMode = RenderMode.FOLIO
            currentUri = "folio://local$editingPath"; currentRaw = editDraft
            currentBadge = "Local"; currentBadgeKind = ""
            openScreen(Screen.READER)
            toast("Saved $editingPath")
        })

        if (editPreviewMode) {
            val (sv, col) = scrollablePanel(p)
            renderFolioInto(editDraft, col, p)
            panelHost.addView(sv)
            return
        }

        val edScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            setBackgroundColor(p.bg)
            isFillViewport = true
        }
        val edWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(16))
        }
        val ed = EditText(this).apply {
            setText(editDraft)
            setTextColor(p.text)
            setHintTextColor(p.muted)
            hint = "Write text/folio..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.35f)
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(Color.TRANSPARENT)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { editDraft = s?.toString() ?: "" }
            })
        }
        edWrap.addView(ed)
        if (editingPath != "/index.folio") {
            edWrap.addView(divider(p, 10))
            edWrap.addView(actionBtn(
                if (confirmDeletePending) "Tap again to permanently delete" else "Delete this page",
                p, danger = true
            ) {
                if (!confirmDeletePending) {
                    confirmDeletePending = true; renderCurrentScreen()
                } else {
                    pages.remove(editingPath)
                    FolioCore.savePages(this, pages)
                    confirmDeletePending = false
                    showLocal("/index.folio", null)
                    toast("Deleted $editingPath")
                }
            })
        }
        edScroll.addView(edWrap)
        panelHost.addView(edScroll)
        panelHost.addView(View(this).apply {
            setBackgroundColor(p.border)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 1)
        })
        val chipScroll = HorizontalScrollView(this).apply {
            setBackgroundColor(p.surface)
            isHorizontalScrollBarEnabled = false
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(7), dp(8), dp(7))
        }
        val f = FolioCore.FENCE
        listOf(
            "# " to "# ",
            "## " to "## ",
            "=> " to "=> /path Label",
            "=! " to "=! /img.webp Alt text",
            "=? " to "=? /guestbook.form Label",
            "| " to "| A | B |\n|---|---|\n| 1 | 2 |",
            "code" to "${f}caption\ncode\n${f}",
            "*em*" to "*text*",
            "**b**" to "**text**",
            "`c`" to "`code`",
            "---" to "\n---\n"
        ).forEach { (lbl, ins) ->
            chipRow.addView(TextView(this).apply {
                text = lbl
                setTextColor(p.text)
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(11), dp(7), dp(11), dp(7))
                background = box(p.bg, p.border, 8, 1)
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(6) }
                setOnClickListener { ed.text.insert(ed.selectionStart.coerceAtLeast(0), ins) }
            })
        }
        chipScroll.addView(chipRow)
        panelHost.addView(chipScroll)
    }

    /* ---------- 3. PAGES SCREEN ---------- */

    private fun renderPagesScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.READER) })
        topBar.addView(topTitle("Local Capsule Pages", p))
        topBar.addView(pillAction("Import", p) { launchFilePicker(REQ_IMPORT_FILE) })

        val (sv, col) = scrollablePanel(p)
        val newRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        val pathIn = styledInput("/notes/new.folio", "", p).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        newRow.addView(pathIn)
        newRow.addView(actionBtn("+ New", p, primary = true) {
            val raw = pathIn.text.toString().trim()
            if (raw.isEmpty()) { toast("Enter a path like /notes/hello.folio"); return@actionBtn }
            var path = FolioCore.normalizePath(raw)
            if (!path.contains('.')) path += ".folio"
            if (!pages.containsKey(path)) {
                val title = path.substringAfterLast('/').removeSuffix(".folio").replace(Regex("[-_]"), " ")
                pages[path] = "---\ntitle: $title\ndate: ${FolioCore.todayIso()}\nlang: en\n---\n\n# $title\n\nStart writing here...\n\n=> /index.folio Back to Home\n"
                FolioCore.savePages(this, pages)
            }
            beginInlineEdit(path)
        }.apply { layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(8) } })
        col.addView(newRow)

        for (path in pages.keys.sorted()) {
            val title = FolioCore.parseFrontmatter(pages[path] ?: "").meta["title"] ?: path
            val active = sourceKind == SourceKind.LOCAL && currentUri == "folio://local$path"
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(10), dp(11))
                background = box(p.surface, if (active) p.accent else p.border, 12, 2)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                setOnClickListener { showLocal(path, null) }
            }
            textCol.addView(TextView(this).apply {
                text = title
                setTextColor(p.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            })
            textCol.addView(TextView(this).apply {
                text = path
                setTextColor(p.muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.MONOSPACE
            })
            card.addView(textCol)
            card.addView(TextView(this).apply {
                text = "✎"
                setTextColor(p.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setPadding(dp(12), dp(6), dp(8), dp(6))
                setOnClickListener { beginInlineEdit(path) }
            })
            col.addView(card)
        }
        panelHost.addView(sv)
        rootLayout.requestFocus()
    }

    /* ---------- 4. SAVED / BOOKMARKS SCREEN ---------- */

    private fun renderSavedScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.READER) })
        topBar.addView(topTitle("Saved Bookmarks", p))
        val (sv, col) = scrollablePanel(p)
        if (bookmarks.isEmpty()) {
            col.addView(TextView(this).apply {
                text = "No bookmarks yet. Tap ☆ while reading any page."
                setTextColor(p.muted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(0, dp(24), 0, 0)
            })
        } else {
            bookmarks.forEachIndexed { idx, bm ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(11), dp(10), dp(11))
                    background = box(p.surface, p.border, 12, 2)
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    setOnClickListener { navigate(bm.uri) }
                }
                textCol.addView(TextView(this).apply {
                    text = bm.title
                    setTextColor(p.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                })
                textCol.addView(TextView(this).apply {
                    text = bm.uri
                    setTextColor(p.muted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.MONOSPACE
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                card.addView(textCol)
                card.addView(TextView(this).apply {
                    text = "×"
                    setTextColor(p.muted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    setPadding(dp(12), dp(4), dp(8), dp(4))
                    setOnClickListener {
                        bookmarks.removeAt(idx)
                        FolioCore.saveBookmarks(this@MainActivity, bookmarks)
                        renderCurrentScreen()
                    }
                })
                col.addView(card)
            }
        }
        panelHost.addView(sv)
    }

    /* ---------- 5. ADDRESS / INFO / MIRROR SCREEN ---------- */

    private fun renderAddressScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.READER) })
        topBar.addView(topTitle("Address Info & Mirrors", p))
        val (sv, col) = scrollablePanel(p)

        col.addView(fieldLabel("gemini://, https:// mirror, or folio:// domain", p))
        val urlIn = styledInput(
            "gemini://geminiprotocol.net/",
            if (sourceKind == SourceKind.LOCAL) "" else currentUri,
            p,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        col.addView(urlIn)

        col.addView(fieldLabel("Optional pinned key (for HTTPS mirrors)", p))
        val keyIn = styledInput("Leave blank for first-use check", mirror?.pinnedKey ?: "", p)
        col.addView(keyIn)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) }
        }
        btnRow.addView(actionBtn("Go", p, primary = true) {
            val raw = urlIn.text.toString().trim()
            val pin = keyIn.text.toString().trim()
            if (raw.isEmpty()) toast("Enter a gemini://, https://, or folio:// address")
            else submitAddress(raw, pin)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(8) } })
        btnRow.addView(actionBtn("Local Home", p) { showLocal("/index.folio", null) }
            .apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) })
        col.addView(btnRow)

        col.addView(divider(p, 16))
        col.addView(fieldLabel("Explore Live Geminispace", p))
        listOf(
            "gemini://geminiprotocol.net/" to "Project Gemini Home & Spec",
            "gemini://warmedal.se/~antenna/" to "Antenna Feed Aggregator",
            "gemini://offpunk.net/" to "Offpunk",
            "gemini://gem.sdf.org/" to "SDF Gemini Portal"
        ).forEach { (url, label) ->
            col.addView(makeLinkCard("=>", label, url, false, p) { navigate(url) })
        }

        mirror?.let { m ->
            col.addView(divider(p, 16))
            col.addView(fieldLabel("Active mirror verification", p))
            col.addView(TextView(this).apply {
                text = "Status: ${m.sigReason}\nAlg: ${m.manifest.alg}\nKey: ${m.manifest.keyB32}"
                setTextColor(p.text); typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = box(p.surface, if (m.sigOk) p.ok else p.warn, 10, 2)
            })
        }
        panelHost.addView(sv)
        rootLayout.requestFocus()
    }

    /* ---------- 6. GEMINI INPUT PROMPT SCREEN (status 10 / 11) ---------- */

    private fun renderGeminiInputScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.READER) })
        topBar.addView(topTitle(if (gemPromptSecret) "Secret Input (11)" else "Input Prompt (10)", p))
        val (sv, col) = scrollablePanel(p)
        col.addView(TextView(this).apply {
            text = gemPromptText.ifBlank { "Server requested input:" }
            setTextColor(p.text); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); typeface = bodyTypeface()
        })
        col.addView(fieldLabel(if (gemPromptSecret) "Hidden input (not saved in history)" else "Query input", p))
        val inp = styledInput(
            "Type response...", "", p,
            if (gemPromptSecret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
        )
        col.addView(inp)
        col.addView(actionBtn("Send", p, primary = true) {
            val q = URLEncoder.encode(inp.text.toString(), "UTF-8").replace("+", "%20")
            val base = gemPromptUrl.substringBefore('?')
            fetchGemini("$base?$q", pushHistory = !gemPromptSecret)
        }.apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) } })
        panelHost.addView(sv)
    }

    /* ---------- 7. MENU / APPEARANCE / BUNDLE SCREEN ---------- */

    private fun renderMenuScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.READER) })
        topBar.addView(topTitle("Appearance & Tools", p))
        val (sv, col) = scrollablePanel(p)

        col.addView(fieldLabel("Theme", p))
        col.addView(makeSegRow(listOf("light" to "Light", "sepia" to "Sepia", "dark" to "Dark", "amoled" to "AMOLED"), prefs.theme, p) {
            prefs.theme = it; FolioCore.savePrefs(this, prefs); renderCurrentScreen()
        })
        col.addView(fieldLabel("Font", p))
        col.addView(makeSegRow(listOf("serif" to "Serif", "sans" to "Sans", "mono" to "Mono"), prefs.font, p) {
            prefs.font = it; FolioCore.savePrefs(this, prefs); renderCurrentScreen()
        })
        val sizeLbl = fieldLabel("Text size: ${prefs.sizeSp}sp", p)
        col.addView(sizeLbl)
        val previewTv = TextView(this).apply {
            text = "Small protocols keep reading calm and focused."
            setTextColor(p.text); setTextSize(TypedValue.COMPLEX_UNIT_SP, prefs.sizeSp.toFloat()); typeface = bodyTypeface()
            setPadding(dp(12), dp(10), dp(12), dp(10)); background = box(p.surface, p.border, 10, 1)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        col.addView(previewTv)
        col.addView(SeekBar(this).apply {
            max = 10; progress = (prefs.sizeSp - 14).coerceIn(0, 10)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, prog: Int, fromUser: Boolean) {
                    val sz = 14 + prog; prefs.sizeSp = sz
                    sizeLbl.text = "TEXT SIZE: ${sz}SP"
                    previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sz.toFloat())
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { FolioCore.savePrefs(this@MainActivity, prefs) }
            })
        })

        col.addView(divider(p, 16))
        col.addView(fieldLabel("Publishing & Identity", p))
        col.addView(makeLinkCard("=>", "Publish to GitHub Pages (1-click)", "Upload .folio, signed manifest & HTML", false, p) {
            openScreen(Screen.PUBLISH)
        })
        col.addView(makeLinkCard("=>", "Keys & Host-Scoped Identity", "Site signing key + per-host derived ID", false, p) {
            openScreen(Screen.KEY)
        })
        col.addView(makeLinkCard("=>", "Share .foliopack.json Bundle", "Export signed archive via Android Share", false, p) {
            thread {
                val json = FolioCore.exportBundleJson(pages)
                runOnUiThread {
                    try {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_SUBJECT, "site.foliopack.json")
                            putExtra(Intent.EXTRA_TEXT, json)
                        }
                        startActivity(Intent.createChooser(send, "Share Folio bundle"))
                    } catch (e: Exception) {
                        toast("Share failed: ${e.message}")
                    }
                }
            }
        })

        col.addView(divider(p, 14))
        col.addView(actionBtn(
            if (confirmResetPending) "Tap again to restore default sample pages" else "Reset Sample Capsule",
            p, danger = true
        ) {
            if (!confirmResetPending) {
                confirmResetPending = true; renderCurrentScreen()
            } else {
                confirmResetPending = false
                pages = LinkedHashMap(FolioCore.DEFAULT_PAGES)
                FolioCore.savePages(this, pages)
                showLocal("/index.folio", null)
                toast("Sample capsule restored")
            }
        })
        panelHost.addView(sv)
    }

    private fun makeSegRow(items: List<Pair<String, String>>, active: String, p: Palette, onPick: (String) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4) }
        }
        items.forEachIndexed { idx, (value, label) ->
            val sel = value == active
            row.addView(TextView(this).apply {
                text = label; gravity = Gravity.CENTER
                setTextColor(if (sel) p.accent else p.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setPadding(dp(6), dp(10), dp(6), dp(10))
                background = box(if (sel) p.accentSoft else p.surface, if (sel) p.accent else p.border, 10, 2)
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (idx < items.lastIndex) rightMargin = dp(6)
                }
                setOnClickListener { onPick(value) }
            })
        }
        return row
    }

    /* ---------- 8. PUBLISH SCREEN ---------- */

    private fun renderPublishScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.MENU) })
        topBar.addView(topTitle("Publish to GitHub Pages", p))
        val (sv, col) = scrollablePanel(p)
        col.addView(fieldLabel("GitHub Username", p))
        val ownerIn = styledInput("your-username", prefs.ghOwner, p)
        col.addView(ownerIn)
        col.addView(fieldLabel("Repository Name", p))
        val repoIn = styledInput("my-folio", prefs.ghRepo, p)
        col.addView(repoIn)
        col.addView(fieldLabel("Branch", p))
        val branchIn = styledInput("main", prefs.ghBranch, p)
        col.addView(branchIn)
        col.addView(fieldLabel("Fine-grained Token (Contents: Read & write)", p))
        var showTok = false
        val tokRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val tokenIn = styledInput(
            "github_pat_...", prefs.ghToken, p,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        ).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        val eyeBtn = TextView(this).apply {
            text = "Show"; setTextColor(p.accent); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); setPadding(dp(12), dp(10), dp(10), dp(10))
            setOnClickListener {
                showTok = !showTok
                tokenIn.inputType = if (showTok) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                tokenIn.setSelection(tokenIn.text.length)
                text = if (showTok) "Hide" else "Show"
            }
        }
        tokRow.addView(tokenIn); tokRow.addView(eyeBtn); col.addView(tokRow)
        val htmlChk = CheckBox(this).apply {
            text = "Also upload zero-JS HTML pages"; setTextColor(p.text); isChecked = prefs.ghWriteHtml
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10); bottomMargin = dp(12) }
        }
        col.addView(htmlChk)

        val statusTv = TextView(this).apply {
            text = publishStatusText
            setTextColor(
                when {
                    publishResultUrl.isNotEmpty() -> p.ok
                    publishStatusText.startsWith("Publish failed") -> p.bad
                    else -> p.text
                }
            )
            typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(12), dp(12), dp(12)); background = box(p.surface, p.border, 10, 2)
            visibility = if (publishStatusText.isNotEmpty()) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) }
        }
        publishStatusView = statusTv

        col.addView(actionBtn(if (publishBusy) "Publishing..." else "Publish Now", p, primary = true) {
            if (publishBusy) return@actionBtn
            prefs.ghOwner = ownerIn.text.toString().trim()
            prefs.ghRepo = repoIn.text.toString().trim()
            prefs.ghBranch = branchIn.text.toString().trim().ifEmpty { "main" }
            prefs.ghToken = tokenIn.text.toString().trim()
            prefs.ghWriteHtml = htmlChk.isChecked
            FolioCore.savePrefs(this, prefs)

            publishBusy = true; publishResultUrl = ""; publishResultKey = ""
            publishStatusText = "Signing manifest.folio..."
            statusTv.text = publishStatusText
            statusTv.setTextColor(p.text)
            statusTv.visibility = View.VISIBLE

            thread {
                try {
                    val (liveUrl, pubKey) = FolioCore.publishToGitHubPages(
                        prefs.ghOwner, prefs.ghRepo, prefs.ghBranch, prefs.ghToken, pages, prefs.ghWriteHtml
                    ) { status ->
                        runOnUiThread {
                            publishStatusText = status
                            publishStatusView?.text = status
                        }
                    }
                    runOnUiThread {
                        publishBusy = false; publishResultUrl = liveUrl; publishResultKey = pubKey
                        publishStatusText = "Published ✓ (Pages updates in ~30–60s)\n\nMirror URL:\n$liveUrl\n\nPinned Key:\n$pubKey"
                        if (screen == Screen.PUBLISH) renderCurrentScreen()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        publishBusy = false
                        publishStatusText = "Publish failed:\n${e.message ?: "Unknown error"}"
                        if (screen == Screen.PUBLISH) renderCurrentScreen()
                    }
                }
            }
        })
        col.addView(statusTv)

        if (publishResultUrl.isNotEmpty()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
            }
            row.addView(actionBtn("Open Mirror", p, primary = true) { openMirror(publishResultUrl, publishResultKey) }
                .apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(8) } })
            row.addView(actionBtn("Copy URL", p) { copyText(publishResultUrl) }
                .apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) })
            col.addView(row)
        }
        panelHost.addView(sv)
    }

    /* ---------- 9. KEY & HOST-SCOPED IDENTITY SCREEN ---------- */

    private fun renderKeyScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.MENU) })
        topBar.addView(topTitle("Keys & Identity", p))
        val (sv, col) = scrollablePanel(p)
        try {
            val k = FolioCore.getOrCreateSiteKey()
            val dnsLine = "_folio.example.com TXT \"v=folio1 k=${k.pubB32}\""
            col.addView(fieldLabel("Site signing algorithm", p))
            col.addView(TextView(this).apply {
                text = k.alg; setTextColor(p.text); typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(dp(12), dp(10), dp(12), dp(10))
                background = box(p.surface, p.border, 10, 1)
            })
            col.addView(fieldLabel("Public Key (base32)", p))
            col.addView(TextView(this).apply {
                text = k.pubB32; setTextColor(p.text); typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(12), dp(10), dp(12), dp(10))
                background = box(p.surface, p.border, 10, 1)
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
            }
            row.addView(actionBtn("Copy Key", p, primary = true) { copyText(k.pubB32) }
                .apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(8) } })
            row.addView(actionBtn("Copy DNS TXT", p) { copyText(dnsLine) }
                .apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) })
            col.addView(row)
        } catch (e: Exception) {
            col.addView(TextView(this).apply { text = "Key error: ${e.message}"; setTextColor(p.bad) })
        }

        col.addView(divider(p, 18))
        col.addView(fieldLabel("Host-Scoped Client Identity (Unlinkable)", p))
        val hostIn = styledInput("example.org", keyPreviewHost, p)
        val derivedBox = TextView(this).apply {
            text = FolioCore.deriveHostIdentity(this@MainActivity, keyPreviewHost)
            setTextColor(p.accent); typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(10), dp(12), dp(10)); background = box(p.surface, p.border, 10, 1)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        col.addView(hostIn)
        col.addView(actionBtn("Derive ID for Host", p) {
            keyPreviewHost = hostIn.text.toString().trim().ifEmpty { "example.org" }
            derivedBox.text = FolioCore.deriveHostIdentity(this, keyPreviewHost)
        }.apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) } })
        col.addView(derivedBox)
        col.addView(TextView(this).apply {
            text = "Derived from a single local master seed via HKDF-Expand (HMAC-SHA256). Every site sees a completely different, unlinkable identifier."
            setTextColor(p.muted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setPadding(0, dp(8), 0, 0)
        })
        panelHost.addView(sv)
    }

    /* ---------- 10. COMPOSER / text/folio-form SCREEN ---------- */

    private fun renderComposerScreen(p: Palette) {
        topBar.addView(headerBackButton(p) { openScreen(Screen.READER) })
        topBar.addView(topTitle(composerLabel, p))
        val (sv, col) = scrollablePanel(p)

        val formPath = FolioCore.normalizePath(composerUri)
        val formRaw = pages[formPath]
        val fields = if (formRaw != null) FolioCore.parseFolioForm(formRaw) else emptyList()

        val textInputs = linkedMapOf<String, EditText>()
        val selectValues = linkedMapOf<String, String>()

        if (fields.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = "Rendered from native text/folio-form ($formPath). Zero scripting."
                setTextColor(p.muted); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            })
            fields.forEach { f ->
                col.addView(fieldLabel(f.label, p))
                when (f.kind) {
                    "text" -> {
                        val multi = f.name.contains("message", true)
                        val et = styledInput(
                            f.label, "", p,
                            if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE else InputType.TYPE_CLASS_TEXT
                        ).apply { if (multi) { minLines = 3; gravity = Gravity.TOP or Gravity.START } }
                        textInputs[f.name] = et; col.addView(et)
                    }
                    "secret" -> {
                        val et = styledInput(f.label, "", p, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                        textInputs[f.name] = et; col.addView(et)
                    }
                    "select" -> {
                        val defaultOpt = f.options.firstOrNull() ?: ""
                        selectValues[f.name] = defaultOpt
                        val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        fun paintChips() {
                            chipRow.removeAllViews()
                            f.options.forEach { opt ->
                                val sel = selectValues[f.name] == opt
                                chipRow.addView(TextView(this).apply {
                                    text = opt; setTextColor(if (sel) p.accent else p.text)
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                                    setPadding(dp(12), dp(8), dp(12), dp(8))
                                    background = box(if (sel) p.accentSoft else p.surface, if (sel) p.accent else p.border, 99, 2)
                                    layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(6) }
                                    setOnClickListener { selectValues[f.name] = opt; paintChips() }
                                })
                            }
                        }
                        paintChips(); chipScroll.addView(chipRow); col.addView(chipScroll)
                    }
                    "file" -> {
                        val lbl = if (formPickedFileName.isEmpty()) "Tap to pick file" else "$formPickedFileName ($formPickedFileSize bytes)"
                        col.addView(actionBtn(lbl, p) { launchFilePicker(REQ_FORM_FILE) })
                    }
                }
            }
        } else {
            col.addView(fieldLabel("Message body", p))
            val et = styledInput("Write your message...", "", p, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
                .apply { minLines = 5; gravity = Gravity.TOP or Gravity.START }
            textInputs["message"] = et; col.addView(et)
        }

        val wireBox = TextView(this).apply {
            setTextColor(p.text); typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(12), dp(12), dp(12), dp(12)); background = box(p.surface, p.border, 10, 2)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        col.addView(actionBtn("Preview F/1 Wire Frame", p, primary = true) {
            val payload = StringBuilder()
            textInputs.forEach { (k, v) -> payload.append("$k=${v.text}\n") }
            selectValues.forEach { (k, v) -> payload.append("$k=$v\n") }
            if (formPickedFileName.isNotEmpty()) payload.append("file=$formPickedFileName ($formPickedFileSize B)\n")
            val frame = FolioCore.F1Framing.formatRequest(
                "POST", "example.org", composerUri,
                mapOf("type" to "text/plain"), payload.toString().toByteArray(Charsets.UTF_8)
            )
            wireBox.text = String(frame, Charsets.UTF_8)
            wireBox.visibility = View.VISIBLE
        }.apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) } })
        col.addView(wireBox)
        panelHost.addView(sv)
    }

    /* ---------- Navigation, Gemini, DNS Bootstrap & Mirrors ---------- */

    private fun submitAddress(raw: String, pinnedKey: String = "") {
        when {
            raw.startsWith("gemini://", true) -> navigate(raw)
            raw.startsWith("https://", true) -> openMirror(raw, pinnedKey)
            raw.startsWith("folio://local", true) -> navigate(raw)
            raw.startsWith("folio://", true) -> resolveFolioHost(raw)
            raw.startsWith("/") -> showLocal(raw, null)
            raw.endsWith(".folio", true) || raw.endsWith(".form", true) -> showLocal(raw, null)
            raw.contains(".") && !raw.contains(" ") -> resolveFolioHost("folio://$raw")
            else -> showLocal(raw, null)
        }
    }

    private fun navigate(target: String, pushHistory: Boolean = true) {
        val t = target.trim()
        if (t.startsWith("#")) {
            if (screen != Screen.READER) openScreen(Screen.READER)
            scrollToAnchor(t.substring(1)); return
        }
        if (t.startsWith("http://", true) || t.startsWith("https://", true) || t.startsWith("mailto:", true)) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(t))); return
        }
        if (pushHistory && screen == Screen.READER) {
            history.addLast(HistEntry(sourceKind, currentUri, mirror))
            if (history.size > 40) history.removeFirst()
        }
        when {
            t.startsWith("gemini://", true) -> fetchGemini(t, pushHistory = false)
            t.startsWith("folio://local", true) -> {
                val p = t.substringAfter("folio://local").substringBefore('#')
                val f = t.substringAfter('#', "").ifEmpty { null }
                showLocal(FolioCore.normalizePath(p), f)
            }
            t.startsWith("folio://", true) -> resolveFolioHost(t)
            sourceKind == SourceKind.GEMINI -> fetchGemini(FolioCore.resolveUri(currentUri, t), pushHistory = false)
            sourceKind == SourceKind.MIRROR && mirror != null -> {
                val pathPart = t.substringBefore('#'); val f = t.substringAfter('#', "").ifEmpty { null }
                fetchMirrorPath(FolioCore.normalizePath(pathPart), f)
            }
            else -> {
                val pathPart = t.substringBefore('#'); val f = t.substringAfter('#', "").ifEmpty { null }
                showLocal(FolioCore.normalizePath(pathPart), f)
            }
        }
    }

    private fun fetchGemini(url: String, pushHistory: Boolean) {
        if (pushHistory && screen == Screen.READER) {
            history.addLast(HistEntry(sourceKind, currentUri, mirror))
            if (history.size > 40) history.removeFirst()
        }
        val frag = url.substringAfter('#', "").ifEmpty { null }
        toast("Connecting via Gemini TLS...")
        thread {
            try {
                val r = FolioCore.GeminiClient.fetch(url)
                runOnUiThread {
                    when (r.status) {
                        10, 11 -> {
                            gemPromptUrl = r.finalUrl
                            gemPromptText = r.meta
                            gemPromptSecret = (r.status == 11)
                            openScreen(Screen.GEMINI_INPUT)
                        }
                        20 -> {
                            sourceKind = SourceKind.GEMINI; mirror = null
                            currentUri = r.finalUrl; currentBadge = "Gemini"; currentBadgeKind = "ok"
                            currentBitmap = null
                            when {
                                r.mime == "text/gemini" || r.mime.isEmpty() -> {
                                    renderMode = RenderMode.GEMINI
                                    currentRaw = String(r.body, safeCharset(r.charset))
                                }
                                r.mime == "text/folio" -> {
                                    renderMode = RenderMode.FOLIO
                                    currentRaw = String(r.body, safeCharset(r.charset))
                                }
                                r.mime.startsWith("text/") -> {
                                    renderMode = RenderMode.PLAIN
                                    currentRaw = String(r.body, safeCharset(r.charset))
                                }
                                r.mime.startsWith("image/") -> {
                                    val bmp = BitmapFactory.decodeByteArray(r.body, 0, r.body.size)
                                    if (bmp != null) { renderMode = RenderMode.IMAGE; currentBitmap = bmp }
                                    else { renderMode = RenderMode.FOLIO; currentRaw = "# Image Decode Failed\n\nMIME: `${r.mime}` (${r.body.size} bytes)\n" }
                                }
                                else -> {
                                    renderMode = RenderMode.FOLIO
                                    currentRaw = "# Binary Resource\n\nMIME: `${r.mime}`\nSize: ${r.body.size} bytes\n\nBinary download saving is not wired up yet in v0.3.\n"
                                }
                            }
                            openScreen(Screen.READER)
                            if (frag != null) scrollToAnchor(frag)
                        }
                        30, 31 -> {
                            sourceKind = SourceKind.GEMINI; renderMode = RenderMode.FOLIO
                            currentUri = r.finalUrl; currentBadge = "${r.status}"; currentBadgeKind = "warn"
                            currentRaw = "# Redirect (${r.status})\n\n=> ${r.meta} Continue to ${r.meta}\n"
                            openScreen(Screen.READER)
                        }
                        in 60..69 -> {
                            sourceKind = SourceKind.GEMINI; renderMode = RenderMode.FOLIO
                            currentUri = r.finalUrl; currentBadge = "${r.status}"; currentBadgeKind = "warn"
                            currentRaw = "# Client Certificate Required (${r.status})\n\n${r.meta}\n\nClient certificates are skipped in this build.\n"
                            openScreen(Screen.READER)
                        }
                        else -> {
                            sourceKind = SourceKind.GEMINI; renderMode = RenderMode.FOLIO
                            currentUri = r.finalUrl; currentBadge = "${r.status}"; currentBadgeKind = "bad"
                            currentRaw = "# Gemini Error ${r.status}\n\n${r.meta}\n\n=> ${r.finalUrl} Retry\n"
                            openScreen(Screen.READER)
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    sourceKind = SourceKind.GEMINI; renderMode = RenderMode.FOLIO
                    currentUri = url; currentBadge = "ERR"; currentBadgeKind = "bad"
                    currentRaw = "# Connection Failed\n\n${e.message ?: "Unknown network error"}\n\n=> $url Retry\n=> folio://local/index.folio Back to Local Home\n"
                    openScreen(Screen.READER)
                }
            }
        }
    }

    private fun safeCharset(name: String): Charset = try { Charset.forName(name) } catch (_: Exception) { Charsets.UTF_8 }

    private fun resolveFolioHost(folioUri: String) {
        val host = folioUri.removePrefix("folio://").substringBefore('/').substringBefore(':').trim()
        if (host.isEmpty()) { toast("Invalid folio:// host"); return }
        toast("Checking _folio.$host DNS TXT...")
        thread {
            val dns = FolioCore.lookupDnsTxt(host)
            runOnUiThread {
                if (dns?.mirrorUrl != null) {
                    toast("Discovered mirror via DNS TXT")
                    openMirror(dns.mirrorUrl, dns.keyB32 ?: "")
                } else {
                    sourceKind = SourceKind.LOCAL; renderMode = RenderMode.FOLIO
                    currentUri = folioUri; currentBadge = "NO DNS"; currentBadgeKind = "warn"
                    currentRaw = "# No Live Mirror Found for `$host`\n\nLooked up `_folio.$host` TXT record and found no `v=folio1 m=https://...` mirror.\n\nDirect TCP port 1966 (Noise XX/IK) requires a bundled Noise library.\n\n=> folio://local/index.folio Local Home\n"
                    openScreen(Screen.READER)
                }
            }
        }
    }

    private fun goBack() {
        when {
            screen == Screen.PUBLISH || screen == Screen.KEY -> openScreen(Screen.MENU)
            screen != Screen.READER -> openScreen(Screen.READER)
            history.isNotEmpty() -> {
                val prev = history.removeLast()
                sourceKind = prev.kind; mirror = prev.mirrorState
                when (prev.kind) {
                    SourceKind.GEMINI -> fetchGemini(prev.uri, pushHistory = false)
                    SourceKind.MIRROR -> prev.mirrorState?.let {
                        fetchMirrorPath(FolioCore.normalizePath(prev.uri.removePrefix(it.baseUrl)), null)
                    }
                    SourceKind.LOCAL -> showLocal(FolioCore.normalizePath(prev.uri.removePrefix("folio://local")), null)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (screen != Screen.READER || history.isNotEmpty()) goBack() else super.onBackPressed()
    }

    private fun scrollToAnchor(slug: String) {
        val target = anchorViews[slug] ?: return
        readerScroll?.post { readerScroll?.smoothScrollTo(0, target.top) }
    }

    private fun showLocal(path: String, frag: String?) {
        sourceKind = SourceKind.LOCAL; mirror = null; renderMode = RenderMode.FOLIO; currentBitmap = null
        val p = FolioCore.normalizePath(path)
        val body = pages[p]
        if (body == null) {
            currentUri = "folio://local/404"; currentBadge = "43"; currentBadgeKind = "warn"
            currentRaw = "# 43 Not Found\n\nNo local page at `$p`.\n\n=> /index.folio Back to Home\n"
        } else {
            currentUri = "folio://local$p"; currentBadge = "Local"; currentBadgeKind = ""
            currentRaw = body
        }
        openScreen(Screen.READER)
        if (frag != null) scrollToAnchor(frag)
    }

    private fun openMirror(urlRaw: String, pinnedKeyRaw: String) {
        val baseUrl = urlRaw.trim().trimEnd('/')
        if (!baseUrl.startsWith("https://")) { toast("Enter an https:// mirror URL"); return }
        val pinned = pinnedKeyRaw.trim().lowercase(Locale.ROOT)
        toast("Fetching signed manifest.folio...")
        thread {
            try {
                val mText = FolioCore.httpGetText("$baseUrl/manifest.folio")
                val parsed = FolioCore.parseManifest(mText) ?: throw IllegalStateException("Missing manifest signature trailer")
                if (pinned.isNotEmpty() && parsed.keyB32.lowercase(Locale.ROOT) != pinned) {
                    throw IllegalStateException("Key mismatch against pinned key!")
                }
                val (ok, reason) = FolioCore.verifyManifest(parsed)
                mirror = MirrorState(baseUrl, pinned.ifEmpty { parsed.keyB32 }, parsed, ok, reason)
                sourceKind = SourceKind.MIRROR
                runOnUiThread { fetchMirrorPath("/index.folio", null) }
            } catch (e: Exception) {
                runOnUiThread { toast("Mirror error: ${e.message}") }
            }
        }
    }

    private fun fetchMirrorPath(path: String, frag: String?) {
        val m = mirror ?: return
        val fullUrl = "${m.baseUrl}$path"
        currentUri = fullUrl; renderMode = RenderMode.FOLIO; currentBitmap = null
        val entry = m.manifest.files[path]
        if (entry == null) {
            currentBadge = "43"; currentBadgeKind = "warn"
            currentRaw = "# 43 Not Found\n\n`$path` is not in the signed manifest.\n\n=> /index.folio Mirror Home\n"
            openScreen(Screen.READER); return
        }
        val cached = FolioCore.mirrorCacheGet(this, fullUrl, entry.hash)
        if (cached != null) {
            currentRaw = cached
            currentBadge = if (m.sigOk) "Cached ✓" else "Cached"
            currentBadgeKind = if (m.sigOk) "ok" else "warn"
            openScreen(Screen.READER)
            if (frag != null) scrollToAnchor(frag)
            return
        }
        thread {
            try {
                val text = FolioCore.httpGetText(fullUrl)
                if (entry.hash.startsWith("sha256:")) {
                    val actual = "sha256:" + FolioCore.sha256B32(text)
                    if (actual != entry.hash) {
                        runOnUiThread {
                            currentBadge = "HASH ERR"; currentBadgeKind = "bad"
                            currentRaw = "# Tamper Alert\n\nDigest mismatch on `$path`. Content blocked.\n\n=> /index.folio Mirror Home\n"
                            openScreen(Screen.READER)
                        }; return@thread
                    }
                    FolioCore.mirrorCachePut(this, fullUrl, entry.hash, text)
                }
                runOnUiThread {
                    currentRaw = text
                    currentBadge = if (m.sigOk) "Signed ✓" else "Unverified"
                    currentBadgeKind = if (m.sigOk) "ok" else "warn"
                    openScreen(Screen.READER)
                    if (frag != null) scrollToAnchor(frag)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    currentBadge = "50"; currentBadgeKind = "bad"
                    currentRaw = "# 50 Error\n\n${e.message}\n\n=> folio://local/index.folio Local Home\n"
                    openScreen(Screen.READER)
                }
            }
        }
    }

    private fun toggleBookmark() {
        val idx = bookmarks.indexOfFirst { it.uri == currentUri }
        val isNowBookmarked = if (idx == -1) {
            bookmarks.add(Bookmark(currentUri, currentTitle))
            toast("Bookmarked")
            true
        } else {
            bookmarks.removeAt(idx)
            toast("Bookmark removed")
            false
        }
        FolioCore.saveBookmarks(this, bookmarks)
        readerBmIcon?.text = if (isNowBookmarked) "★" else "☆"
    }

    private fun launchFilePicker(reqCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, reqCode)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == REQ_FORM_FILE) {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                formPickedFileName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "file"
                formPickedFileSize = bytes.size
                openScreen(Screen.COMPOSER)
            } catch (e: Exception) { toast("File pick failed: ${e.message}") }
            return
        }
        if (requestCode == REQ_IMPORT_FILE) {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText() ?: return
                if (text.trimStart().startsWith("{")) {
                    try {
                        val bundle = JSONObject(text)
                        val pObj = bundle.optJSONObject("pages")
                        if (bundle.optString("format") == "foliopack-json-1" && pObj != null) {
                            var status = "Imported unsigned bundle"
                            val manText = bundle.optString("manifest", "")
                            if (manText.isNotEmpty() && manText != "null") {
                                FolioCore.parseManifest(manText)?.let { pm ->
                                    val (ok, reason) = FolioCore.verifyManifest(pm)
                                    status = if (ok) "Bundle verified ✓ & imported" else "Bundle warning: $reason"
                                }
                            }
                            val iter = pObj.keys()
                            while (iter.hasNext()) {
                                val k = iter.next()
                                pages[k] = pObj.getString(k)
                            }
                            FolioCore.savePages(this, pages)
                            showLocal("/index.folio", null)
                            toast(status)
                            return
                        }
                    } catch (_: Exception) {
                        // Fall through to plain page import
                    }
                }
                val rawName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "imported"
                val base = rawName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9_-]"), "-")
                val ext = if (rawName.endsWith(".form", true)) "form" else "folio"
                val path = FolioCore.normalizePath("/imported/$base.$ext")
                pages[path] = text
                FolioCore.savePages(this, pages)
                showLocal(path, null)
                toast("Imported $path")
            } catch (e: Exception) {
                toast("Import failed: ${e.message}")
            }
        }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Folio", text))
        toast("Copied")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
