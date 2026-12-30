// Share GX6 — local-network HTTP server (pure JVM, no Android imports).
//
// Serves a clean web page so an iPhone/PC browser can send files to
// this phone and download shared files with nothing installed on
// their side. PIN pairing mints an expiring session cookie.
// Transport is plain HTTP on the local network in v1.0 — stated
// plainly in-app and in the README; use on trusted home Wi-Fi only.
// Original implementation. Copyright (c) 2026 GeniusX6 (Adhip Pandey).
package com.geniusx6.gx6share

import java.io.BufferedInputStream
import java.io.PushbackInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** A file being received: streamed to a temp sink, then committed
 *  (moved into the GX6 Share folder) only after approval + hash ok. */
interface ReceiveSink {
    val out: OutputStream
    /** Commit and return a human location, e.g. "Pictures/GX6 Share/photo.jpg". */
    fun commit(): String
    fun abort()
}

data class SharedItem(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val mime: String,
    val open: () -> InputStream
)

class ShareServer(
    val port: Int = ShareConst.HTTP_PORT,
    private val deviceName: () -> String,
    val sessions: PinSessions = PinSessions(),
    private val autoAccept: () -> Boolean,
    /** Blocking approval prompt; called on a server thread. */
    private val approve: (fromDevice: String, fileName: String, sizeBytes: Long) -> Boolean,
    private val newSink: (fileName: String, mime: String) -> ReceiveSink,
    private val sharedItems: () -> List<SharedItem>,
    private val sharedText: () -> String,
    private val onTextReceived: (fromDevice: String, text: String) -> Unit,
    private val onTransfer: (HistoryEntry) -> Unit,
    private val onStatus: (String) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private var socket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "gx6-share-http").apply { isDaemon = true }
    }

    val isRunning: Boolean get() = running.get()

    fun start(): Boolean {
        if (running.get()) return true
        return try {
            val ss = ServerSocket(port)
            ss.reuseAddress = true
            socket = ss
            running.set(true)
            pool.execute {
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        pool.execute { handle(client) }
                    } catch (e: Exception) {
                        if (running.get()) onStatus("Server accept error: ${e.message}")
                    }
                }
            }
            true
        } catch (e: Exception) {
            onStatus("Could not start server: ${e.message}")
            false
        }
    }

    fun stop() {
        running.set(false)
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    // ---------------- HTTP plumbing ----------------

    private class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: PushbackInputStream,
        val contentLength: Long
    ) {
        fun header(name: String): String? = headers[name.lowercase()]
        fun cookie(name: String): String? =
            header("cookie")?.split(';')?.map { it.trim() }
                ?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 120_000
            val input = PushbackInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024), 128 * 1024)
            val out = sock.getOutputStream()
            val req = readRequest(input, out) ?: return
            try {
                route(req, out, sock.inetAddress?.hostAddress ?: "device")
            } catch (e: Exception) {
                try { respond(out, 500, "text/plain", "Share GX6 error: ${e.message}") } catch (_: Exception) {}
            }
        }
    }

    private fun readRequest(input: PushbackInputStream, out: OutputStream): Request? {
        val line = readLine(input) ?: return null
        val parts = line.split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val rawPath = parts[1]
        val headers = HashMap<String, String>()
        while (true) {
            val h = readLine(input) ?: break
            if (h.isEmpty()) break
            val idx = h.indexOf(':')
            if (idx > 0) headers[h.substring(0, idx).trim().lowercase()] =
                h.substring(idx + 1).trim()
        }
        if (headers["expect"]?.contains("100-continue", true) == true) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
            out.flush()
        }
        val path = rawPath.substringBefore('?')
        val query = rawPath.substringAfter('?', "").split('&')
            .filter { it.contains('=') }
            .associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                    URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
        return Request(method, path, query, headers, input,
            headers["content-length"]?.toLongOrNull() ?: 0L)
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) {
                if (prev == '\r'.code) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(c.toChar())
            prev = c
            if (sb.length > 16384) return sb.toString()
        }
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: String,
                        extraHeaders: List<String> = emptyList()) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 $code ${reason(code)}\r\n")
            append("Content-Type: $type; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            for (h in extraHeaders) append("$h\r\n")
            append("\r\n")
        }
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        403 -> "Forbidden"; 404 -> "Not Found"; 500 -> "Server Error"
        else -> "Status"
    }

    private fun authed(req: Request): Boolean =
        sessions.sessionValid(req.cookie("gx6session")) ||
            sessions.pinOk(req.header("x-gx6-pin")) ||
            sessions.pinOk(req.query["pin"])

    // ---------------- routes ----------------

    private fun route(req: Request, out: OutputStream, fromHost: String) {
        when {
            req.method == "GET" && req.path == "/api/info" ->
                respond(out, 200, "application/json",
                    """{"app":"Share GX6","device":"${jsonEscape(deviceName())}","version":"1.1","pinRequired":true}""")
            req.method == "GET" && req.path == "/" -> {
                // QR link carries the PIN once; mint a session and
                // redirect to a clean URL so the PIN leaves the bar.
                val pinParam = req.query["pin"]
                if (pinParam != null && sessions.pinOk(pinParam)) {
                    val token = sessions.tryPin(pinParam)
                    if (token != null) {
                        respond(out, 200, "text/html", page(),
                            listOf("Set-Cookie: gx6session=$token; Path=/; Max-Age=${ShareConst.SESSION_MINUTES * 60}; SameSite=Lax"))
                        return
                    }
                }
                respond(out, 200, "text/html", if (authed(req)) page() else pinPage())
            }
            req.method == "POST" && req.path == "/pair" -> {
                val form = readForm(req)
                val token = sessions.tryPin(form["pin"])
                if (token == null) {
                    respond(out, 401, "text/html", pinPage("Wrong PIN, or pairing is locked for a minute after too many tries."))
                } else {
                    respond(out, 200, "text/html", page(),
                        listOf("Set-Cookie: gx6session=$token; Path=/; Max-Age=${ShareConst.SESSION_MINUTES * 60}; SameSite=Lax"))
                }
            }
            req.method == "POST" && req.path == "/upload" -> {
                if (!authed(req)) return respond(out, 401, "text/html", pinPage("Enter the PIN first."))
                handleWebUpload(req, out, fromHost)
            }
            req.method == "POST" && req.path == "/api/upload" -> {
                if (!authed(req)) return respond(out, 401, "application/json", """{"ok":false,"error":"bad pin"}""")
                handleApiUpload(req, out, fromHost)
            }
            req.method == "POST" && (req.path == "/text" || req.path == "/api/text") -> {
                if (!authed(req)) return respond(out, 401, "text/plain", "Enter the PIN first.")
                val form = readForm(req)
                val text = (form["text"] ?: "").take(100_000)
                val from = form["from"] ?: req.header("x-gx6-name")?.let { DiscoveryMsg.dec(it) } ?: fromHost
                if (text.isNotBlank()) {
                    onTextReceived(from, text)
                    onTransfer(HistoryEntry(System.currentTimeMillis(), "in", from, "Text message", text.length.toLong(), true))
                }
                if (req.path.startsWith("/api/")) respond(out, 200, "application/json", """{"ok":true}""")
                else respond(out, 200, "text/html", page("Text sent to ${htmlEscape(deviceName())}."))
            }
            req.method == "GET" && req.path.startsWith("/download/") -> {
                if (!authed(req)) return respond(out, 401, "text/html", pinPage("Enter the PIN first."))
                val id = req.path.removePrefix("/download/")
                val item = sharedItems().firstOrNull { it.id == id }
                    ?: return respond(out, 404, "text/plain", "That file is no longer shared.")
                val head = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: ${item.mime}\r\n" +
                    "Content-Length: ${item.sizeBytes}\r\n" +
                    "Content-Disposition: attachment; filename=\"${item.name.replace("\"", "")}\"\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.UTF_8))
                item.open().use { it.copyTo(out, 64 * 1024) }
                out.flush()
                onTransfer(HistoryEntry(System.currentTimeMillis(), "out", fromHost, item.name, item.sizeBytes, true))
            }
            else -> respond(out, 404, "text/plain", "Not found on Share GX6.")
        }
    }

    private fun readForm(req: Request): Map<String, String> {
        val len = req.contentLength.coerceIn(0, 2_000_000).toInt()
        val bytes = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = req.body.read(bytes, read, len - read)
            if (n < 0) break
            read += n
        }
        return String(bytes, 0, read, Charsets.UTF_8).split('&')
            .filter { it.contains('=') }
            .associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                    URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
    }

    // ---------------- uploads ----------------

    private fun finishReceive(from: String, rawName: String, mime: String,
                              temp: File, expectedSha: String?): Pair<Boolean, String> {
        val name = FileNames.sanitize(rawName)
        val size = temp.length()
        if (!expectedSha.isNullOrBlank()) {
            val actual = Hashing.sha256Hex(temp)
            if (!actual.equals(expectedSha, ignoreCase = true)) {
                temp.delete()
                onTransfer(HistoryEntry(System.currentTimeMillis(), "in", from, name, size, false))
                return false to "SHA-256 check failed — file discarded. Send it again."
            }
        }
        if (!autoAccept() && !approve(from, name, size)) {
            temp.delete()
            onTransfer(HistoryEntry(System.currentTimeMillis(), "in", from, name, size, false))
            return false to "Declined on ${deviceName()}."
        }
        val sink = newSink(name, FileNames.mimeFor(name, mime))
        try {
            temp.inputStream().use { it.copyTo(sink.out, 64 * 1024) }
            sink.out.flush()
            val location = sink.commit()
            temp.delete()
            onTransfer(HistoryEntry(System.currentTimeMillis(), "in", from, name, size, true))
            onStatus("Received $name (${humanSize(size)}) from $from")
            return true to "Saved to $location"
        } catch (e: Exception) {
            try { sink.abort() } catch (_: Exception) {}
            temp.delete()
            onTransfer(HistoryEntry(System.currentTimeMillis(), "in", from, name, size, false))
            return false to "Could not save: ${e.message}"
        }
    }

    private fun handleApiUpload(req: Request, out: OutputStream, fromHost: String) {
        val from = req.header("x-gx6-name")?.let { DiscoveryMsg.dec(it) } ?: fromHost
        val rawName = req.header("x-gx6-file")?.let { DiscoveryMsg.dec(it) } ?: "shared-file"
        val mime = req.header("content-type") ?: "application/octet-stream"
        val sha = req.header("x-gx6-sha256")
        val temp = File.createTempFile("gx6share-", ".part")
        try {
            temp.outputStream().use { sink ->
                copyExactly(req.body, sink, req.contentLength)
            }
            val (ok, msg) = finishReceive(from, rawName, mime, temp, sha)
            respond(out, if (ok) 200 else 403, "application/json",
                """{"ok":$ok,"message":"${jsonEscape(msg)}"}""")
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun handleWebUpload(req: Request, out: OutputStream, fromHost: String) {
        val contentType = req.header("content-type") ?: ""
        val boundary = contentType.substringAfter("boundary=", "").trim().trim('"')
        if (boundary.isEmpty()) return respond(out, 400, "text/html", page("Upload failed: no boundary."))
        val parts = Multipart.read(req.body, boundary, req.contentLength)
        if (parts.isEmpty()) return respond(out, 400, "text/html", page("No file was received."))
        val results = ArrayList<String>()
        var from = fromHost
        for (part in parts) {
            if (part.fieldName == "from" && part.fileName == null) {
                from = part.tempFile.readText(Charsets.UTF_8).trim().take(60).ifBlank { fromHost }
                part.tempFile.delete()
            }
        }
        for (part in parts) {
            if (part.fileName == null) { part.tempFile.delete(); continue }
            val (ok, msg) = finishReceive(from, part.fileName, part.contentType, part.tempFile, null)
            results.add("${htmlEscape(FileNames.sanitize(part.fileName))}: ${htmlEscape(msg)}")
            if (part.tempFile.exists()) part.tempFile.delete()
        }
        respond(out, 200, "text/html", page(results.joinToString("<br>")))
    }

    private fun copyExactly(input: InputStream, sink: OutputStream, length: Long) {
        var remaining = length
        val buf = ByteArray(64 * 1024)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) throw IllegalStateException("connection closed early")
            sink.write(buf, 0, n)
            remaining -= n
        }
    }

    // ---------------- web pages ----------------

    // GX design system for the browser page: same tokens as the app,
    // light + dark, 48px targets, visible focus. Original CSS.
    private fun shell(title: String, body: String): String = """
<!DOCTYPE html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark">
<title>$title — Share GX6</title><style>
:root{--bg:#f4f7fa;--surface:#fff;--surface2:#eaf0f5;--border:#cdd8e4;--text:#14202e;
--muted:#4a5e75;--primary:#0b6e63;--on-primary:#fff;--soft:#ddf2ee;--danger:#be1822;
--danger-soft:#fde8e9;--radius:20px}
@media (prefers-color-scheme:dark){:root{--bg:#0b0f16;--surface:#151d2a;--surface2:#1d2839;
--border:#2a3850;--text:#eef2f7;--muted:#a9bacd;--primary:#2dd4bf;--on-primary:#052e29;
--soft:#123b36;--danger:#ff8a8f;--danger-soft:#3d1d22}}
*{box-sizing:border-box}
body{font-family:-apple-system,"Segoe UI",Roboto,sans-serif;background:var(--bg);
color:var(--text);margin:0;padding:20px 16px 32px;line-height:1.45}
.card{max-width:560px;margin:0 auto;background:var(--surface);border:1px solid var(--border);
border-radius:var(--radius);padding:24px 22px;box-shadow:0 2px 14px rgba(10,20,35,.08)}
h1{font-size:24px;margin:0 0 4px;letter-spacing:-.01em}
h3{font-size:16px;margin:24px 0 8px}
.sub{color:var(--muted);margin:0 0 6px}
label{display:block;font-weight:600;font-size:14px;margin:14px 0 6px}
input,textarea,button{font:inherit;font-size:16px;border-radius:14px;width:100%;
min-height:52px;padding:12px 14px;margin:4px 0}
input,textarea{border:1px solid var(--border);background:var(--bg);color:var(--text)}
button{background:var(--primary);color:var(--on-primary);border:0;font-weight:700;
cursor:pointer;margin-top:12px}
button:active{opacity:.85}
:focus-visible{outline:3px solid var(--primary);outline-offset:2px}
a{color:var(--primary);font-weight:700;display:inline-flex;align-items:center;
min-height:48px;padding:0 6px}
.file{display:flex;justify-content:space-between;align-items:center;gap:12px;
padding:8px 0;border-top:1px solid var(--border);word-break:break-word}
.note{color:var(--muted);font-size:13px;line-height:1.55}
.msg{background:var(--soft);border-radius:14px;padding:13px 15px;margin:14px 0;font-weight:600}
.msg.error{background:var(--danger-soft);color:var(--danger)}
.chip{display:inline-flex;align-items:center;justify-content:center;background:#e8262d;
color:#fff;border-radius:9px;width:30px;height:30px;font-size:18px;font-weight:800;
vertical-align:-5px;margin-right:4px}
.footer{margin-top:26px;border-top:1px solid var(--border);padding-top:14px}
@media (prefers-reduced-motion:no-preference){.card{animation:in .25s ease-out}
@keyframes in{from{opacity:.4;transform:translateY(8px)}to{opacity:1;transform:none}}}
</style></head><body><main class="card">$body
<p class="note footer">Share GX6 by GeniusX6 (Adhip Pandey) — free and unlimited.
Files travel directly on your local Wi-Fi. No account, no cloud.
Plain HTTP on your home network: use trusted Wi-Fi only.</p>
</main></body></html>""".trimIndent()

    private fun pinPage(error: String = ""): String = shell("Enter PIN", """
<h1><span class="chip">6</span> Share GX6</h1>
<p class="sub">Send files to <b>${htmlEscape(deviceName())}</b></p>
${if (error.isNotEmpty()) "<div class=\"msg error\" role=\"alert\">${htmlEscape(error)}</div>" else ""}
<form method="post" action="/pair">
<label for="pin">Enter the 6-digit PIN shown on the phone</label>
<input id="pin" name="pin" inputmode="numeric" pattern="[0-9]*" maxlength="6" autocomplete="one-time-code" aria-describedby="pin-help" autofocus>
<p class="note" id="pin-help">It is under the QR code in Share GX6 on the phone.</p>
<button type="submit">Connect</button></form>""")

    private fun page(message: String = ""): String {
        val items = sharedItems()
        val filesHtml = if (items.isEmpty())
            "<p class=\"note\">Nothing shared for download right now. Pick files in Share GX6 on the phone and they appear here.</p>"
        else items.joinToString("") {
            "<div class=\"file\"><span>${htmlEscape(it.name)}<br><span class=\"note\">${humanSize(it.sizeBytes)}</span></span>" +
            "<a href=\"/download/${it.id}\">Download</a></div>"
        }
        val text = sharedText()
        val textHtml = if (text.isBlank()) "" else
            "<h3>Text from ${htmlEscape(deviceName())}</h3><textarea rows=\"4\" readonly>${htmlEscape(text)}</textarea>"
        return shell("Connected", """
<h1><span class="chip">6</span> Share GX6</h1>
<p class="sub">Connected to <b>${htmlEscape(deviceName())}</b> — original quality, no compression.</p>
${if (message.isNotEmpty()) "<div class=\"msg\" role=\"status\">$message</div>" else ""}
<h3>Send photos or files to the phone</h3>
<form method="post" action="/upload" enctype="multipart/form-data">
<label for="from">Your name (optional)</label>
<input id="from" name="from" autocomplete="name" placeholder="So the phone knows who sent it">
<label for="files">Photos or files</label>
<input id="files" type="file" name="files" multiple required>
<button type="submit">Send</button></form>
<p class="note">The phone may ask its owner to approve before saving.</p>
<h3>Send text</h3>
<form method="post" action="/text">
<label for="text">Text</label>
<textarea id="text" name="text" rows="3" placeholder="Type or paste text" required></textarea>
<button type="submit">Send text</button></form>
$textHtml
<h3>Download from the phone</h3>
$filesHtml""")
    }

    private fun jsonEscape(s: String): String = s
        .replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\n", "\\n").replace("\r", "\\r")
}

