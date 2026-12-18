package org.folio.reader

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class Prefs(
    var theme: String = "sepia",
    var font: String = "serif",
    var sizeSp: Int = 17,
    var ghOwner: String = "",
    var ghRepo: String = "",
    var ghBranch: String = "main",
    var ghToken: String = "",
    var ghWriteHtml: Boolean = true
)

data class Bookmark(val uri: String, val title: String)

data class ParsedDoc(val meta: Map<String, String>, val lines: List<String>)

data class ManifestEntry(
    val path: String,
    val size: Int,
    val hash: String,
    val type: String,
    val title: String
)

data class ParsedManifest(
    val body: String,
    val alg: String,
    val keyB32: String,
    val sigB32: String,
    val files: Map<String, ManifestEntry>
)

data class KeyInfo(val alg: String, val pubB32: String)

object FolioCore {
    private const val PREF_FILE = "folio_store_v1"
    private const val KS_ALIAS_ED = "folio_site_ed25519"
    private const val KS_ALIAS_EC = "folio_site_ecdsa"

    val DEFAULT_PAGES: LinkedHashMap<String, String> = linkedMapOf(
        "/index.folio" to """
            ---
            title: Welcome to Folio
            author: Local Capsule
            date: 2026-12-18
            lang: en
            summary: Native Android starter capsule with one-click publishing.
            ---

            # Welcome to Folio

            This native Kotlin app runs **completely offline** and has zero third-party dependencies. Edit any page with the **Edit** button, add pages in **Pages**, and tap **Menu → Publish to GitHub Pages** when you want to put your capsule online in one click.

            ## Explore

            => /spec.folio Folio v1 Spec Summary
            => /feed.folio Updates Feed
            => /about.folio How One-Click Publishing Works

            ## Privacy-First Media & Forms

            Media cards never auto-fetch across the network. They display alt-text first until you tap:

            =! demo:noise-diagram Layered diagram: Noise XX/IK transport, F/1 framing, verified text/folio

            =? /guestbook Preview a local POST wire frame

            > "Small protocols succeed when reading feels calm and building stays simple."
        """.trimIndent() + "\n",

        "/spec.folio" to """
            ---
            title: Folio v1 Spec Summary
            date: 2026-12-18
            lang: en
            summary: Framing, headers, and text/folio syntax overview.
            ---

            # Folio v1 Spec Summary

            | Protocol | Port | Transport | Uploads |
            |---|---|---|---|
            | Gopher | 70 | Plain TCP | Type 7 |
            | Gemini | 1965 | TCP + TLS | Titan |
            | Spartan | 300 | Plain TCP | Built-in |
            | Folio | 1966 | TCP + Noise | Built-in POST |

            ## Request Example

            ```F/1 conditional fetch
            >>> GET example.org /feed.folio F/1
            >>> if-hash: m4k2v8q9...
            <<< 34 Not Modified
            ```

            - Closed header set (no cookies or Referer)
            - Verified body digests (SHA-256 here; BLAKE3 on live TCP)
              - Blocks ETag-style supercookies
              - Detects tampered static mirrors
            - Rotation-safe keys & host-scoped identities

            => /index.folio Back to Home
        """.trimIndent() + "\n",

        "/feed.folio" to """
            ---
            title: Updates Feed
            date: 2026-12-18
            lang: en
            summary: Reverse-chronological index of capsule pages.
            ---

            # Updates Feed

            => /index.folio 2026-12-18 — Welcome to Folio
            => /spec.folio 2026-12-18 — Folio v1 Spec Summary
            => /about.folio 2026-12-18 — How One-Click Publishing Works
        """.trimIndent() + "\n",

        "/about.folio" to """
            ---
            title: How One-Click Publishing Works
            date: 2026-12-18
            lang: en
            summary: Free static hosting on GitHub Pages with signed manifests.
            ---

            # One-Click Publishing

            1. Create a free public repo on GitHub (for example `my-folio`)
            2. Enable **Settings → Pages → Deploy from branch (main / root)**
            3. Create a fine-grained token limited to **only that repo** with `Contents: Read and write`
            4. In this app tap **Menu → Publish to GitHub Pages**

            Every upload signs `manifest.folio`, pushes all `.folio` files, adds `.nojekyll`, and generates a clean zero-JS `index.html` for regular browsers.

            => /index.folio Back to Home
        """.trimIndent() + "\n"
    )

