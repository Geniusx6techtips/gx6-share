// Share GX6 JVM tests — pure logic + loopback HTTP server proof.
// Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
package com.geniusx6.gx6share

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.URL
import java.net.URLEncoder

private var passed = 0
private var failed = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { passed++; println("PASS $name") }
    else { failed++; println("FAIL $name") }
}

fun main() {
    // ---- discovery ----
    val msg = DiscoveryMsg.encode("PRESENCE", "abc123", "Example Phone", 49316)
    val parsed = DiscoveryMsg.parse(msg, msg.size, "192.168.1.46", 1000)
    check("discovery roundtrip", parsed?.second?.name == "Example Phone" &&
        parsed.second.host == "192.168.1.46" && parsed.second.port == 49316)
    check("discovery rejects junk",
        DiscoveryMsg.parse("hello".toByteArray(), 5, "1.2.3.4", 0) == null)
    check("discovery rejects bad port",
        DiscoveryMsg.parse("GX6SHARE1|PRESENCE|id|name|99999".let { it.toByteArray() to it.length }.let { it.first }, 32, "1.2.3.4", 0) == null)

    // ---- PIN sessions ----
    var now = 1_000_000L
    val sessions = PinSessions(nowMs = { now })
    check("pin is 6 digits", sessions.pin.length == 6 && sessions.pin.all { it.isDigit() })
    check("wrong pin rejected", sessions.tryPin("000000") == null ||
        sessions.pin == "000000")
    val token = sessions.tryPin(sessions.pin)
    check("right pin mints session", token != null && sessions.sessionValid(token))
    now += 31 * 60_000
    check("session expires", !sessions.sessionValid(token))
    val lock = PinSessions(nowMs = { now })
    repeat(5) { lock.tryPin(if (lock.pin == "111111") "222222" else "111111") }
    check("lockout after 5 wrong", lock.tryPin(lock.pin) == null)
    now += 61_000
    check("lockout lifts", lock.tryPin(lock.pin) != null)

    // ---- filenames ----
    check("sanitize traversal", FileNames.sanitize("../../etc/passwd") == "passwd")
    check("sanitize windows path", FileNames.sanitize("C:\\Users\\x\\photo.jpg") == "photo.jpg")
    check("sanitize blank", FileNames.sanitize("...") == "shared-file")
    check("unique name", FileNames.unique("a.jpg") { it == "a.jpg" } == "a (1).jpg")
    check("mime guess", FileNames.mimeFor("IMG_1.HEIC") == "image/heic")

    // ---- history codec ----
    val entries = listOf(HistoryEntry(123, "in", "Example Sender Phone", "a\tb.jpg", 456, true))
    check("history roundtrip", HistoryCodec.decode(HistoryCodec.encode(entries)) == entries)

    // ---- updater logic ----
    check("version compare", UpdateLogic.isNewer("1.10", "1.9") &&
        !UpdateLogic.isNewer("v1.0", "1.0.0") && UpdateLogic.isNewer("1.0.1", "1.0"))
    val release = UpdateLogic.parseRelease(
        """{"tag_name":"v1.1","name":"Share GX6 1.1","body":"## New\n- Faster",
            "assets":[{"name":"notes.txt","browser_download_url":"https://x/notes.txt","size":3},
                      {"name":"GX6-Share-v1.1.apk","browser_download_url":"https://x/a.apk","size":99}]}"""
    )
    check("release parse + asset pick", release?.version == "1.1" &&
        release.apk?.name == "GX6-Share-v1.1.apk")
    check("release malformed", UpdateLogic.parseRelease("{nope") == null)

    // ---- QR ----
    val qr = Qr.encode("http://192.168.1.46:49316/?pin=123456")
    check("qr version 3 size", qr != null && qr.size == 29)
    check("qr finder pattern", qr != null && qr[0].take(7).all { it } && qr[1][0] && !qr[1][1])
    check("qr too long rejected", Qr.encode("x".repeat(500)) == null)
    check("qr short ok", Qr.encode("http://10.0.0.2:49316/") != null)

    // ---- loopback server ----
    // In sandboxes where a JVM socket client needs network approval,
    // run-tests.sh sets GX6_SKIP_JVM_LOOPBACK=1 and proves the same
    // endpoints with curl against tests/ServeMain.kt instead.
    if (System.getenv("GX6_SKIP_JVM_LOOPBACK") == "1") {
        println("SKIP jvm loopback (curl proof in run-tests.sh)")
    } else {
        loopbackTests()
    }

    println("RESULT passed=$passed failed=$failed")
    if (failed > 0) kotlin.system.exitProcess(1)
}

