// GX6 Share — pure core logic (no Android imports, JVM-testable).
// Discovery messages, PIN sessions, filename safety, transfer history
// encoding and hashing helpers.
// Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
package com.geniusx6.gx6share

import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

object ShareConst {
    const val HTTP_PORT = 49316
    const val UDP_PORT = 49317
    const val PROTOCOL = "GX6SHARE1"
    const val SESSION_MINUTES = 30L
}

data class DiscoveredDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val lastSeenMs: Long
)

object DiscoveryMsg {
    // GX6SHARE1|PRESENCE|deviceId|urlencodedName|httpPort
    // GX6SHARE1|QUERY|deviceId|urlencodedName|httpPort
    fun encode(kind: String, id: String, name: String, port: Int): ByteArray =
        "${ShareConst.PROTOCOL}|$kind|$id|${enc(name)}|$port".toByteArray(Charsets.UTF_8)

    fun parse(data: ByteArray, length: Int, fromHost: String, nowMs: Long): Pair<String, DiscoveredDevice>? {
        val text = String(data, 0, length.coerceIn(0, data.size), Charsets.UTF_8).trim()
        val parts = text.split("|")
        if (parts.size != 5 || parts[0] != ShareConst.PROTOCOL) return null
        val kind = parts[1]
        if (kind != "PRESENCE" && kind != "QUERY") return null
        val port = parts[4].toIntOrNull() ?: return null
        if (port !in 1..65535 || parts[2].isBlank()) return null
        val name = dec(parts[3]).ifBlank { "GX6 Share device" }.take(60)
        return kind to DiscoveredDevice(parts[2].take(64), name, fromHost, port, nowMs)
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }
}

/** PIN + web session tokens. PIN is shown on the receiving phone;
 *  a correct PIN mints a random session token that expires. */
class PinSessions(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom()
) {
    @Volatile var pin: String = newPin()
        private set
    private val sessions = HashMap<String, Long>() // token -> expiry
    private var failedAttempts = 0
    private var lockedUntilMs = 0L

    fun newPin(): String = (100000 + random.nextInt(900000)).toString()

    @Synchronized
    fun regeneratePin(): String {
        pin = newPin()
        sessions.clear()
        failedAttempts = 0
        lockedUntilMs = 0
        return pin
    }

    /** Returns a session token on correct PIN, null otherwise.
     *  Five wrong tries lock pairing for 60 seconds. */
    @Synchronized
    fun tryPin(candidate: String?): String? {
        val now = nowMs()
        if (now < lockedUntilMs) return null
        if (candidate == null || !constantTimeEquals(candidate.trim(), pin)) {
            failedAttempts++
            if (failedAttempts >= 5) {
                lockedUntilMs = now + 60_000
                failedAttempts = 0
            }
            return null
        }
        failedAttempts = 0
        val bytes = ByteArray(24).also { random.nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        sessions[token] = now + ShareConst.SESSION_MINUTES * 60_000
        return token
    }

    fun pinOk(candidate: String?): Boolean =
        candidate != null && constantTimeEquals(candidate.trim(), pin)

    @Synchronized
    fun sessionValid(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        val expiry = sessions[token] ?: return false
        if (nowMs() > expiry) {
            sessions.remove(token)
            return false
        }
        return true
    }

    @Synchronized
    fun prune() {
        val now = nowMs()
        sessions.entries.removeAll { it.value < now }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}

object FileNames {
    /** Make a sender-supplied filename safe: no paths, no traversal,
     *  no control characters, bounded length, never blank/hidden. */
    fun sanitize(raw: String?): String {
        var name = (raw ?: "").replace('\\', '/').substringAfterLast('/').trim()
        name = name.filter { it.code >= 32 && it !in "<>:\"|?*" }
        name = name.trim('.', ' ')
        if (name.isBlank()) name = "shared-file"
        if (name.length > 180) {
            val dot = name.lastIndexOf('.')
            name = if (dot in 1..170) name.substring(0, 170) + name.substring(dot).take(10)
                   else name.substring(0, 180)
        }
        return name
    }

    /** "photo.jpg" -> "photo (1).jpg" when taken. */
    fun unique(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (exists("$base ($i)$ext")) i++
        return "$base ($i)$ext"
    }

    fun mimeFor(name: String, fallback: String? = null): String {
        if (!fallback.isNullOrBlank() && fallback != "application/octet-stream") return fallback
        return when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"
            "webp" -> "image/webp"; "heic" -> "image/heic"; "heif" -> "image/heif"
            "mp4", "m4v" -> "video/mp4"; "mov" -> "video/quicktime"; "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "wav" -> "audio/wav"; "flac" -> "audio/flac"
            "pdf" -> "application/pdf"; "txt" -> "text/plain"; "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            else -> fallback ?: "application/octet-stream"
        }
    }
}

object Hashing {
    fun sha256Hex(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(file: File): String = file.inputStream().use { sha256Hex(it) }
}

data class HistoryEntry(
    val timeMs: Long,
    val direction: String, // "in" or "out"
    val device: String,
    val name: String,
    val sizeBytes: Long,
    val ok: Boolean
)

object HistoryCodec {
    // One entry per line, tab-separated, fields URL-encoded.
    fun encode(entries: List<HistoryEntry>): String = entries.joinToString("\n") { e ->
        listOf(e.timeMs.toString(), e.direction, DiscoveryMsg.enc(e.device),
            DiscoveryMsg.enc(e.name), e.sizeBytes.toString(), if (e.ok) "1" else "0")
            .joinToString("\t")
    }

    fun decode(text: String): List<HistoryEntry> = text.lines().mapNotNull { line ->
        val p = line.split("\t")
        if (p.size != 6) return@mapNotNull null
        HistoryEntry(
            p[0].toLongOrNull() ?: return@mapNotNull null,
            p[1], DiscoveryMsg.dec(p[2]), DiscoveryMsg.dec(p[3]),
            p[4].toLongOrNull() ?: 0L, p[5] == "1"
        )
    }
}

fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}

fun htmlEscape(s: String): String = s
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&#39;")