    fun loadPages(ctx: Context): LinkedHashMap<String, String> {
        val raw = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getString("pages_json", null) ?: return LinkedHashMap(DEFAULT_PAGES)
        return try {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = obj.getString(k)
            }
            if (out.isEmpty()) LinkedHashMap(DEFAULT_PAGES) else out
        } catch (_: Exception) {
            LinkedHashMap(DEFAULT_PAGES)
        }
    }

    fun savePages(ctx: Context, pages: Map<String, String>) {
        val obj = JSONObject()
        pages.forEach { (k, v) -> obj.put(k, v) }
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit().putString("pages_json", obj.toString()).apply()
    }

    fun loadPrefs(ctx: Context): Prefs {
        val sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        return Prefs(
            theme = sp.getString("theme", "sepia") ?: "sepia",
            font = sp.getString("font", "serif") ?: "serif",
            sizeSp = sp.getInt("size_sp", 17),
            ghOwner = sp.getString("gh_owner", "") ?: "",
            ghRepo = sp.getString("gh_repo", "") ?: "",
            ghBranch = sp.getString("gh_branch", "main") ?: "main",
            ghToken = sp.getString("gh_token", "") ?: "",
            ghWriteHtml = sp.getBoolean("gh_html", true)
        )
    }

    fun savePrefs(ctx: Context, p: Prefs) {
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
            .putString("theme", p.theme)
            .putString("font", p.font)
            .putInt("size_sp", p.sizeSp)
            .putString("gh_owner", p.ghOwner)
            .putString("gh_repo", p.ghRepo)
            .putString("gh_branch", p.ghBranch)
            .putString("gh_token", p.ghToken)
            .putBoolean("gh_html", p.ghWriteHtml)
            .apply()
    }

    fun loadBookmarks(ctx: Context): MutableList<Bookmark> {
        val raw = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getString("bookmarks_json", null)
            ?: return mutableListOf(Bookmark("folio://local/index.folio", "Welcome to Folio"))
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Bookmark>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(Bookmark(o.getString("uri"), o.optString("title", o.getString("uri"))))
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveBookmarks(ctx: Context, list: List<Bookmark>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("uri", it.uri).put("title", it.title))
        }
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit().putString("bookmarks_json", arr.toString()).apply()
    }

    fun normalizePath(p: String): String {
        val base = p.substringBefore('#').substringBefore('?')
        val prefixed = if (base.startsWith("/")) base else "/$base"
        val stack = ArrayDeque<String>()
        for (seg in prefixed.split("/")) {
            when {
                seg.isEmpty() || seg == "." -> Unit
                seg == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(seg)
            }
        }
        return "/" + if (stack.isEmpty()) "index.folio" else stack.joinToString("/")
    }

    fun isSafeUrl(u: String): Boolean {
        val s = u.trim()
        if (s.isEmpty()) return false
        if (s.startsWith("#") || s.startsWith("/") || s.startsWith("./") || s.startsWith("../")) return true
        if (!Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(s)) return true
        val scheme = s.substringBefore(':').lowercase(Locale.ROOT)
        return scheme in setOf("folio", "https", "http", "mailto", "demo")
    }

    fun slugify(text: String, seen: MutableMap<String, Int>? = null): String {
        var base = text.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s-]"), "")
            .trim()
            .replace(Regex("[\\s-]+"), "-")
        if (base.isEmpty()) base = "section"
        if (seen == null) return base
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        return if (n == 1) base else "$base-$n"
    }

    fun parseFrontmatter(raw: String): ParsedDoc {
        val lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val meta = linkedMapOf<String, String>()
        var start = 0
        if (lines.firstOrNull() == "---") {
            val end = (1 until minOf(lines.size, 32)).firstOrNull { lines[it] == "---" } ?: -1
            if (end != -1) {
                for (i in 1 until end) {
                    val m = Regex("^([a-zA-Z_-]+):\\s*(.*)$").matchEntire(lines[i])
                    if (m != null) meta[m.groupValues[1].lowercase(Locale.ROOT)] = m.groupValues[2].trim()
                }
                start = end + 1
            }
        }
        return ParsedDoc(meta, lines.subList(start, lines.size))
    }

    fun utcNowIso(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    fun todayIso(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    fun base32Encode(bytes: ByteArray): String {
        val alpha = "abcdefghijklmnopqrstuvwxyz234567"
        var bits = 0
        var value = 0
        val out = StringBuilder()
        for (b in bytes) {
            value = (value shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                out.append(alpha[(value ushr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) out.append(alpha[(value shl (5 - bits)) and 31])
        return out.toString()
    }

    fun base32Decode(str: String): ByteArray {
        val alpha = "abcdefghijklmnopqrstuvwxyz234567"
        val clean = str.lowercase(Locale.ROOT).filter { it in alpha }
        var bits = 0
        var value = 0
        val out = ByteArrayOutputStream()
        for (ch in clean) {
            val idx = alpha.indexOf(ch)
            value = (value shl 5) or idx
            bits += 5
            if (bits >= 8) {
                out.write((value ushr (bits - 8)) and 0xFF)
                bits -= 8
            }
        }
        return out.toByteArray()
    }

    fun sha256B32(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return base32Encode(md.digest(text.toByteArray(Charsets.UTF_8)))
    }

    /* ---------- Keystore Signing (Ed25519 if supported, else ECDSA-P256) ---------- */

    private fun tryEnsureEd25519(): KeyInfo? {
        if (Build.VERSION.SDK_INT < 31) return null
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(KS_ALIAS_ED)) {
                val kpg = KeyPairGenerator.getInstance("Ed25519", "AndroidKeyStore")
                val spec = KeyGenParameterSpec.Builder(
                    KS_ALIAS_ED,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                ).setDigests(KeyProperties.DIGEST_NONE).build()
                kpg.initialize(spec)
                kpg.generateKeyPair()
            }
            // Verify Signature algorithm works on this OEM build
            val priv = ks.getKey(KS_ALIAS_ED, null) as java.security.PrivateKey
            Signature.getInstance("Ed25519").initSign(priv)
            val enc = ks.getCertificate(KS_ALIAS_ED).publicKey.encoded
            val raw = if (enc.size >= 32) enc.copyOfRange(enc.size - 32, enc.size) else enc
            KeyInfo("ed25519", base32Encode(raw))
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureEcdsa(): KeyInfo {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KS_ALIAS_EC)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KS_ALIAS_EC,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            ).setDigests(KeyProperties.DIGEST_SHA256).build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        val enc = ks.getCertificate(KS_ALIAS_EC).publicKey.encoded
        return KeyInfo("ecdsa-p256", base32Encode(enc))
    }

    fun getOrCreateSiteKey(): KeyInfo = tryEnsureEd25519() ?: ensureEcdsa()

    fun signBytes(data: ByteArray): Triple<String, String, String> {
        val ed = tryEnsureEd25519()
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return if (ed != null) {
            val priv = ks.getKey(KS_ALIAS_ED, null) as java.security.PrivateKey
            val sig = Signature.getInstance("Ed25519").run {
                initSign(priv); update(data); sign()
            }
            Triple(ed.alg, ed.pubB32, base32Encode(sig))
        } else {
            val ec = ensureEcdsa()
            val priv = ks.getKey(KS_ALIAS_EC, null) as java.security.PrivateKey
            val sig = Signature.getInstance("SHA256withECDSA").run {
                initSign(priv); update(data); sign()
            }
            Triple(ec.alg, ec.pubB32, base32Encode(sig))
        }
    }

    fun verifyManifest(m: ParsedManifest): Pair<Boolean, String> {
        return try {
            val pubBytes = base32Decode(m.keyB32)
            val sigBytes = base32Decode(m.sigB32)
            val data = m.body.toByteArray(Charsets.UTF_8)
            when (m.alg.lowercase(Locale.ROOT)) {
                "ed25519" -> {
                    val x509 = if (pubBytes.size == 32) {
                        val prefix = byteArrayOf(
                            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
                        )
                        prefix + pubBytes
                    } else pubBytes
                    val pubKey = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(x509))
                    val ok = Signature.getInstance("Ed25519").run {
                        initVerify(pubKey); update(data); verify(sigBytes)
                    }
                    ok to if (ok) "Ed25519 signature valid" else "Ed25519 signature mismatch"
                }
                "ecdsa-p256" -> {
                    val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pubBytes))
                    val ok = Signature.getInstance("SHA256withECDSA").run {
                        initVerify(pubKey); update(data); verify(sigBytes)
                    }
                    ok to if (ok) "ECDSA-P256 signature valid" else "ECDSA signature mismatch"
                }
                else -> false to "Unknown signature algorithm: ${m.alg}"
            }
        } catch (e: Exception) {
            false to "Verify unavailable: ${e.message ?: "unsupported algorithm"}"
        }
    }

    fun buildSignedManifest(pages: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append("folio-manifest: 1\n")
        sb.append("generated: ").append(utcNowIso()).append('\n')
        for (path in pages.keys.sorted()) {
            val raw = pages[path] ?: ""
            val bytes = raw.toByteArray(Charsets.UTF_8)
            val doc = parseFrontmatter(raw)
            val title = (doc.meta["title"] ?: path).replace(Regex("\\s+"), " ")
            sb.append(path).append('\t')
                .append(bytes.size).append('\t')
                .append("sha256:").append(sha256B32(raw)).append('\t')
                .append("text/folio\t")
                .append(title).append('\n')
        }
        val body = sb.toString()
        val (alg, pubB32, sigB32) = signBytes(body.toByteArray(Charsets.UTF_8))
        return "${body}---\nalg: $alg\nkey: $pubB32\nsig: $sigB32\n"
    }

    fun parseManifest(text: String): ParsedManifest? {
        val norm = text.replace("\r\n", "\n")
        val sep = "\n---\n"
        val idx = norm.lastIndexOf(sep)
        if (idx == -1) return null
        val body = norm.substring(0, idx + 1)
        val trailer = norm.substring(idx + sep.length)
        var alg = "ed25519"
        var key = ""
        var sig = ""
        for (line in trailer.split("\n")) {
            when {
                line.startsWith("alg:") -> alg = line.substring(4).trim()
                line.startsWith("key:") -> key = line.substring(4).trim()
                line.startsWith("sig:") -> sig = line.substring(4).trim()
            }
        }
        val files = linkedMapOf<String, ManifestEntry>()
        for (line in body.split("\n")) {
            if (!line.startsWith("/")) continue
            val parts = line.split("\t")
            if (parts.size >= 3) {
                files[parts[0]] = ManifestEntry(
                    path = parts[0],
                    size = parts[1].toIntOrNull() ?: 0,
                    hash = parts[2],
                    type = parts.getOrNull(3) ?: "text/folio",
                    title = parts.getOrNull(4) ?: parts[0]
                )
            }
        }
        return ParsedManifest(body, alg, key, sig, files)
    }

    /* ---------- Zero-JS static HTML exporter ---------- */

    fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun renderInlineHtml(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length) {
                out.append(escapeHtml(text[i + 1].toString()))
                i += 2
                continue
            }
            if (ch == '`') {
                val end = text.indexOf('`', i + 1)
                if (end != -1) {
                    out.append("<code>").append(escapeHtml(text.substring(i + 1, end))).append("</code>")
                    i = end + 1
                    continue
                }
            }
            if (ch == '*' && i + 1 < text.length && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    out.append("<strong>").append(escapeHtml(text.substring(i + 2, end))).append("</strong>")
                    i = end + 2
                    continue
                }
            }
            if (ch == '*' && i + 1 < text.length && text[i + 1] != ' ') {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && text[end - 1] != ' ') {
                    out.append("<em>").append(escapeHtml(text.substring(i + 1, end))).append("</em>")
                    i = end + 1
                    continue
                }
            }
            if (ch == '[') {
                val cb = text.indexOf(']', i + 1)
                if (cb != -1 && cb + 1 < text.length && text[cb + 1] == '(') {
                    val cp = text.indexOf(')', cb + 2)
                    if (cp != -1) {
                        val lbl = text.substring(i + 1, cb)
                        val href = text.substring(cb + 2, cp).trim()
                        if (isSafeUrl(href)) {
                            val mapped = href.replace(Regex("\\.folio(#|$)"), ".html$1")
                            out.append("<a href=\"").append(escapeHtml(mapped)).append("\">")
                                .append(escapeHtml(lbl.ifEmpty { href })).append("</a>")
                            i = cp + 1
                            continue
                        }
                    }
                }
            }
            out.append(escapeHtml(ch.toString()))
            i++
        }
        return out.toString()
    }

    fun exportStaticHtml(raw: String, fallbackTitle: String): String {
        val doc = parseFrontmatter(raw)
        val title = doc.meta["title"] ?: fallbackTitle
        val body = StringBuilder()
        val seen = mutableMapOf<String, Int>()
        val para = mutableListOf<String>()
        fun flushPara() {
            if (para.isEmpty()) return
            body.append("<p>")
            para.forEachIndexed { idx, l ->
                val br = l.endsWith("\\")
                val clean = if (br) l.dropLast(1) else l
                if (idx > 0 && !para[idx - 1].endsWith("\\")) body.append(' ')
                body.append(renderInlineHtml(clean))
                if (br && idx < para.lastIndex) body.append("<br>")
            }
            body.append("</p>\n")
            para.clear()
        }
        var i = 0
        val lines = doc.lines
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.isBlank() -> { flushPara(); i++ }
                l.startsWith("```") -> {
                    flushPara()
                    val cap = l.substring(3).trim()
                    val code = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].startsWith("```")) { code.add(lines[i]); i++ }
                    if (i < lines.size) i++
                    body.append("<pre>")
                    if (cap.isNotEmpty()) body.append("<!-- ").append(escapeHtml(cap)).append(" -->")
                    body.append(escapeHtml(code.joinToString("\n"))).append("</pre>\n")
                }
                Regex("^#{1,3}\\s+").containsMatchIn(l) -> {
                    flushPara()
                    val level = l.takeWhile { it == '#' }.length
                    val txt = l.substring(level).trim()
                    val slug = slugify(txt, seen)
                    body.append("<h$level id=\"$slug\">").append(escapeHtml(txt)).append("</h$level>\n")
                    i++
                }
                l.startsWith("=> ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && isSafeUrl(m.groupValues[1])) {
                        val u = m.groupValues[1].replace(Regex("\\.folio(#|$)"), ".html$1")
                        val lbl = m.groupValues[2].ifBlank { m.groupValues[1] }
                        body.append("<a class=\"btn\" href=\"").append(escapeHtml(u)).append("\">")
                            .append("<span class=\"ar\">=&gt;</span> ").append(escapeHtml(lbl)).append("</a>\n")
                    }
                    i++
                }
                l.startsWith("=! ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null) {
                        val alt = m.groupValues[2].ifBlank { m.groupValues[1] }
                        body.append("<div class=\"card\">Media: ").append(escapeHtml(alt)).append("</div>\n")
                    }
                    i++
                }
                l.startsWith("=? ") -> {
                    flushPara()
                    val lbl = l.substring(3).trim()
                    body.append("<div class=\"card\">Form endpoint: ").append(escapeHtml(lbl)).append("</div>\n")
                    i++
                }
                l.startsWith(">") -> {
                    flushPara()
                    val q = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith(">")) {
                        q.add(lines[i].removePrefix(">").trimStart()); i++
                    }
                    body.append("<blockquote>").append(renderInlineHtml(q.joinToString(" "))).append("</blockquote>\n")
                }
                l.startsWith("|") -> {
                    flushPara()
                    val rows = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith("|")) { rows.add(lines[i]); i++ }
                    val split: (String) -> List<String> = { r ->
                        r.trim().trim('|').split("|").map { it.trim() }
                    }
                    val hasSep = rows.size >= 2 && Regex("^\\|?[\\s:-]+(\\|[\\s:-]+)+\\|?$").matches(rows[1].trim())
                    body.append("<div class=\"tw\"><table>")
                    if (hasSep) {
                        body.append("<thead><tr>")
                        split(rows[0]).forEach { body.append("<th>").append(renderInlineHtml(it)).append("</th>") }
                        body.append("</tr></thead>")
                    }
                    body.append("<tbody>")
                    for (r in (if (hasSep) 2 else 0) until rows.size) {
                        body.append("<tr>")
                        split(rows[r]).forEach { body.append("<td>").append(renderInlineHtml(it)).append("</td>") }
                        body.append("</tr>")
                    }
                    body.append("</tbody></table></div>\n")
                }
                Regex("^\\s{0,2}(-\\s+|\\d+\\.\\s+)").containsMatchIn(l) -> {
                    flushPara()
                    val ordered = l.trimStart().first().isDigit()
                    val tag = if (ordered) "ol" else "ul"
                    body.append("<$tag>")
                    while (i < lines.size && Regex("^\\s{0,2}(-\\s+|\\d+\\.\\s+)").containsMatchIn(lines[i])) {
                        val txt = lines[i].trimStart().replace(Regex("^(-|\\d+\\.)\\s+"), "")
                        body.append("<li>").append(renderInlineHtml(txt)).append("</li>")
                        i++
                    }
                    body.append("</$tag>\n")
                }
                else -> { para.add(l); i++ }
            }
        }
        flushPara()
        return """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${escapeHtml(title)}</title><style>body{margin:0;padding:24px 20px 60px;background:#f6f1e7;color:#2a241d;font:17px/1.68 Georgia,serif}main{max-width:680px;margin:0 auto}a{color:#7a4b2a}.btn{display:block;padding:11px 14px;margin:8px 0;background:#efe8da;border:1px solid #d8ccb5;border-radius:12px;color:#2a241d;text-decoration:none;font:15px system-ui,sans-serif}.ar{color:#7a4b2a;font-family:monospace;font-weight:700}.card{padding:11px 14px;margin:10px 0;border:1px dashed #d8ccb5;border-radius:10px;background:#efe8da;font:14px system-ui,sans-serif}pre{background:#efe8da;border:1px solid #d8ccb5;border-radius:10px;padding:12px;overflow-x:auto;font:13px/1.5 monospace}blockquote{border-left:3px solid #7a4b2a;margin:1em 0;padding-left:14px;color:#6f6354;font-style:italic}.tw{overflow-x:auto;border:1px solid #d8ccb5;border-radius:10px;margin:1em 0}table{width:100%;border-collapse:collapse;font:14px system-ui,sans-serif}th,td{padding:8px 12px;border-bottom:1px solid #d8ccb5;text-align:left}th{background:#efe8da}</style></head><body><main>$body</main></body></html>"""
    }

    /* ---------- HTTPS fetch & One-Click GitHub Pages Upload ---------- */

    fun httpGetText(urlStr: String, maxBytes: Int = 2_000_000): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "FolioReader-Android/0.1")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > maxBytes) throw IllegalStateException("File exceeds size limit")
                    out.write(buf, 0, n)
                }
                out.toString("UTF-8")
            }
        } finally {
            conn.disconnect()
        }
    }

    fun httpGetBytes(urlStr: String, maxBytes: Int = 4_000_000): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "FolioReader-Android/0.1")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > maxBytes) throw IllegalStateException("Media exceeds 4 MB")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun githubGetSha(
        owner: String,
        repo: String,
        branch: String,
        remotePath: String,
        token: String
    ): String? {
        val encodedPath = remotePath.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val url = URL("https://api.github.com/repos/$owner/$repo/contents/$encodedPath?ref=$branch")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "FolioReader-Android/0.1")
        }
        return try {
            when (conn.responseCode) {
                200 -> {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
                    JSONObject(body).optString("sha", "").ifEmpty { null }
                }
                404 -> null
                else -> {
                    val err = conn.errorStream?.bufferedReader()?.readText() ?: ""
                    throw IllegalStateException("GET $remotePath failed (${conn.responseCode}): $err")
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun githubPutFile(
        owner: String,
        repo: String,
        branch: String,
        remotePath: String,
        content: String,
        token: String
    ) {
        val sha = githubGetSha(owner, repo, branch, remotePath, token)
        val encodedPath = remotePath.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val url = URL("https://api.github.com/repos/$owner/$repo/contents/$encodedPath")
        val payload = JSONObject()
            .put("message", "Publish $remotePath from Folio")
            .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            .put("branch", branch)
        if (sha != null) payload.put("sha", sha)

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "FolioReader-Android/0.1")
        }
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..201) {
                val err = conn.errorStream?.bufferedReader()?.readText() ?: ""
                throw IllegalStateException("PUT $remotePath failed ($code): $err")
            }
        } finally {
            conn.disconnect()
        }
    }

    fun publishToGitHubPages(
        owner: String,
        repo: String,
        branch: String,
        token: String,
        pages: Map<String, String>,
        includeHtml: Boolean,
        onProgress: (String) -> Unit
    ): Pair<String, String> {
        val o = owner.trim()
        val r = repo.trim()
        val b = branch.trim().ifEmpty { "main" }
        val t = token.trim()
        require(o.isNotEmpty() && r.isNotEmpty() && t.isNotEmpty()) { "Owner, repo, and token are required" }

        val manifest = buildSignedManifest(pages)
        val queue = linkedMapOf<String, String>()
        pages.keys.sorted().forEach { path ->
            val clean = path.trimStart('/')
            queue[clean] = pages[path] ?: ""
            if (includeHtml) {
                val htmlName = clean.replace(Regex("\\.folio$"), ".html")
                val doc = parseFrontmatter(pages[path] ?: "")
                queue[htmlName] = exportStaticHtml(pages[path] ?: "", doc.meta["title"] ?: clean)
            }
        }
        queue["manifest.folio"] = manifest
        queue[".nojekyll"] = ""

        val total = queue.size
        var idx = 0
        for ((remotePath, body) in queue) {
            idx++
            onProgress("Uploading $idx/$total: $remotePath")
            githubPutFile(o, r, b, remotePath, body, t)
        }
        val keyInfo = getOrCreateSiteKey()
        val liveUrl = if (r.equals("$o.github.io", ignoreCase = true)) {
            "https://$o.github.io"
        } else {
            "https://$o.github.io/$r"
        }
        return liveUrl to keyInfo.pubB32
    }
}