private fun loopbackTests() {
    val dir = createTempDir("gx6share-test")
    val received = ArrayList<Pair<String, File>>()
    var approveNext = true
    var textGot = ""
    val sharedFile = File(dir, "shared.txt").apply { writeText("hello from phone") }
    val server = ShareServer(
        port = 49416,
        deviceName = { "Test Phone" },
        autoAccept = { false },
        approve = { _, _, _ -> approveNext },
        newSink = { name, _ ->
            val dest = File(dir, "saved-$name")
            object : ReceiveSink {
                override val out: OutputStream = FileOutputStream(dest)
                override fun commit(): String {
                    out.close(); received.add(name to dest); return dest.path
                }
                override fun abort() { try { out.close() } catch (_: Exception) {}; dest.delete() }
            }
        },
        sharedItems = {
            listOf(SharedItem("0", "shared.txt", sharedFile.length(), "text/plain") {
                sharedFile.inputStream()
            })
        },
        sharedText = { "shared words" },
        onTextReceived = { _, text -> textGot = text },
        onTransfer = {}
    )
    check("server starts", server.start())
    val base = "http://127.0.0.1:49416"
    try {
        // info endpoint
        val info = http("GET", "$base/api/info")
        check("api info", info.first == 200 && info.second.contains("Test Phone") &&
            info.second.contains("\"app\":\"Share GX6\""))

        // PIN page without auth, download blocked
        val home = http("GET", "$base/")
        check("pin page shown", home.second.contains("Enter the 6-digit PIN"))
        check("download blocked without pin", http("GET", "$base/download/0").first == 401)

        // wrong PIN pair rejected
        val wrongPin = if (server.sessions.pin == "111111") "222222" else "111111"
        check("wrong pin pair 401",
            http("POST", "$base/pair", "pin=$wrongPin").first == 401)

        // right PIN pair -> cookie -> page + download
        val pair = httpFull("POST", "$base/pair", "pin=${server.sessions.pin}")
        val cookie = pair.third["Set-Cookie"]?.firstOrNull()
            ?.substringBefore(';') ?: ""
        check("pair sets session cookie", pair.first == 200 && cookie.startsWith("gx6session="))
        val page = http("GET", "$base/", headers = mapOf("Cookie" to cookie))
        check("authed page has upload + download", page.second.contains("Send photos") &&
            page.second.contains("shared.txt") && page.second.contains("shared words"))
        val dl = http("GET", "$base/download/0", headers = mapOf("Cookie" to cookie))
        check("download shared file", dl.first == 200 && dl.second == "hello from phone")

        // API upload with correct PIN + SHA-256 (binary incl. boundary-like bytes)
        val payload = ByteArray(200_000) { (it * 31 % 251).toByte() }
        val payloadFile = File(dir, "payload.bin").apply { writeBytes(payload) }
        val sha = Hashing.sha256Hex(payloadFile)
        val up = httpBytes("POST", "$base/api/upload", payload, mapOf(
            "X-GX6-Pin" to server.sessions.pin,
            "X-GX6-Name" to DiscoveryMsg.enc("iPhone"),
            "X-GX6-File" to DiscoveryMsg.enc("photo.bin"),
            "X-GX6-Sha256" to sha,
            "Content-Type" to "application/octet-stream"
        ))
        check("api upload ok", up.first == 200 && up.second.contains("\"ok\":true"))
        val saved = received.lastOrNull { it.first == "photo.bin" }?.second
        check("api upload bytes identical + hash verified",
            saved != null && saved.readBytes().contentEquals(payload))

        // bad SHA rejected
        val badSha = httpBytes("POST", "$base/api/upload", payload, mapOf(
            "X-GX6-Pin" to server.sessions.pin,
            "X-GX6-File" to "evil.bin",
            "X-GX6-Sha256" to "0".repeat(64)
        ))
        check("bad sha rejected", badSha.first == 403)

        // declined approval rejected
        approveNext = false
        val declined = httpBytes("POST", "$base/api/upload", "data".toByteArray(), mapOf(
            "X-GX6-Pin" to server.sessions.pin,
            "X-GX6-File" to "nope.txt"
        ))
        check("declined approval rejected", declined.first == 403)
        approveNext = true

        // web multipart upload (browser path), two files, tricky bytes
        val boundary = "----GX6TestBoundary7MA4YWxk"
        val fileA = "first file\r\n--$boundary-notreally\r\nstill file A".toByteArray()
        val fileB = ByteArray(50_000) { (it % 256).toByte() }
        val body = buildMultipart(boundary, listOf(
            Triple("from", null, "Example Sender".toByteArray()),
            Triple("files", "a.txt", fileA),
            Triple("files", "b.bin", fileB)
        ))
        val web = httpBytes("POST", "$base/upload", body, mapOf(
            "Cookie" to cookie,
            "Content-Type" to "multipart/form-data; boundary=$boundary"
        ))
        check("web multipart upload ok", web.first == 200 && web.second.contains("a.txt"))
        val savedA = received.lastOrNull { it.first == "a.txt" }?.second
        val savedB = received.lastOrNull { it.first == "b.bin" }?.second
        check("multipart file A intact", savedA != null && savedA.readBytes().contentEquals(fileA))
        check("multipart file B intact", savedB != null && savedB.readBytes().contentEquals(fileB))

        // text both ways (receive here)
        val textResp = http("POST", "$base/api/text",
            "text=" + URLEncoder.encode("hello GX6", "UTF-8") + "&from=iPhone",
            mapOf("X-GX6-Pin" to server.sessions.pin))
        check("text received", textResp.first == 200 && textGot == "hello GX6")

        // QR link PIN mints session
        val qrPair = httpFull("GET", "$base/?pin=${server.sessions.pin}")
        check("qr pin link pairs", qrPair.first == 200 &&
            qrPair.second.contains("Connected to"))
    } finally {
        server.stop()
    }
}

