package org.folio.reader

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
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
import android.widget.Button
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
import kotlin.concurrent.thread
import java.util.Locale

private data class Palette(
    val bg: Int,
    val surface: Int,
    val surface2: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val border: Int,
    val ok: Int,
    val warn: Int,
    val bad: Int
)

private data class HistEntry(
    val isMirror: Boolean,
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

    private lateinit var pages: LinkedHashMap<String, String>
    private lateinit var prefs: Prefs
    private lateinit var bookmarks: MutableList<Bookmark>

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var addrPill: LinearLayout
    private lateinit var badgeView: TextView
    private lateinit var addrText: TextView
    private lateinit var bmToggleBtn: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var contentLayout: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var backBtn: TextView
    private lateinit var pagesBtn: TextView
    private lateinit var editBtn: TextView
    private lateinit var bmBtn: TextView
    private lateinit var menuBtn: TextView

    private var currentUri = "folio://local/index.folio"
    private var currentRaw = ""
    private var currentTitle = "Folio"
    private var isMirror = false
    private var mirror: MirrorState? = null
    private val history = ArrayDeque<HistEntry>()
    private val anchorViews = mutableMapOf<String, View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pages = FolioCore.loadPages(this)
        prefs = FolioCore.loadPrefs(this)
        bookmarks = FolioCore.loadBookmarks(this)

        buildChrome()
        applyThemeToChrome()
        showLocal("/index.folio", null)

        intent?.data?.toString()?.let { handleDeepLink(it) }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.data?.toString()?.let { handleDeepLink(it) }
    }

    private fun handleDeepLink(uri: String) {
        if (uri.startsWith("folio://local")) {
            navigate(uri)
        } else if (uri.startsWith("folio://")) {
            toast("Live TCP folio:// arrives in v0.2 — use an HTTPS mirror for now")
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun palette(): Palette = when (prefs.theme) {
        "light" -> Palette(
            bg = Color.parseColor("#FAFAFA"), surface = Color.parseColor("#F1F2F4"),
            surface2 = Color.parseColor("#E6E8EC"), text = Color.parseColor("#1C1F24"),
            muted = Color.parseColor("#606773"), accent = Color.parseColor("#2457A6"),
            border = Color.parseColor("#DDE0E6"), ok = Color.parseColor("#1F6B3A"),
            warn = Color.parseColor("#965B00"), bad = Color.parseColor("#B02626")
        )
        "dark" -> Palette(
            bg = Color.parseColor("#17181B"), surface = Color.parseColor("#212328"),
            surface2 = Color.parseColor("#2B2E35"), text = Color.parseColor("#E6E4DE"),
            muted = Color.parseColor("#9899A2"), accent = Color.parseColor("#9BB8F5"),
            border = Color.parseColor("#31343C"), ok = Color.parseColor("#79C993"),
            warn = Color.parseColor("#E6B467"), bad = Color.parseColor("#EB7F7F")
        )
        "amoled" -> Palette(
            bg = Color.parseColor("#000000"), surface = Color.parseColor("#0E0E10"),
            surface2 = Color.parseColor("#18181B"), text = Color.parseColor("#E8E6E0"),
            muted = Color.parseColor("#8C8D94"), accent = Color.parseColor("#9EC0FF"),
            border = Color.parseColor("#242429"), ok = Color.parseColor("#76CC91"),
            warn = Color.parseColor("#E8B86B"), bad = Color.parseColor("#ED8282")
        )
        else -> Palette(
            bg = Color.parseColor("#F6F1E7"), surface = Color.parseColor("#EFE8DA"),
            surface2 = Color.parseColor("#E6DCC8"), text = Color.parseColor("#2A241D"),
            muted = Color.parseColor("#6F6354"), accent = Color.parseColor("#7A4B2A"),
            border = Color.parseColor("#D8CCB5"), ok = Color.parseColor("#2E6B3F"),
            warn = Color.parseColor("#9A5A14"), bad = Color.parseColor("#9C2B2B")
        )
    }

    private fun bodyTypeface(): Typeface = when (prefs.font) {
        "sans" -> Typeface.SANS_SERIF
        "mono" -> Typeface.MONOSPACE
        else -> Typeface.SERIF
    }

    private fun roundedBox(fill: Int, stroke: Int, radiusDp: Int, strokePx: Int = 2): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(strokePx, stroke)
        }
    }

    private fun buildChrome() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        // Edge-to-edge safe insets (critical for Android 15/16)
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

        // Top address bar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        addrPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnClickListener { showAddressDialog() }
        }
        badgeView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
        addrText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        addrPill.addView(badgeView)
        addrPill.addView(addrText)

        bmToggleBtn = TextView(this).apply {
            text = "☆"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(4), dp(8), dp(4))
            setOnClickListener { toggleBookmark() }
        }
        topBar.addView(addrPill)
        topBar.addView(bmToggleBtn)

        // Reader canvas
        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(36))
        }
        scrollView.addView(contentLayout)

        // Bottom toolbar
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        fun navButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(2), dp(10), dp(2), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
        backBtn = navButton("←\nBack") { goBack() }
        pagesBtn = navButton("▤\nPages") { showPagesDialog() }
        editBtn = navButton("✎\nEdit") { showEditorDialog() }
        bmBtn = navButton("★\nSaved") { showBookmarksDialog() }
        menuBtn = navButton("Aa\nMenu") { showMenuDialog() }
        listOf(backBtn, pagesBtn, editBtn, bmBtn, menuBtn).forEach { bottomBar.addView(it) }

        rootLayout.addView(topBar)
        rootLayout.addView(scrollView)
        rootLayout.addView(bottomBar)
        setContentView(rootLayout)
    }

    private fun applyThemeToChrome() {
        val p = palette()
        rootLayout.setBackgroundColor(p.bg)
        topBar.setBackgroundColor(p.bg)
        bottomBar.setBackgroundColor(p.bg)
        addrPill.background = roundedBox(p.surface, p.border, 99)
        addrText.setTextColor(p.text)
        bmToggleBtn.setTextColor(p.accent)
        listOf(backBtn, pagesBtn, editBtn, bmBtn, menuBtn).forEach { it.setTextColor(p.text) }
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val darkText = prefs.theme == "light" || prefs.theme == "sepia"
            val flag = if (darkText) android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0
            window.insetsController?.setSystemBarsAppearance(flag, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        }
    }

    private fun updateChrome(label: String, kind: String = "") {
        val p = palette()
        addrText.text = currentUri
        badgeView.text = label
        val fg = when (kind) {
            "ok" -> p.ok
            "warn" -> p.warn
            "bad" -> p.bad
            else -> p.muted
        }
        badgeView.setTextColor(fg)
        badgeView.background = roundedBox(p.bg, fg, 99, 1)
        backBtn.alpha = if (history.isEmpty()) 0.35f else 1f
        backBtn.isEnabled = history.isNotEmpty()
        editBtn.alpha = if (isMirror) 0.35f else 1f
        editBtn.isEnabled = !isMirror
        bmToggleBtn.text = if (bookmarks.any { it.uri == currentUri }) "★" else "☆"
    }

    /* ---------- Inline Spannable parser (non-recursive, zero HTML) ---------- */

    private fun buildInlineSpannable(text: String, p: Palette): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length) {
                sb.append(text[i + 1]); i += 2; continue
            }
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

    /* ---------- text/folio Native View Renderer ---------- */

    private fun renderDocument(raw: String): String {
        val p = palette()
        val tf = bodyTypeface()
        val sz = prefs.sizeSp.toFloat()
        contentLayout.removeAllViews()
        anchorViews.clear()

        val doc = FolioCore.parseFrontmatter(raw)
        val seen = mutableMapOf<String, Int>()
        var firstH1 = ""

        if (doc.meta.isNotEmpty()) {
            val metaBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(4), dp(8), dp(4))
                val lp = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) }
                layoutParams = lp
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(2), p.border)
                }
            }
            val line1 = listOfNotNull(doc.meta["author"], doc.meta["date"], doc.meta["lang"]?.uppercase(Locale.ROOT)).joinToString(" · ")
            if (line1.isNotEmpty()) {
                metaBox.addView(TextView(this).apply {
                    text = line1
                    setTextColor(p.muted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                })
            }
            doc.meta["summary"]?.let {
                metaBox.addView(TextView(this).apply {
                    text = it
                    setTextColor(p.muted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.SANS_SERIF
                })
            }
            contentLayout.addView(metaBox)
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
            val tv = TextView(this).apply {
                text = buildInlineSpannable(joined, p)
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = Color.TRANSPARENT
                setTextColor(p.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sz)
                typeface = tf
                setLineSpacing(0f, 1.32f)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
            }
            contentLayout.addView(tv)
            para.clear()
        }

        val lines = doc.lines
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.isBlank() -> { flushPara(); i++ }
                l.startsWith("```") -> {
                    flushPara()
                    val cap = l.substring(3).trim()
                    val buf = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].startsWith("```")) { buf.add(lines[i]); i++ }
                    if (i < lines.size) i++
                    val wrap = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundedBox(p.surface, p.border, 10)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(6); bottomMargin = dp(14)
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
                        text = buf.joinToString("\n")
                        setTextColor(p.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        typeface = Typeface.MONOSPACE
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                    })
                    wrap.addView(hs)
                    contentLayout.addView(wrap)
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
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, when (level) { 1 -> sz * 1.48f; 2 -> sz * 1.22f; else -> sz * 1.07f })
                        typeface = Typeface.create(tf, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(if (contentLayout.childCount == 0) 2 else 14)
                            bottomMargin = dp(8)
                        }
                    }
                    anchorViews[slug] = tv
                    contentLayout.addView(tv)
                    i++
                }
                l.startsWith("=> ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && FolioCore.isSafeUrl(m.groupValues[1])) {
                        val uri = m.groupValues[1]
                        val lbl = m.groupValues[2].ifBlank { uri }
                        contentLayout.addView(makeLinkCard("=>", lbl, if (lbl != uri) uri else "", false, p) {
                            navigate(uri)
                        })
                    }
                    i++
                }
                l.startsWith("=? ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && FolioCore.isSafeUrl(m.groupValues[1])) {
                        val uri = m.groupValues[1]
                        val lbl = m.groupValues[2].ifBlank { "Submit to $uri" }
                        contentLayout.addView(makeLinkCard("=?", lbl, "POST $uri", true, p) {
                            showComposerDialog(uri, lbl)
                        })
                    }
                    i++
                }
                l.startsWith("=! ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && FolioCore.isSafeUrl(m.groupValues[1])) {
                        contentLayout.addView(makeMediaCard(m.groupValues[1], m.groupValues[2].ifBlank { "Media" }, p))
                    }
                    i++
                }
                l.startsWith(">") -> {
                    flushPara()
                    val q = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith(">")) {
                        q.add(lines[i].removePrefix(">").trimStart()); i++
                    }
                    val tv = TextView(this).apply {
                        text = buildInlineSpannable(q.joinToString(" "), p)
                        setTextColor(p.muted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, sz * 0.96f)
                        typeface = Typeface.create(tf, Typeface.ITALIC)
                        setPadding(dp(14), dp(4), dp(4), dp(4))
                        background = roundedBox(p.surface, p.accent, 6, 3)
                        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = dp(6); bottomMargin = dp(12)
                        }
                    }
                    contentLayout.addView(tv)
                }
                l.startsWith("|") -> {
                    flushPara()
                    val rows = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith("|")) { rows.add(lines[i]); i++ }
                    val split: (String) -> List<String> = { r -> r.trim().trim('|').split("|").map { it.trim() } }
                    val hasSep = rows.size >= 2 && Regex("^\\|?[\\s:-]+(\\|[\\s:-]+)+\\|?$").matches(rows[1].trim())
                    val hs = HorizontalScrollView(this).apply {
                        background = roundedBox(p.bg, p.border, 10)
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
                    contentLayout.addView(hs)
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
                    contentLayout.addView(col)
                }
                else -> { para.add(l); i++ }
            }
        }
        flushPara()
        return doc.meta["title"] ?: firstH1.ifEmpty { currentUri.substringAfterLast('/') }
    }

    private fun makeLinkCard(sigil: String, label: String, sub: String, isForm: Boolean, p: Palette, onTap: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = roundedBox(p.surface, if (isForm) p.accent else p.border, 12, if (isForm) 3 else 2)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(4); bottomMargin = dp(6)
            }
            setOnClickListener { onTap() }
        }
        card.addView(TextView(this).apply {
            text = sigil
            setTextColor(p.accent)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(1), dp(10), 0)
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = label
            setTextColor(p.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.SANS_SERIF
        })
        if (sub.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = sub
                setTextColor(p.muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.MONOSPACE
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        card.addView(col)
        return card
    }

    private fun makeMediaCard(uri: String, alt: String, p: Palette): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox(p.surface, p.border, 12)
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
                header.text = "▣  $alt\nTap to load · $uri"
                return@setOnClickListener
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
                loadedView = diag
                card.addView(diag)
                header.text = "▣  $alt\nTap to hide"
                return@setOnClickListener
            }
            val resolved = if (uri.startsWith("http")) uri
            else if (isMirror && mirror != null) mirror!!.baseUrl.trimEnd('/') + FolioCore.normalizePath(uri)
            else uri
            header.text = "▣  Loading $uri..."
            thread {
                try {
                    val bytes = FolioCore.httpGetBytes(resolved)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: throw IllegalStateException("Not a supported image")
                    runOnUiThread {
                        val iv = ImageView(this).apply {
                            setImageBitmap(bmp)
                            adjustViewBounds = true
                            setBackgroundColor(p.bg)
                            setPadding(dp(8), dp(8), dp(8), dp(8))
                            contentDescription = alt
                        }
                        loadedView = iv
                        card.addView(iv)
                        header.text = "▣  $alt\nTap to hide"
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        header.text = "▣  Could not load ($uri): ${e.message}"
                    }
                }
            }
        }
        card.addView(header)
        return card
    }

    /* ---------- Navigation ---------- */

    private fun navigate(target: String, pushHistory: Boolean = true) {
        if (target.startsWith("#")) {
            scrollToAnchor(target.substring(1)); return
        }
        if (target.startsWith("http://") || target.startsWith("https://") || target.startsWith("mailto:")) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target))); return
        }
        if (pushHistory) {
            history.addLast(HistEntry(isMirror, currentUri, mirror))
            if (history.size > 40) history.removeFirst()
        }
        val pathPart = target.substringBefore('#')
        val frag = target.substringAfter('#', "").ifEmpty { null }
        when {
            pathPart.startsWith("folio://local") -> {
                showLocal(FolioCore.normalizePath(pathPart.removePrefix("folio://local")), frag)
            }
            pathPart.startsWith("folio://") -> {
                toast("Raw TCP folio:// lands in v0.2 — opening mirror dialog")
                showAddressDialog()
            }
            isMirror && mirror != null -> fetchMirrorPath(FolioCore.normalizePath(pathPart), frag)
            else -> showLocal(FolioCore.normalizePath(pathPart), frag)
        }
    }

    private fun goBack() {
        val prev = history.removeLastOrNull() ?: return
        isMirror = prev.isMirror
        mirror = prev.mirrorState
        if (isMirror && mirror != null) {
            fetchMirrorPath(FolioCore.normalizePath(prev.uri.removePrefix(mirror!!.baseUrl)), null)
        } else {
            showLocal(FolioCore.normalizePath(prev.uri.removePrefix("folio://local")), null)
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (history.isNotEmpty()) goBack() else super.onBackPressed()
    }

    private fun scrollToAnchor(slug: String) {
        val target = anchorViews[slug] ?: return
        scrollView.post { scrollView.smoothScrollTo(0, target.top) }
    }

    private fun showLocal(path: String, frag: String?) {
        isMirror = false
        mirror = null
        val p = FolioCore.normalizePath(path)
        currentUri = "folio://local$p"
        val body = pages[p]
        if (body == null) {
            currentRaw = "# 43 Not Found\n\nNo local page at `$p`.\n\n=> /index.folio Back to Home\n"
            currentTitle = renderDocument(currentRaw)
            updateChrome("43", "warn")
            return
        }
        currentRaw = body
        currentTitle = renderDocument(body)
        updateChrome("Local")
        if (frag != null) scrollToAnchor(frag) else scrollView.scrollTo(0, 0)
    }

    private fun openMirror(urlRaw: String, pinnedKeyRaw: String) {
        val baseUrl = urlRaw.trim().trimEnd('/')
        if (!baseUrl.startsWith("https://")) {
            toast("Enter an https:// mirror URL"); return
        }
        val pinned = pinnedKeyRaw.trim().lowercase(Locale.ROOT)
        toast("Fetching signed manifest.folio...")
        thread {
            try {
                val mText = FolioCore.httpGetText("$baseUrl/manifest.folio")
                val parsed = FolioCore.parseManifest(mText)
                    ?: throw IllegalStateException("Missing manifest signature trailer")
                if (pinned.isNotEmpty() && parsed.keyB32.lowercase(Locale.ROOT) != pinned) {
                    throw IllegalStateException("Key mismatch against pinned key!")
                }
                val (ok, reason) = FolioCore.verifyManifest(parsed)
                mirror = MirrorState(baseUrl, pinned.ifEmpty { parsed.keyB32 }, parsed, ok, reason)
                isMirror = true
                runOnUiThread { fetchMirrorPath("/index.folio", null) }
            } catch (e: Exception) {
                runOnUiThread { toast("Mirror error: ${e.message}") }
            }
        }
    }

    private fun fetchMirrorPath(path: String, frag: String?) {
        val m = mirror ?: return
        currentUri = "${m.baseUrl}$path"
        val entry = m.manifest.files[path]
        if (entry == null) {
            renderDocument("# 43 Not Found\n\n`$path` is not in the signed manifest.\n\n=> /index.folio Mirror Home\n")
            updateChrome("43", "warn"); return
        }
        thread {
            try {
                val text = FolioCore.httpGetText("${m.baseUrl}$path")
                if (entry.hash.startsWith("sha256:")) {
                    val actual = "sha256:" + FolioCore.sha256B32(text)
                    if (actual != entry.hash) {
                        runOnUiThread {
                            renderDocument("# Tamper Alert\n\nDigest mismatch on `$path`. Blocked.\n\n=> /index.folio Mirror Home\n")
                            updateChrome("HASH ERR", "bad")
                        }
                        return@thread
                    }
                }
                runOnUiThread {
                    currentRaw = text
                    currentTitle = renderDocument(text)
                    updateChrome(if (m.sigOk) "Signed ✓" else "Unverified", if (m.sigOk) "ok" else "warn")
                    if (frag != null) scrollToAnchor(frag) else scrollView.scrollTo(0, 0)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    renderDocument("# 50 Error\n\n${e.message}\n\n=> folio://local/index.folio Local Home\n")
                    updateChrome("50", "bad")
                }
            }
        }
    }

    /* ---------- Dialogs ---------- */

    private fun toggleBookmark() {
        val idx = bookmarks.indexOfFirst { it.uri == currentUri }
        if (idx == -1) {
            bookmarks.add(Bookmark(currentUri, currentTitle))
            toast("Bookmarked")
        } else {
            bookmarks.removeAt(idx)
            toast("Bookmark removed")
        }
        FolioCore.saveBookmarks(this, bookmarks)
        updateChrome(badgeView.text.toString())
    }

    private fun showAddressDialog() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val urlIn = EditText(this).apply {
            hint = "https://user.github.io/my-folio"
            setText(mirror?.baseUrl ?: "")
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val keyIn = EditText(this).apply {
            hint = "Optional pinned key (base32)"
            setText(mirror?.pinnedKey ?: "")
        }
        col.addView(urlIn); col.addView(keyIn)
        AlertDialog.Builder(this)
            .setTitle("Open HTTPS Mirror")
            .setView(col)
            .setPositiveButton("Open") { _, _ -> openMirror(urlIn.text.toString(), keyIn.text.toString()) }
            .setNeutralButton("Local Home") { _, _ -> navigate("folio://local/index.folio") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPagesDialog() {
        val sorted = pages.keys.sorted().toTypedArray()
        val labels = sorted.map { p ->
            val t = FolioCore.parseFrontmatter(pages[p] ?: "").meta["title"] ?: p
            "$t\n$p"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Local Capsule Pages")
            .setItems(labels) { _, which -> navigate("folio://local${sorted[which]}") }
            .setPositiveButton("+ New Page") { _, _ -> showNewPageDialog() }
            .setNeutralButton("Import File") { _, _ -> launchImportPicker() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showNewPageDialog() {
        val input = EditText(this).apply { hint = "/notes/hello.folio"; setText("/notes/new.folio") }
        AlertDialog.Builder(this)
            .setTitle("New Page Path")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                var path = FolioCore.normalizePath(input.text.toString())
                if (!path.contains('.')) path += ".folio"
                if (!pages.containsKey(path)) {
                    val title = path.substringAfterLast('/').removeSuffix(".folio").replace(Regex("[-_]"), " ")
                    pages[path] = "---\ntitle: $title\ndate: ${FolioCore.todayIso()}\nlang: en\n---\n\n# $title\n\nWrite here...\n\n=> /index.folio Back to Home\n"
                    FolioCore.savePages(this, pages)
                }
                showLocal(path, null)
                showEditorDialog()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showEditorDialog() {
        if (isMirror) { toast("Remote mirrors are read-only"); return }
        val path = FolioCore.normalizePath(currentUri.removePrefix("folio://local"))
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(4))
        }
        val chipsScroll = HorizontalScrollView(this)
        val chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val ed = EditText(this).apply {
            setText(pages[path] ?: "")
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.TOP
            minLines = 10
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val snippets = listOf(
            "# " to "# ", "## " to "## ", "=> " to "=> /path Label",
            "=! " to "=! /img.webp Alt text", "=? " to "=? /post Label",
            "```" to "```caption\ncode\n```", "*em*" to "*text*", "**b**" to "**text**"
        )
        for ((lbl, ins) in snippets) {
            chipsRow.addView(Button(this).apply {
                text = lbl; isAllCaps = false
                setOnClickListener {
                    val s = ed.selectionStart.coerceAtLeast(0)
                    ed.text.insert(s, ins)
                }
            })
        }
        chipsScroll.addView(chipsRow)
        wrap.addView(chipsScroll)
        wrap.addView(ed)

        val builder = AlertDialog.Builder(this)
            .setTitle("Edit $path")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                pages[path] = ed.text.toString()
                FolioCore.savePages(this, pages)
                showLocal(path, null)
                toast("Saved")
            }
            .setNegativeButton("Cancel", null)
        if (path != "/index.folio") {
            builder.setNeutralButton("Delete") { _, _ ->
                pages.remove(path)
                FolioCore.savePages(this, pages)
                showLocal("/index.folio", null)
                toast("Deleted $path")
            }
        }
        builder.show()
    }

    private fun showBookmarksDialog() {
        if (bookmarks.isEmpty()) { toast("Tap ☆ to save a bookmark"); return }
        val labels = bookmarks.map { "${it.title}\n${it.uri}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Saved Bookmarks")
            .setItems(labels) { _, i -> navigate(bookmarks[i].uri) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showComposerDialog(uri: String, label: String) {
        val input = EditText(this).apply {
            hint = "Write your message..."
            minLines = 3
            gravity = Gravity.TOP
        }
        AlertDialog.Builder(this)
            .setTitle(label)
            .setMessage("Preview local POST wire frame (no network request sent):")
            .setView(input)
            .setPositiveButton("Preview") { _, _ ->
                val msg = input.text.toString()
                val size = msg.toByteArray(Charsets.UTF_8).size
                AlertDialog.Builder(this)
                    .setTitle("F/1 POST Frame")
                    .setMessage("POST example.org $uri F/1\ntype: text/plain\nsize: $size\n\n$msg")
                    .setPositiveButton("OK", null)
                    .show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMenuDialog() {
        val options = arrayOf(
            "Theme: ${prefs.theme.replaceFirstChar { it.uppercase() }}",
            "Font: ${prefs.font.replaceFirstChar { it.uppercase() }}",
            "Text size (${prefs.sizeSp}sp)",
            "Publish to GitHub Pages (1-click)",
            "Show / copy site signing key",
            "Reset sample capsule"
        )
        AlertDialog.Builder(this)
            .setTitle("Folio Menu")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickOption("Theme", arrayOf("sepia", "light", "dark", "amoled")) {
                        prefs.theme = it; FolioCore.savePrefs(this, prefs); applyThemeToChrome(); renderDocument(currentRaw)
                    }
                    1 -> pickOption("Font", arrayOf("serif", "sans", "mono")) {
                        prefs.font = it; FolioCore.savePrefs(this, prefs); renderDocument(currentRaw)
                    }
                    2 -> showSizeDialog()
                    3 -> showPublishDialog()
                    4 -> showKeyDialog()
                    5 -> {
                        pages = LinkedHashMap(FolioCore.DEFAULT_PAGES)
                        FolioCore.savePages(this, pages)
                        showLocal("/index.folio", null)
                        toast("Sample capsule restored")
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun pickOption(title: String, items: Array<String>, onPick: (String) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setItems(items) { _, i -> onPick(items[i]) }.show()
    }

    private fun showSizeDialog() {
        val lbl = TextView(this).apply {
            text = "${prefs.sizeSp}sp"; gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(8))
        }
        val seek = SeekBar(this).apply {
            max = 10; progress = (prefs.sizeSp - 14).coerceIn(0, 10)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { lbl.text = "${14 + p}sp" }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), dp(12))
            addView(lbl); addView(seek)
        }
        AlertDialog.Builder(this).setTitle("Text Size").setView(col)
            .setPositiveButton("Apply") { _, _ ->
                prefs.sizeSp = 14 + seek.progress
                FolioCore.savePrefs(this, prefs)
                renderDocument(currentRaw)
            }.show()
    }

    private fun showKeyDialog() {
        try {
            val k = FolioCore.getOrCreateSiteKey()
            val txt = "Algorithm: ${k.alg}\nPublic Key (base32):\n${k.pubB32}"
            AlertDialog.Builder(this)
                .setTitle("Site Signing Key")
                .setMessage(txt)
                .setPositiveButton("Copy Key") { _, _ -> copyText(k.pubB32) }
                .setNegativeButton("Close", null)
                .show()
        } catch (e: Exception) {
            toast("Key error: ${e.message}")
        }
    }

    private fun showPublishDialog() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val ownerIn = EditText(this).apply { hint = "GitHub username"; setText(prefs.ghOwner) }
        val repoIn = EditText(this).apply { hint = "Site repo (e.g. my-folio)"; setText(prefs.ghRepo) }
        val branchIn = EditText(this).apply { hint = "Branch (default: main)"; setText(prefs.ghBranch) }
        val tokenIn = EditText(this).apply {
            hint = "Fine-grained token (Contents: Read & write)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.ghToken)
        }
        val htmlChk = CheckBox(this).apply {
            text = "Also publish zero-JS HTML pages"
            isChecked = prefs.ghWriteHtml
        }
        listOf(ownerIn, repoIn, branchIn, tokenIn, htmlChk).forEach { col.addView(it) }

        AlertDialog.Builder(this)
            .setTitle("Publish to GitHub Pages")
            .setView(col)
            .setPositiveButton("Publish Now") { _, _ ->
                prefs.ghOwner = ownerIn.text.toString().trim()
                prefs.ghRepo = repoIn.text.toString().trim()
                prefs.ghBranch = branchIn.text.toString().trim().ifEmpty { "main" }
                prefs.ghToken = tokenIn.text.toString().trim()
                prefs.ghWriteHtml = htmlChk.isChecked
                FolioCore.savePrefs(this, prefs)
                runOneClickPublish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runOneClickPublish() {
        val progText = TextView(this).apply {
            text = "Signing manifest.folio..."; setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Publishing...")
            .setView(progText)
            .setCancelable(false)
            .show()
        thread {
            try {
                val (liveUrl, pubKey) = FolioCore.publishToGitHubPages(
                    prefs.ghOwner, prefs.ghRepo, prefs.ghBranch, prefs.ghToken,
                    pages, prefs.ghWriteHtml
                ) { status -> runOnUiThread { progText.text = status } }
                runOnUiThread {
                    dlg.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle("Published ✓")
                        .setMessage("GitHub Pages updates in ~30–60s.\n\nMirror URL:\n$liveUrl\n\nPinned Key:\n$pubKey")
                        .setPositiveButton("Open Mirror") { _, _ -> openMirror(liveUrl, pubKey) }
                        .setNeutralButton("Copy URL") { _, _ -> copyText(liveUrl) }
                        .setNegativeButton("Done", null)
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dlg.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle("Publish Failed")
                        .setMessage(e.message ?: "Unknown error")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun launchImportPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_IMPORT_FILE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMPORT_FILE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText() ?: return
                val rawName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "imported"
                val base = rawName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9_-]"), "-")
                val path = FolioCore.normalizePath("/imported/$base.folio")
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