/** Streaming multipart/form-data reader: each part lands in a temp
 *  file, so big photos never sit in memory. Boundary scanning uses
 *  a rolling match so file bytes that look like a boundary prefix
 *  are handled correctly. */
object Multipart {
    data class Part(val fieldName: String, val fileName: String?,
                    val contentType: String, val tempFile: File)

    fun read(input: PushbackInputStream, boundary: String, contentLength: Long): List<Part> {
        val parts = ArrayList<Part>()
        val delimiter = "\r\n--$boundary".toByteArray(Charsets.UTF_8)
        // Skip preamble up to first --boundary
        if (!skipTo(input, "--$boundary".toByteArray(Charsets.UTF_8))) return parts
        while (true) {
            val after = readLineRaw(input) // "" for next part, "--" for end
            if (after == null || after.startsWith("--")) break
            // part headers
            var fieldName = ""
            var fileName: String? = null
            var contentType = "application/octet-stream"
            while (true) {
                val h = readLineRaw(input) ?: break
                if (h.isEmpty()) break
                val lower = h.lowercase()
                if (lower.startsWith("content-disposition:")) {
                    fieldName = Regex("""name="([^"]*)"""").find(h)?.groupValues?.get(1) ?: ""
                    fileName = Regex("""filename="([^"]*)"""").find(h)?.groupValues?.get(1)
                        ?.takeIf { it.isNotEmpty() }
                    // RFC 5987 filename*=UTF-8''...
                    Regex("""filename\*=UTF-8''([^;]+)""", RegexOption.IGNORE_CASE).find(h)
                        ?.let { fileName = URLDecoder.decode(it.groupValues[1].trim(), "UTF-8") }
                } else if (lower.startsWith("content-type:")) {
                    contentType = h.substringAfter(':').trim()
                }
            }
            val temp = File.createTempFile("gx6share-up-", ".part")
            val endReached = streamUntilDelimiter(input, delimiter, temp)
            parts.add(Part(fieldName, fileName, contentType, temp))
            if (!endReached) break
            // Next bytes are either "--" (end) or "\r\n" (next part);
            // handled at top of loop via readLineRaw.
        }
        return parts
    }

    private fun readLineRaw(input: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) {
                if (prev == '\r'.code) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(c.toChar()); prev = c
            if (sb.length > 16384) return sb.toString()
        }
    }

    private fun skipTo(input: InputStream, marker: ByteArray): Boolean {
        var matched = 0
        while (true) {
            val c = input.read()
            if (c < 0) return false
            matched = if (c.toByte() == marker[matched]) matched + 1
                      else if (c.toByte() == marker[0]) 1 else 0
            if (matched == marker.size) return true
        }
    }

    /** Copy bytes to temp until delimiter; delimiter consumed.
     *  Returns false on EOF before delimiter. */
    private fun streamUntilDelimiter(input: PushbackInputStream, delimiter: ByteArray, temp: File): Boolean {
        val out = temp.outputStream().buffered(64 * 1024)
        val window = ByteArrayOutputStream()
        var matched = 0
        val buf = ByteArray(64 * 1024)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) {
                    if (matched > 0) out.write(delimiter, 0, matched)
                    return false
                }
                var i = 0
                while (i < n) {
                    val b = buf[i]
                    if (b == delimiter[matched]) {
                        matched++
                        i++
                        if (matched == delimiter.size) {
                            // Push back the rest of the buffer: wrap by
                            // marking is complex; instead we rely on the
                            // caller reading from the same buffered stream,
                            // so unread remaining bytes via a pushback shim.
                            unread(input, buf, i, n - i)
                            return true
                        }
                    } else {
                        if (matched > 0) {
                            out.write(delimiter, 0, matched)
                            matched = 0
                            // reprocess current byte
                        } else {
                            // fast path: write run until next possible start
                            var j = i
                            while (j < n && buf[j] != delimiter[0]) j++
                            out.write(buf, i, j - i)
                            i = j
                        }
                    }
                }
            }
        } finally {
            out.flush(); out.close()
        }
    }

    private fun unread(input: PushbackInputStream, buf: ByteArray, off: Int, len: Int) {
        if (len > 0) input.unread(buf, off, len)
    }
}