private fun buildMultipart(boundary: String,
                           parts: List<Triple<String, String?, ByteArray>>): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    for ((field, fileName, data) in parts) {
        out.write("--$boundary\r\n".toByteArray())
        if (fileName == null) {
            out.write("Content-Disposition: form-data; name=\"$field\"\r\n\r\n".toByteArray())
        } else {
            out.write(("Content-Disposition: form-data; name=\"$field\"; " +
                "filename=\"$fileName\"\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray())
        }
        out.write(data)
        out.write("\r\n".toByteArray())
    }
    out.write("--$boundary--\r\n".toByteArray())
    return out.toByteArray()
}

// Raw-socket HTTP client: avoids any proxy configuration in the
// test environment so loopback really is loopback.
private fun rawHttp(method: String, url: String, body: ByteArray?,
                    headers: Map<String, String>):
        Triple<Int, String, Map<String, List<String>>> {
    val u = URL(url)
    java.net.Socket(u.host, u.port).use { sock ->
        sock.soTimeout = 30000
        val out = sock.getOutputStream()
        val path = u.path + if (u.query != null) "?" + u.query else ""
        val head = StringBuilder()
        head.append("$method $path HTTP/1.1\r\n")
        head.append("Host: ${u.host}:${u.port}\r\n")
        head.append("Connection: close\r\n")
        for ((k, v) in headers) head.append("$k: $v\r\n")
        if (body != null) head.append("Content-Length: ${body.size}\r\n")
        head.append("\r\n")
        out.write(head.toString().toByteArray(Charsets.UTF_8))
        if (body != null) out.write(body)
        out.flush()
        val raw = sock.getInputStream().readBytes()
        val text = String(raw, Charsets.UTF_8)
        val split = text.indexOf("\r\n\r\n")
        val headText = if (split >= 0) text.substring(0, split) else text
        val bodyText = if (split >= 0) text.substring(split + 4) else ""
        val lines = headText.lines()
        val code = lines.firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
        val respHeaders = HashMap<String, MutableList<String>>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) respHeaders.getOrPut(line.substring(0, idx).trim()) { ArrayList() }
                .add(line.substring(idx + 1).trim())
        }
        return Triple(code, bodyText, respHeaders)
    }
}

private fun http(method: String, url: String, body: String? = null,
                 headers: Map<String, String> = emptyMap()): Pair<Int, String> {
    val r = httpFull(method, url, body, headers)
    return r.first to r.second
}

private fun httpFull(method: String, url: String, body: String? = null,
                     headers: Map<String, String> = emptyMap()):
        Triple<Int, String, Map<String, List<String>>> =
    rawHttp(method, url, body?.toByteArray(Charsets.UTF_8), headers)

private fun httpBytes(method: String, url: String, body: ByteArray,
                      headers: Map<String, String>): Pair<Int, String> {
    val r = rawHttp(method, url, body, headers)
    return r.first to r.second
}
