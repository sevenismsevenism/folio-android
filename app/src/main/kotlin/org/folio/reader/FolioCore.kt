package org.folio.reader

import android.content.Context
import android.net.DnsResolver
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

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

data class GeminiResult(
    val status: Int,
    val meta: String,
    val mime: String,
    val charset: String,
    val body: ByteArray,
    val finalUrl: String
)

data class DnsBootstrap(val keyB32: String?, val mirrorUrl: String?, val rawRecord: String)

data class F1Response(
    val status: Int,
    val reason: String,
    val headers: Map<String, String>,
    val body: ByteArray
)

data class FormField(
    val kind: String,
    val name: String,
    val label: String,
    val options: List<String> = emptyList()
)

object FolioCore {
    const val FENCE = "\u0060\u0060\u0060"

    private const val PREF_FILE = "folio_store_v1"
    private const val KS_ALIAS_ED = "folio_site_ed25519"
    private const val KS_ALIAS_EC = "folio_site_ecdsa"

    val DEFAULT_PAGES: LinkedHashMap<String, String> = linkedMapOf(
        "/index.folio" to """
            ---
            title: Welcome to Folio
            author: Local Capsule
            date: 2026-12-20
            lang: en
            summary: Unified Folio and Gemini reader with one-click GitHub Pages publishing.
            ---

            # Welcome to Folio

            This native Kotlin app reads **both folio capsules and live gemini sites** with zero external dependencies and zero pop-up boxes.

            ## Local Capsule

            => /spec.folio Folio v1 Spec Summary
            => /feed.folio Updates Feed
            => /about.folio How One-Click Publishing Works

            ## Live Geminispace

            => gemini://geminiprotocol.net/ Project Gemini Home & Spec
            => gemini://warmedal.se/~antenna/ Antenna Aggregator
            => gemini://offpunk.net/ Offpunk Browser & Docs
            => gemini://gem.sdf.org/ SDF Gemini Portal

            ## Privacy-First Media & Forms

            =! demo:noise-diagram Layered diagram: Noise XX/IK transport, F/1 framing, verified text/folio

            =? /guestbook.form Try a multi-field text/folio-form preview

            > "Small protocols succeed when reading feels calm and building stays simple."
        """.trimIndent() + "\n",

        "/guestbook.form" to """
            text name Your name
            select topic Note,Question,Bug,Link Topic
            secret code Optional passphrase (masked)
            file attachment Optional file
            text message Your message
        """.trimIndent() + "\n",

        "/spec.folio" to """
            ---
            title: Folio v1 Spec Summary
            date: 2026-12-20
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

            ${FENCE}F/1 conditional fetch
            >>> GET example.org /feed.folio F/1
            >>> if-hash: m4k2v8q9...
            <<< 34 Not Modified
            ${FENCE}

            - Closed header set (no cookies or Referer)
            - Verified body digests (SHA-256 here; BLAKE3 on live TCP)
              - Blocks ETag-style supercookies
              - Detects tampered static mirrors
            - Rotation-safe keys (104-byte signed rollover record)
            - Host-scoped client identities derived from one recovery seed

            ---

            => /index.folio Back to Home
        """.trimIndent() + "\n",

        "/feed.folio" to """
            ---
            title: Updates Feed
            date: 2026-12-20
            lang: en
            summary: Reverse-chronological index of capsule pages.
            ---

            # Updates Feed

            => /index.folio 2026-12-20 — Welcome to Folio (Gemini + F/1)
            => /spec.folio 2026-12-20 — Folio v1 Spec Summary
            => /about.folio 2026-12-20 — How One-Click Publishing Works
        """.trimIndent() + "\n",

        "/about.folio" to """
            ---
            title: How One-Click Publishing Works
            date: 2026-12-20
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

    /* ---------- Persistence ---------- */

    fun loadPages(ctx: Context): LinkedHashMap<String, String> {
        val raw = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getString("pages_json", null) ?: return LinkedHashMap(DEFAULT_PAGES)
        return try {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            val iter = obj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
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
            ?: return mutableListOf(
                Bookmark("folio://local/index.folio", "Welcome to Folio"),
                Bookmark("gemini://geminiprotocol.net/", "Project Gemini"),
                Bookmark("gemini://warmedal.se/~antenna/", "Antenna Feed")
            )
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Bookmark>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val uri = o.getString("uri")
                list.add(Bookmark(uri, o.optString("title", uri)))
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveBookmarks(ctx: Context, list: List<Bookmark>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("uri", it.uri).put("title", it.title)) }
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit().putString("bookmarks_json", arr.toString()).apply()
    }

    /* ---------- Verified Mirror Cache (anti-supercookie SHA-256) ---------- */

    fun mirrorCachePut(ctx: Context, url: String, expectedHash: String, body: String) {
        if (!expectedHash.startsWith("sha256:")) return
        if ("sha256:" + sha256B32(body) != expectedHash) return
        val sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val obj = try {
            JSONObject(sp.getString("mirror_cache", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        obj.put(url, JSONObject().put("hash", expectedHash).put("body", body).put("saved", utcNowIso()))
        val keys = mutableListOf<String>()
        val iter = obj.keys()
        while (iter.hasNext()) keys.add(iter.next())
        if (keys.size > 30) {
            keys.take(keys.size - 30).forEach { oldKey -> obj.remove(oldKey) }
        }
        sp.edit().putString("mirror_cache", obj.toString()).apply()
    }

    fun mirrorCacheGet(ctx: Context, url: String, expectedHash: String): String? {
        val sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val obj = try {
            JSONObject(sp.getString("mirror_cache", "{}") ?: "{}")
        } catch (_: Exception) {
            return null
        }
        val entry = obj.optJSONObject(url) ?: return null
        if (entry.optString("hash") != expectedHash) return null
        val body = entry.optString("body", "")
        if ("sha256:" + sha256B32(body) != expectedHash) return null
        return body
    }

    /* ---------- Helpers ---------- */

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

    fun resolveUri(baseUrl: String, relative: String): String {
        val rel = relative.trim().replace(" ", "%20")
        if (rel.startsWith("gemini://", true) || rel.startsWith("folio://", true) ||
            rel.startsWith("https://", true) || rel.startsWith("http://", true) ||
            rel.startsWith("mailto:", true)
        ) return rel
        return try {
            URI(baseUrl.replace(" ", "%20")).resolve(rel).toString()
        } catch (_: Exception) {
            if (rel.startsWith("/")) {
                try {
                    val b = URI(baseUrl.replace(" ", "%20"))
                    val portPart = if (b.port > 0) ":${b.port}" else ""
                    "${b.scheme}://${b.host}$portPart$rel"
                } catch (_: Exception) {
                    rel
                }
            } else {
                baseUrl.substringBeforeLast('/') + "/" + rel
            }
        }
    }

    fun isSafeUrl(u: String): Boolean {
        val s = u.trim()
        if (s.isEmpty()) return false
        if (s.startsWith("#") || s.startsWith("/") || s.startsWith("./") || s.startsWith("../")) return true
        if (!Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(s)) return true
        val scheme = s.substringBefore(':').lowercase(Locale.ROOT)
        return scheme in setOf("folio", "gemini", "https", "http", "mailto", "demo")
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

    fun parseFolioForm(raw: String): List<FormField> {
        val out = mutableListOf<FormField>()
        for (line in raw.replace("\r\n", "\n").split("\n")) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val parts = t.split(Regex("\\s+"), limit = 3)
            val kind = parts[0].lowercase(Locale.ROOT)
            if (kind !in setOf("text", "secret", "select", "file")) continue
            val name = parts.getOrNull(1) ?: continue
            if (kind == "select") {
                val p4 = t.split(Regex("\\s+"), limit = 4)
                val opts = (p4.getOrNull(2) ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val lbl = p4.getOrNull(3) ?: name
                out.add(FormField(kind, name, lbl, opts))
            } else {
                val lbl = parts.getOrNull(2) ?: name
                out.add(FormField(kind, name, lbl))
            }
        }
        return out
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
            value = (value shl 5) or alpha.indexOf(ch)
            bits += 5
            if (bits >= 8) {
                out.write((value ushr (bits - 8)) and 0xFF)
                bits -= 8
            }
        }
        return out.toByteArray()
    }

    fun sha256B32(text: String): String =
        base32Encode(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    /* ---------- Host-Scoped Client Identity Seed (HKDF-Expand / HMAC-SHA256) ---------- */

    fun getOrCreateMasterSeed(ctx: Context): ByteArray {
        val sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val existing = sp.getString("master_seed_b64", null)
        if (existing != null) return Base64.decode(existing, Base64.NO_WRAP)
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        sp.edit().putString("master_seed_b64", Base64.encodeToString(seed, Base64.NO_WRAP)).apply()
        return seed
    }

    fun deriveHostIdentity(ctx: Context, host: String): String {
        val seed = getOrCreateMasterSeed(ctx)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(seed, "HmacSHA256"))
        val info = ("folio-id|" + host.trim().lowercase(Locale.ROOT)).toByteArray(Charsets.UTF_8) + byteArrayOf(1)
        return base32Encode(mac.doFinal(info))
    }

    /* ---------- Keystore Signing + 104-byte Key-Rotation Verifier ---------- */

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
            val priv = ks.getKey(KS_ALIAS_ED, null) as PrivateKey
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
            val priv = ks.getKey(KS_ALIAS_ED, null) as PrivateKey
            val sig = Signature.getInstance("Ed25519").run { initSign(priv); update(data); sign() }
            Triple(ed.alg, ed.pubB32, base32Encode(sig))
        } else {
            val ec = ensureEcdsa()
            val priv = ks.getKey(KS_ALIAS_EC, null) as PrivateKey
            val sig = Signature.getInstance("SHA256withECDSA").run { initSign(priv); update(data); sign() }
            Triple(ec.alg, ec.pubB32, base32Encode(sig))
        }
    }

    fun verifyRawSignature(alg: String, pubB32: String, data: ByteArray, sigBytes: ByteArray): Pair<Boolean, String> {
        return try {
            val pubBytes = base32Decode(pubB32)
            when (alg.lowercase(Locale.ROOT)) {
                "ed25519" -> {
                    val x509 = if (pubBytes.size == 32) {
                        byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00) + pubBytes
                    } else {
                        pubBytes
                    }
                    val pubKey = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(x509))
                    val ok = Signature.getInstance("Ed25519").run { initVerify(pubKey); update(data); verify(sigBytes) }
                    ok to if (ok) "Ed25519 signature valid" else "Ed25519 signature mismatch"
                }
                "ecdsa-p256" -> {
                    val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pubBytes))
                    val ok = Signature.getInstance("SHA256withECDSA").run { initVerify(pubKey); update(data); verify(sigBytes) }
                    ok to if (ok) "ECDSA-P256 signature valid" else "ECDSA signature mismatch"
                }
                else -> false to "Unknown signature algorithm: $alg"
            }
        } catch (e: Exception) {
            false to "Verify unavailable: ${e.message ?: "unsupported"}"
        }
    }

    fun verifyManifest(m: ParsedManifest): Pair<Boolean, String> =
        verifyRawSignature(m.alg, m.keyB32, m.body.toByteArray(Charsets.UTF_8), base32Decode(m.sigB32))

    // 104-byte Ed25519 rotation record: next_id_pub (32B) || expires_unix_be (8B) || sig (64B)
    fun verifyRotationRecord(
        oldPubB32: String,
        record: ByteArray,
        nowUnix: Long = System.currentTimeMillis() / 1000L
    ): String? {
        if (record.size != 104) return null
        val signedPart = record.copyOfRange(0, 40)
        val nextPub = record.copyOfRange(0, 32)
        val expires = ByteBuffer.wrap(record.copyOfRange(32, 40)).long
        if (expires < nowUnix) return null
        val sig = record.copyOfRange(40, 104)
        val (ok, _) = verifyRawSignature("ed25519", oldPubB32, signedPart, sig)
        return if (ok) base32Encode(nextPub) else null
    }

    /* ---------- F/1 Wire Framing Engine ---------- */

    object F1Framing {
        val ALLOWED_REQ_HEADERS = setOf("size", "type", "range", "if-hash", "lang")
        val ALLOWED_RESP_HEADERS = setOf(
            "type", "size", "hash", "date", "lang", "range",
            "cache", "retry", "summary", "robots", "upload"
        )
        const val MAX_HEADER_BYTES = 1024

        fun encodeChunked(data: ByteArray, chunkSize: Int = 1024): ByteArray {
            val out = ByteArrayOutputStream()
            var offset = 0
            while (offset < data.size) {
                val len = minOf(chunkSize, data.size - offset)
                out.write("${len.toString(16)}\n".toByteArray(Charsets.UTF_8))
                out.write(data, offset, len)
                out.write('\n'.code)
                offset += len
            }
            out.write("0\n".toByteArray(Charsets.UTF_8))
            return out.toByteArray()
        }

        fun decodeChunked(encoded: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            var pos = 0
            while (pos < encoded.size) {
                val nl = (pos until encoded.size).firstOrNull { encoded[it] == '\n'.code.toByte() }
                    ?: throw IllegalStateException("Unterminated chunk length")
                val lenHex = String(encoded, pos, nl - pos, Charsets.UTF_8).trim()
                val len = lenHex.toIntOrNull(16) ?: throw IllegalStateException("Invalid chunk length: $lenHex")
                pos = nl + 1
                if (len == 0) break
                if (pos + len > encoded.size) throw IllegalStateException("Truncated chunk payload")
                out.write(encoded, pos, len)
                pos += len
                if (pos < encoded.size && encoded[pos] == '\n'.code.toByte()) pos++
            }
            return out.toByteArray()
        }

        fun formatRequest(
            verb: String,
            host: String,
            pathAndQuery: String,
            headers: Map<String, String> = emptyMap(),
            body: ByteArray? = null,
            useChunked: Boolean = false
        ): ByteArray {
            val v = verb.uppercase(Locale.ROOT)
            require(v in setOf("GET", "HEAD", "POST")) { "Unsupported verb: $v" }
            val cleanPath = pathAndQuery.substringBefore('#').let { if (it.startsWith("/")) it else "/$it" }
            val hdrMap = sortedMapOf<String, String>()
            headers.forEach { (k, value) ->
                val lk = k.lowercase(Locale.ROOT)
                require(lk in ALLOWED_REQ_HEADERS) { "Disallowed request header: $k" }
                hdrMap[lk] = value.replace("\r", "").replace("\n", "")
            }
            if (body != null) {
                hdrMap["size"] = if (useChunked) "chunked" else body.size.toString()
            }
            val sb = StringBuilder("$v $host $cleanPath F/1\n")
            hdrMap.forEach { (k, value) -> sb.append("$k: $value\n") }
            val hdrBytes = sb.toString().toByteArray(Charsets.UTF_8)
            require(hdrBytes.size <= MAX_HEADER_BYTES) { "Header block exceeds 1024 bytes" }
            val out = ByteArrayOutputStream()
            out.write(hdrBytes)
            out.write('\n'.code)
            if (body != null) {
                out.write(if (useChunked) encodeChunked(body) else body)
            }
            return out.toByteArray()
        }

        fun parseResponse(raw: ByteArray): F1Response {
            val sepIdx = (0 until raw.size - 1).firstOrNull {
                raw[it] == '\n'.code.toByte() && raw[it + 1] == '\n'.code.toByte()
            } ?: raw.size
            val hdrText = String(raw, 0, sepIdx, Charsets.UTF_8)
            val lines = hdrText.split('\n')
            val statusLine = lines.firstOrNull() ?: throw IllegalStateException("Empty F/1 response")
            val code = statusLine.take(2).toIntOrNull() ?: throw IllegalStateException("Bad status code")
            val reason = statusLine.drop(2).trim()
            val hdrs = linkedMapOf<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                    if (k in ALLOWED_RESP_HEADERS) hdrs[k] = line.substring(colon + 1).trim()
                }
            }
            val bodyStart = if (sepIdx + 2 <= raw.size) sepIdx + 2 else raw.size
            val rawBody = raw.copyOfRange(bodyStart, raw.size)
            val sizeVal = hdrs["size"]
            val body = when {
                sizeVal == "chunked" -> decodeChunked(rawBody)
                sizeVal != null -> {
                    val declared = sizeVal.toIntOrNull()
                    if (declared != null && declared in 0..rawBody.size) rawBody.copyOfRange(0, declared) else rawBody
                }
                else -> rawBody
            }
            return F1Response(code, reason, hdrs, body)
        }
    }

    /* ---------- DNS TXT Bootstrap (_folio.<host>, API 29+) ---------- */

    fun lookupDnsTxt(host: String): DnsBootstrap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val qHost = "_folio.${host.trim().trimEnd('.')}"
        val exec = Executors.newSingleThreadExecutor()
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<ByteArray?>(null)
        return try {
            DnsResolver.getInstance().rawQuery(
                null, qHost, DnsResolver.CLASS_IN, 16, DnsResolver.FLAG_EMPTY, exec, null,
                object : DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(answer: ByteArray, rcode: Int) {
                        if (rcode == 0) resultRef.set(answer)
                        latch.countDown()
                    }
                    override fun onError(error: DnsResolver.DnsException) {
                        latch.countDown()
                    }
                }
            )
            latch.await(4, TimeUnit.SECONDS)
            val pkt = resultRef.get() ?: return null
            val records = parseDnsTxtRecords(pkt)
            val match = records.firstOrNull { it.contains("v=folio1") } ?: return null
            val k = Regex("\\bk=([a-z2-7]+)", RegexOption.IGNORE_CASE).find(match)?.groupValues?.get(1)
            val m = Regex("\\bm=(https://\\S+)").find(match)?.groupValues?.get(1)?.trim('"')
            DnsBootstrap(k, m, match)
        } catch (_: Exception) {
            null
        } finally {
            exec.shutdown()
        }
    }

    private fun skipDnsName(pkt: ByteArray, start: Int): Int {
        var pos = start
        while (pos < pkt.size) {
            val len = pkt[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if ((len and 0xC0) == 0xC0) return pos + 2
            pos += 1 + len
        }
        return pkt.size
    }

    private fun parseDnsTxtRecords(pkt: ByteArray): List<String> {
        if (pkt.size < 12) return emptyList()
        val qdCount = ((pkt[4].toInt() and 0xFF) shl 8) or (pkt[5].toInt() and 0xFF)
        val anCount = ((pkt[6].toInt() and 0xFF) shl 8) or (pkt[7].toInt() and 0xFF)
        var pos = 12
        repeat(qdCount) {
            pos = skipDnsName(pkt, pos) + 4
        }
        val out = mutableListOf<String>()
        repeat(anCount) {
            if (pos + 10 > pkt.size) return out
            pos = skipDnsName(pkt, pos)
            val type = ((pkt[pos].toInt() and 0xFF) shl 8) or (pkt[pos + 1].toInt() and 0xFF)
            val rdLen = ((pkt[pos + 8].toInt() and 0xFF) shl 8) or (pkt[pos + 9].toInt() and 0xFF)
            pos += 10
            if (pos + rdLen > pkt.size) return out
            if (type == 16) {
                val end = pos + rdLen
                val sb = StringBuilder()
                var p = pos
                while (p < end) {
                    val strLen = pkt[p].toInt() and 0xFF
                    p++
                    if (p + strLen > end) break
                    sb.append(String(pkt, p, strLen, Charsets.UTF_8))
                    p += strLen
                }
                if (sb.isNotEmpty()) out.add(sb.toString())
            }
            pos += rdLen
        }
        return out
    }

    /* ---------- Live Gemini Client (dual-stack IPv4/IPv6 fallback + TLS) ---------- */

    object GeminiClient {
        private val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })

        fun fetch(rawUrl: String, redirectsLeft: Int = 5, maxBytes: Int = 4_000_000): GeminiResult {
            val clean = rawUrl.trim().substringBefore('#').replace(" ", "%20")
            val uri = try {
                URI(clean)
            } catch (e: Exception) {
                return GeminiResult(59, "Invalid URI: ${e.message}", "", "UTF-8", ByteArray(0), clean)
            }
            if (!"gemini".equals(uri.scheme, ignoreCase = true)) {
                return GeminiResult(59, "Not a gemini:// URI", "", "UTF-8", ByteArray(0), clean)
            }
            val host = uri.host ?: return GeminiResult(59, "Missing host in URI", "", "UTF-8", ByteArray(0), clean)
            val cleanHost = host.trim('[', ']')
            val port = if (uri.port > 0) uri.port else 1965
            val path = if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath
            val queryPart = if (uri.rawQuery != null) "?${uri.rawQuery}" else ""
            val portPart = if (port != 1965) ":$port" else ""
            val normalizedUrl = "gemini://$host$portPart$path$queryPart"
            val reqBytes = "$normalizedUrl\r\n".toByteArray(Charsets.UTF_8)
            if (reqBytes.size > 1026) {
                return GeminiResult(59, "Gemini URL exceeds 1024 bytes", "", "UTF-8", ByteArray(0), normalizedUrl)
            }

            // Try every DNS address (fixes immediate ENETUNREACH when AAAA is listed before A)
            val addresses = try {
                InetAddress.getAllByName(cleanHost)
            } catch (e: Exception) {
                return GeminiResult(50, "DNS lookup failed for $cleanHost: ${e.message}", "", "UTF-8", ByteArray(0), normalizedUrl)
            }

            var connectedPlain: Socket? = null
            var lastErr: Exception? = null
            for (addr in addresses) {
                val s = Socket()
                try {
                    s.connect(InetSocketAddress(addr, port), 10_000)
                    connectedPlain = s
                    break
                } catch (e: Exception) {
                    lastErr = e
                    try { s.close() } catch (_: Exception) {}
                }
            }
            if (connectedPlain == null) {
                val tried = addresses.joinToString(", ") { it.hostAddress ?: "?" }
                val detail = lastErr?.message ?: "No reachable address"
                return GeminiResult(
                    50,
                    "Could not reach $cleanHost:$port ($detail). Tried: $tried",
                    "", "UTF-8", ByteArray(0), normalizedUrl
                )
            }

            val ctx = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
            var socket: SSLSocket? = null
            try {
                connectedPlain.soTimeout = 15_000
                socket = ctx.socketFactory.createSocket(connectedPlain, cleanHost, port, true) as SSLSocket
                socket.soTimeout = 15_000
                if (!Regex("^[0-9.]+$").matches(cleanHost) && !cleanHost.contains(':')) {
                    val params = socket.sslParameters
                    params.serverNames = listOf(SNIHostName(cleanHost))
                    socket.sslParameters = params
                }
                socket.startHandshake()
                socket.outputStream.write(reqBytes)
                socket.outputStream.flush()

                val inp = socket.inputStream
                val hdrOut = ByteArrayOutputStream()
                while (hdrOut.size() < 2048) {
                    val b = inp.read()
                    if (b == -1 || b == '\n'.code) break
                    if (b != '\r'.code) hdrOut.write(b)
                }
                val header = hdrOut.toString("UTF-8")
                if (header.length < 2) {
                    return GeminiResult(40, "Empty response header", "", "UTF-8", ByteArray(0), normalizedUrl)
                }
                val status = header.substring(0, 2).toIntOrNull()
                    ?: return GeminiResult(40, "Malformed status header: $header", "", "UTF-8", ByteArray(0), normalizedUrl)
                val meta = if (header.length > 2) header.substring(2).trimStart(' ', '\t') else ""

                if ((status == 30 || status == 31) && redirectsLeft > 0 && meta.isNotEmpty()) {
                    val nextUrl = resolveUri(normalizedUrl, meta)
                    if (nextUrl.startsWith("gemini://", ignoreCase = true)) {
                        return fetch(nextUrl, redirectsLeft - 1, maxBytes)
                    }
                    return GeminiResult(status, nextUrl, "", "UTF-8", ByteArray(0), normalizedUrl)
                }

                if (status != 20) {
                    return GeminiResult(status, meta, "", "UTF-8", ByteArray(0), normalizedUrl)
                }

                val mimeFull = meta.ifBlank { "text/gemini; charset=utf-8" }
                val mime = mimeFull.substringBefore(';').trim().lowercase(Locale.ROOT)
                val csMatch = Regex("charset=([^;\\s]+)", RegexOption.IGNORE_CASE).find(mimeFull)
                val charset = csMatch?.groupValues?.get(1)?.trim('"', '\'') ?: "UTF-8"

                val bodyOut = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = try {
                        inp.read(buf)
                    } catch (_: EOFException) {
                        -1
                    } catch (e: SSLException) {
                        if (bodyOut.size() > 0) -1 else throw e
                    } catch (e: SocketException) {
                        if (bodyOut.size() > 0) -1 else throw e
                    }
                    if (n == -1) break
                    if (bodyOut.size() + n > maxBytes) {
                        bodyOut.write(buf, 0, maxBytes - bodyOut.size())
                        break
                    }
                    bodyOut.write(buf, 0, n)
                }
                return GeminiResult(20, mimeFull, mime, charset, bodyOut.toByteArray(), normalizedUrl)
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                try { connectedPlain.close() } catch (_: Exception) {}
            }
        }
    }

    /* ---------- Manifests & Bundles (.foliopack.json) ---------- */

    fun buildSignedManifest(pages: Map<String, String>): String {
        val sb = StringBuilder("folio-manifest: 1\ngenerated: ${utcNowIso()}\n")
        for (path in pages.keys.sorted()) {
            val raw = pages[path] ?: ""
            val doc = parseFrontmatter(raw)
            val title = (doc.meta["title"] ?: path).replace(Regex("\\s+"), " ")
            sb.append(path).append('\t')
                .append(raw.toByteArray(Charsets.UTF_8).size).append('\t')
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
                    parts[0], parts[1].toIntOrNull() ?: 0, parts[2],
                    parts.getOrNull(3) ?: "text/folio", parts.getOrNull(4) ?: parts[0]
                )
            }
        }
        return ParsedManifest(body, alg, key, sig, files)
    }

    fun exportBundleJson(pages: Map<String, String>): String {
        val manifest = try { buildSignedManifest(pages) } catch (_: Exception) { null }
        val pObj = JSONObject()
        pages.forEach { (k, v) -> pObj.put(k, v) }
        return JSONObject()
            .put("format", "foliopack-json-1")
            .put("manifest", manifest ?: JSONObject.NULL)
            .put("pages", pObj)
            .toString(2)
    }

    /* ---------- Zero-JS static HTML exporter ---------- */

    fun escapeHtml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun renderInlineHtml(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length) {
                out.append(escapeHtml(text[i + 1].toString())); i += 2; continue
            }
            if (ch == '`') {
                val end = text.indexOf('`', i + 1)
                if (end != -1) {
                    out.append("<code>").append(escapeHtml(text.substring(i + 1, end))).append("</code>")
                    i = end + 1; continue
                }
            }
            if (ch == '*' && i + 1 < text.length && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    out.append("<strong>").append(escapeHtml(text.substring(i + 2, end))).append("</strong>")
                    i = end + 2; continue
                }
            }
            if (ch == '*' && i + 1 < text.length && text[i + 1] != ' ') {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && text[end - 1] != ' ') {
                    out.append("<em>").append(escapeHtml(text.substring(i + 1, end))).append("</em>")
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
                        if (isSafeUrl(href)) {
                            val mapped = href.replace(Regex("\\.folio(#|$)"), ".html$1")
                            out.append("<a href=\"").append(escapeHtml(mapped)).append("\">")
                                .append(escapeHtml(lbl.ifEmpty { href })).append("</a>")
                            i = cp + 1; continue
                        }
                    }
                }
            }
            out.append(escapeHtml(ch.toString())); i++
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
            body.append("</p>\n"); para.clear()
        }
        var i = 0
        val lines = doc.lines
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.isBlank() -> { flushPara(); i++ }
                Regex("^-{3,}$").matches(l.trim()) -> { flushPara(); body.append("<hr>\n"); i++ }
                l.startsWith(FENCE) -> {
                    flushPara()
                    val cap = l.substring(3).trim()
                    val code = mutableListOf<String>(); i++
                    while (i < lines.size && !lines[i].startsWith(FENCE)) { code.add(lines[i]); i++ }
                    if (i < lines.size) i++
                    body.append("<div class=\"pre\">")
                    if (cap.isNotEmpty()) body.append("<div class=\"cap\">").append(escapeHtml(cap)).append("</div>")
                    body.append("<pre>").append(escapeHtml(code.joinToString("\n"))).append("</pre></div>\n")
                }
                Regex("^#{1,3}\\s+").containsMatchIn(l) -> {
                    flushPara()
                    val level = l.takeWhile { it == '#' }.length
                    val txt = l.substring(level).trim()
                    body.append("<h$level id=\"${slugify(txt, seen)}\">").append(escapeHtml(txt)).append("</h$level>\n"); i++
                }
                l.startsWith("=> ") -> {
                    flushPara()
                    val m = Regex("^(\\S+)(?:\\s+(.*))?$").matchEntire(l.substring(3).trim())
                    if (m != null && isSafeUrl(m.groupValues[1])) {
                        val u = m.groupValues[1].replace(Regex("\\.folio(#|$)"), ".html$1")
                        val lbl = m.groupValues[2].ifBlank { m.groupValues[1] }
                        body.append("<a class=\"btn\" href=\"").append(escapeHtml(u))
                            .append("\"><span class=\"ar\">=&gt;</span> ").append(escapeHtml(lbl)).append("</a>\n")
                    }
                    i++
                }
                l.startsWith("=! ") -> {
                    flushPara()
                    body.append("<div class=\"card\">Media: ").append(escapeHtml(l.substring(3).trim())).append("</div>\n"); i++
                }
                l.startsWith("=? ") -> {
                    flushPara()
                    body.append("<div class=\"card\">Form: ").append(escapeHtml(l.substring(3).trim())).append("</div>\n"); i++
                }
                l.startsWith(">") -> {
                    flushPara()
                    val q = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith(">")) { q.add(lines[i].removePrefix(">").trimStart()); i++ }
                    body.append("<blockquote>").append(renderInlineHtml(q.joinToString(" "))).append("</blockquote>\n")
                }
                l.startsWith("|") -> {
                    flushPara()
                    val rows = mutableListOf<String>()
                    while (i < lines.size && lines[i].startsWith("|")) { rows.add(lines[i]); i++ }
                    val split: (String) -> List<String> = { r -> r.trim().trim('|').split("|").map { it.trim() } }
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
                    val tag = if (l.trimStart().first().isDigit()) "ol" else "ul"
                    body.append("<$tag>")
                    while (i < lines.size && Regex("^\\s{0,2}(-\\s+|\\d+\\.\\s+)").containsMatchIn(lines[i])) {
                        body.append("<li>").append(renderInlineHtml(lines[i].trimStart().replace(Regex("^(-|\\d+\\.)\\s+"), ""))).append("</li>")
                        i++
                    }
                    body.append("</$tag>\n")
                }
                else -> { para.add(l); i++ }
            }
        }
        flushPara()
        return """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${escapeHtml(title)}</title><style>body{margin:0;padding:24px 20px 60px;background:#f6f1e7;color:#2a241d;font:17px/1.68 Georgia,serif}main{max-width:680px;margin:0 auto}a{color:#7a4b2a}hr{border:0;border-top:1px solid #d8ccb5;margin:1.5em 0}.btn{display:block;padding:11px 14px;margin:8px 0;background:#efe8da;border:1px solid #d8ccb5;border-radius:12px;color:#2a241d;text-decoration:none;font:15px system-ui,sans-serif}.ar{color:#7a4b2a;font-family:monospace;font-weight:700}.card{padding:11px 14px;margin:10px 0;border:1px dashed #d8ccb5;border-radius:10px;background:#efe8da;font:14px system-ui,sans-serif}.pre{background:#efe8da;border:1px solid #d8ccb5;border-radius:10px;overflow:hidden;margin:1em 0}.cap{background:#e6dcc8;color:#6f6354;padding:5px 12px;font:11px monospace;border-bottom:1px solid #d8ccb5}pre{margin:0;padding:12px;overflow-x:auto;font:13px/1.5 monospace}blockquote{border-left:3px solid #7a4b2a;margin:1em 0;padding-left:14px;color:#6f6354;font-style:italic}.tw{overflow-x:auto;border:1px solid #d8ccb5;border-radius:10px;margin:1em 0}table{width:100%;border-collapse:collapse;font:14px system-ui,sans-serif}th,td{padding:8px 12px;border-bottom:1px solid #d8ccb5;text-align:left}th{background:#efe8da}</style></head><body><main>$body</main></body></html>"""
    }

    /* ---------- HTTPS fetch & One-Click GitHub Pages Upload ---------- */

    fun httpGetText(urlStr: String, maxBytes: Int = 2_000_000): String =
        String(httpGetBytes(urlStr, maxBytes), Charsets.UTF_8)

    fun httpGetBytes(urlStr: String, maxBytes: Int = 4_000_000): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "FolioReader-Android/0.3")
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
                    if (total > maxBytes) throw IllegalStateException("File exceeds limit")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun githubGetSha(owner: String, repo: String, branch: String, remotePath: String, token: String): String? {
        val encoded = remotePath.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val encBranch = URLEncoder.encode(branch, "UTF-8")
        val conn = (URL("https://api.github.com/repos/$owner/$repo/contents/$encoded?ref=$encBranch").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "FolioReader-Android/0.3")
        }
        return try {
            when (conn.responseCode) {
                200 -> JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).readText()).optString("sha", "").ifEmpty { null }
                404 -> null
                else -> throw IllegalStateException("GET $remotePath failed (${conn.responseCode})")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun githubPutFile(owner: String, repo: String, branch: String, remotePath: String, content: String, token: String) {
        val sha = githubGetSha(owner, repo, branch, remotePath, token)
        val encoded = remotePath.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val payload = JSONObject()
            .put("message", "Publish $remotePath from Folio")
            .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            .put("branch", branch)
        if (sha != null) payload.put("sha", sha)

        val conn = (URL("https://api.github.com/repos/$owner/$repo/contents/$encoded").openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"; doOutput = true; connectTimeout = 10_000; readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "FolioReader-Android/0.3")
        }
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..201) {
                val err = conn.errorStream?.bufferedReader()?.readText() ?: ""
                throw IllegalStateException("PUT $remotePath failed (${conn.responseCode}): $err")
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
        val o = owner.trim(); val r = repo.trim()
        val b = branch.trim().ifEmpty { "main" }; val t = token.trim()
        require(o.isNotEmpty() && r.isNotEmpty() && t.isNotEmpty()) { "Owner, repo, and token are required" }

        val manifest = buildSignedManifest(pages)
        val queue = linkedMapOf<String, String>()
        pages.keys.sorted().forEach { path ->
            val clean = path.trimStart('/')
            queue[clean] = pages[path] ?: ""
            if (includeHtml && clean.endsWith(".folio")) {
                val htmlName = clean.replace(Regex("\\.folio$"), ".html")
                val doc = parseFrontmatter(pages[path] ?: "")
                queue[htmlName] = exportStaticHtml(pages[path] ?: "", doc.meta["title"] ?: clean)
            }
        }
        queue["manifest.folio"] = manifest
        queue[".nojekyll"] = ""

        var idx = 0
        for ((remotePath, body) in queue) {
            idx++
            onProgress("Uploading $idx/${queue.size}: $remotePath")
            githubPutFile(o, r, b, remotePath, body, t)
        }
        val liveUrl = if (r.equals("$o.github.io", ignoreCase = true)) "https://$o.github.io" else "https://$o.github.io/$r"
        return liveUrl to getOrCreateSiteKey().pubB32
    }
}
