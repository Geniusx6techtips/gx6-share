// GX6 Share — send photos/files/text between Android, iPhone and PC
// on the same home Wi-Fi. No account, no cloud, no compression.
// Free and unlimited. Created by GeniusX6 (Adhip Pandey).
//
// Original implementation: local HTTP server + web page for browsers,
// UDP discovery for other GX6 Share phones, PIN pairing, approval
// before saving, SHA-256 verify on app-to-app sends. Transport is
// plain HTTP on the local network in v1.0 — stated in-app; trusted
// home Wi-Fi only. Keep the app open while receiving.
package com.geniusx6.gx6share

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var server: ShareServer
    private lateinit var discovery: Discovery
    private var multicastLock: WifiManager.MulticastLock? = null

    private val deviceId: String get() = prefs.getString("deviceId", null) ?: run {
        val id = UUID.randomUUID().toString().take(12)
        prefs.edit().putString("deviceId", id).apply(); id
    }
    private fun deviceName(): String =
        prefs.getString("deviceName", null)?.takeIf { it.isNotBlank() }
            ?: (Build.MODEL ?: "Android phone")
    private fun autoAccept(): Boolean = prefs.getBoolean("autoAccept", false)

    data class PendingFile(val name: String, val mime: String, val file: File)
    private val sendFiles = ArrayList<PendingFile>()
    private val sharedFiles = ArrayList<PendingFile>()
    @Volatile private var sharedTextValue = ""
    @Volatile private var lastReceivedText = ""
    private val discovered = LinkedHashMap<String, DiscoveredDevice>()
    private val cancelSend = AtomicBoolean(false)
    @Volatile private var sending = false

    // views refreshed in place
    private lateinit var content: LinearLayout
    private lateinit var tabBar: LinearLayout
    private var currentTab = "receive"
    private var statusView: TextView? = null
    private var progressView: ProgressBar? = null

    companion object {
        const val VERSION = "1.0"
        private const val REQ_PICK_SEND = 41
        private const val REQ_PICK_SHARED = 42
        val BG = Color.rgb(11, 15, 22)
        val CARD = Color.rgb(19, 26, 38)
        val TEXT = Color.rgb(238, 242, 247)
        val MUTED = Color.rgb(159, 176, 195)
        val TEAL = Color.rgb(13, 148, 136)
        val RED = Color.rgb(232, 38, 45)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("gx6share", Context.MODE_PRIVATE)
        setupServer()
        setupDiscovery()
        buildUi()
        handleShareIntent(intent)
        maybeCheckUpdates(manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    override fun onDestroy() {
        try { server.stop() } catch (_: Exception) {}
        try { discovery.stop() } catch (_: Exception) {}
        try { multicastLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    // ---------------- server / discovery glue ----------------

    private fun setupServer() {
        server = ShareServer(
            deviceName = { deviceName() },
            autoAccept = { autoAccept() },
            approve = { from, name, size -> askApproval(from, name, size) },
            newSink = { name, mime -> mediaSink(name, mime) },
            sharedItems = {
                sharedFiles.mapIndexed { i, f ->
                    SharedItem(i.toString(), f.name, f.file.length(), f.mime) { f.file.inputStream() }
                }
            },
            sharedText = { sharedTextValue },
            onTextReceived = { from, text ->
                lastReceivedText = text
                runOnUiThread {
                    toast("Text received from $from")
                    if (currentTab == "receive") showTab("receive")
                }
            },
            onTransfer = { entry -> addHistory(entry) },
            onStatus = { msg -> runOnUiThread { statusView?.text = msg } }
        )
    }

    private fun setupDiscovery() {
        discovery = Discovery(
            deviceId = deviceId,
            deviceName = { deviceName() },
            receiving = { server.isRunning },
            onDevice = { device ->
                synchronized(discovered) { discovered[device.id] = device }
                runOnUiThread { if (currentTab == "send") showTab("send") }
            }
        )
        discovery.start()
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("gx6share").apply {
                setReferenceCounted(false); acquire()
            }
        } catch (_: Exception) {}
    }

    private fun setReceiving(on: Boolean) {
        if (on) {
            if (server.start()) {
                discovery.broadcasting = true
                discovery.query()
                toast("Receiving on — keep GX6 Share open")
            } else {
                toast("Could not start. Is another app using port ${ShareConst.HTTP_PORT}?")
            }
        } else {
            server.stop()
            discovery.broadcasting = false
        }
        showTab(currentTab)
    }

    private fun receiveUrl(): String? =
        Discovery.localIpv4()?.let { "http://$it:${ShareConst.HTTP_PORT}/" }

    private fun askApproval(from: String, name: String, size: Long): Boolean {
        val latch = CountDownLatch(1)
        var approved = false
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle("Receive file?")
                .setMessage("$from wants to send:\n\n$name\n${humanSize(size)}\n\nSave it to your GX6 Share folder?")
                .setPositiveButton("Save") { _, _ -> approved = true; latch.countDown() }
                .setNegativeButton("Decline") { _, _ -> latch.countDown() }
                .setOnCancelListener { latch.countDown() }
                .show()
        }
        latch.await(90, TimeUnit.SECONDS)
        return approved
    }

    /** Sink that streams to cache first, then commits into the
     *  GX6 Share folder via MediaStore (original quality). */
    private fun mediaSink(name: String, mime: String): ReceiveSink {
        val temp = File(cacheDir, "incoming-${System.nanoTime()}.part")
        return object : ReceiveSink {
            override val out: OutputStream = FileOutputStream(temp)
            override fun commit(): String {
                out.close()
                val collection: Uri
                val relative: String
                when {
                    mime.startsWith("image/") -> {
                        collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        relative = Environment.DIRECTORY_PICTURES + "/GX6 Share"
                    }
                    mime.startsWith("video/") -> {
                        collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        relative = Environment.DIRECTORY_MOVIES + "/GX6 Share"
                    }
                    mime.startsWith("audio/") -> {
                        collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        relative = Environment.DIRECTORY_MUSIC + "/GX6 Share"
                    }
                    else -> {
                        collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                        relative = Environment.DIRECTORY_DOWNLOADS + "/GX6 Share"
                    }
                }
                val unique = FileNames.unique(name) { candidate ->
                    contentResolver.query(collection, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                        arrayOf(candidate, "$relative/"), null)?.use { it.count > 0 } ?: false
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, unique)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(collection, values)
                    ?: throw IllegalStateException("MediaStore refused the file")
                try {
                    contentResolver.openOutputStream(uri)?.use { sink ->
                        temp.inputStream().use { it.copyTo(sink, 64 * 1024) }
                    } ?: throw IllegalStateException("Could not open destination")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    contentResolver.delete(uri, null, null)
                    throw e
                } finally {
                    temp.delete()
                }
                return "$relative/$unique"
            }
            override fun abort() {
                try { out.close() } catch (_: Exception) {}
                temp.delete()
            }
        }
    }

    private fun addHistory(entry: HistoryEntry) {
        val current = HistoryCodec.decode(prefs.getString("history", "") ?: "")
        val next = (listOf(entry) + current).take(100)
        prefs.edit().putString("history", HistoryCodec.encode(next)).apply()
        runOnUiThread { if (currentTab == "history") showTab("history") }
    }

    // ---------------- UI scaffolding ----------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        val header = TextView(this).apply {
            text = "GX6 Share"
            textSize = 26f
            setTextColor(TEXT)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(20), dp(18), dp(20), dp(2))
        }
        val sub = TextView(this).apply {
            text = "Free and unlimited · no account · no cloud · by GeniusX6 (Adhip Pandey)"
            textSize = 13f
            setTextColor(MUTED)
            setPadding(dp(20), 0, dp(20), dp(10))
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        val scroll = ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(CARD)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        root.addView(header); root.addView(sub); root.addView(scroll); root.addView(tabBar)
        setContentView(root)
        showTab("receive")
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(CARD); cornerRadius = dp(16).toFloat()
        }
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    private fun label(text: String, size: Float = 15f, bold: Boolean = false,
                      color: Int = TEXT): TextView = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun actionButton(text: String, primary: Boolean = true,
                             onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(if (primary) TEAL else Color.rgb(51, 65, 85))
            cornerRadius = dp(12).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun input(hint: String, initial: String = ""): EditText = EditText(this).apply {
        this.hint = hint
        setText(initial)
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        background = GradientDrawable().apply {
            setColor(BG); cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.rgb(51, 65, 85))
        }
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun showTab(tab: String) {
        currentTab = tab
        tabBar.removeAllViews()
        for ((id, name) in listOf("receive" to "Receive", "send" to "Send",
                                  "history" to "History", "settings" to "Settings")) {
            tabBar.addView(Button(this).apply {
                text = name
                setTextColor(if (id == tab) Color.WHITE else MUTED)
                background = GradientDrawable().apply {
                    setColor(if (id == tab) TEAL else Color.TRANSPARENT)
                    cornerRadius = dp(10).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { showTab(id) }
            })
        }
        content.removeAllViews()
        statusView = null; progressView = null
        when (tab) {
            "receive" -> buildReceive()
            "send" -> buildSend()
            "history" -> buildHistory()
            else -> buildSettings()
        }
    }

    // ---------------- Receive tab ----------------

    private fun buildReceive() {
        val c = card()
        val on = server.isRunning
        c.addView(label(if (on) "Receiving is ON" else "Receiving is OFF", 19f, true))
        c.addView(label(
            "Other devices on your home Wi-Fi can send photos, files and text " +
            "to ${deviceName()} — iPhone and PC just use their browser, nothing to install.",
            14f, color = MUTED))
        c.addView(actionButton(if (on) "Stop receiving" else "Start receiving", !on) {
            setReceiving(!on)
        })
        if (on) {
            val url = receiveUrl()
            if (url == null) {
                c.addView(label("No Wi-Fi address found. Join your home Wi-Fi and try again.",
                    14f, color = RED))
            } else {
                c.addView(label("1. Scan with the other device's camera, or open:", 14f, color = MUTED))
                c.addView(label(url, 17f, true))
                val qrUrl = "$url?pin=${server.sessions.pin}"
                Qr.encode(qrUrl)?.let { matrix ->
                    c.addView(ImageView(this).apply {
                        setImageBitmap(qrBitmap(matrix, dp(240)))
                        layoutParams = LinearLayout.LayoutParams(dp(240), dp(240)).apply {
                            gravity = Gravity.CENTER_HORIZONTAL
                            topMargin = dp(10); bottomMargin = dp(6)
                        }
                    })
                }
                c.addView(label("2. PIN (if asked):", 14f, color = MUTED))
                c.addView(label(server.sessions.pin, 34f, true).apply { gravity = Gravity.CENTER })
                c.addView(label(
                    "PIN session lasts ${ShareConst.SESSION_MINUTES} minutes. " +
                    "Keep GX6 Share open while receiving. Plain HTTP on your local " +
                    "network — trusted home Wi-Fi only, never public Wi-Fi.",
                    13f, color = MUTED))
            }
        }
        val autoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        autoRow.addView(label("Auto-accept files (no approval tap)", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        autoRow.addView(Switch(this).apply {
            isChecked = autoAccept()
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("autoAccept", checked).apply()
            }
        })
        c.addView(autoRow)
        statusView = label("", 13f, color = MUTED)
        c.addView(statusView)
        content.addView(c)

        if (lastReceivedText.isNotBlank()) {
            val t = card()
            t.addView(label("Last text received", 16f, true))
            t.addView(label(lastReceivedText, 15f))
            t.addView(actionButton("Copy text", false) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("GX6 Share", lastReceivedText))
                toast("Copied")
            })
            content.addView(t)
        }

        val s = card()
        s.addView(label("Share for download", 16f, true))
        s.addView(label(
            "Pick files here and connected devices can download them from the web page.",
            13f, color = MUTED))
        for (f in sharedFiles) {
            s.addView(label("• ${f.name} (${humanSize(f.file.length())})", 14f))
        }
        s.addView(actionButton("Pick files to share", false) { pickFiles(REQ_PICK_SHARED) })
        if (sharedFiles.isNotEmpty()) {
            s.addView(actionButton("Stop sharing these files", false) {
                sharedFiles.clear(); showTab("receive")
            })
        }
        val textInput = input("Text to show on the web page", sharedTextValue)
        s.addView(textInput)
        s.addView(actionButton("Share this text", false) {
            sharedTextValue = textInput.text.toString()
            toast(if (sharedTextValue.isBlank()) "Shared text cleared" else "Text is on the web page")
        })
        content.addView(s)
    }

    private fun qrBitmap(matrix: Array<BooleanArray>, px: Int): Bitmap {
        val n = matrix.size
        val quiet = 2
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val cell = px.toFloat() / (n + quiet * 2)
        for (y in 0 until px) {
            val my = (y / cell).toInt() - quiet
            for (x in 0 until px) {
                val mx = (x / cell).toInt() - quiet
                val dark = my in 0 until n && mx in 0 until n && matrix[my][mx]
                bmp.setPixel(x, y, if (dark) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }

    // ---------------- Send tab ----------------

    private fun buildSend() {
        val c = card()
        c.addView(label("Send to another device", 18f, true))
        c.addView(label(
            "Pick photos/files or type text, then choose a GX6 Share device " +
            "on your Wi-Fi — or type its address and PIN. Original quality, " +
            "SHA-256 verified. Interrupted sends restart from the beginning.",
            13f, color = MUTED))
        for (f in sendFiles) {
            c.addView(label("• ${f.name} (${humanSize(f.file.length())})", 14f))
        }
        c.addView(actionButton("Pick photos / files") { pickFiles(REQ_PICK_SEND) })
        if (sendFiles.isNotEmpty()) {
            c.addView(actionButton("Clear picked files", false) {
                sendFiles.clear(); showTab("send")
            })
        }
        val textInput = input("…or type text to send")
        c.addView(textInput)
        progressView = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        c.addView(progressView)
        statusView = label("", 13f, color = MUTED)
        c.addView(statusView)
        if (sending) {
            c.addView(actionButton("Cancel send", false) { cancelSend.set(true) })
        }
        content.addView(c)

        val d = card()
        d.addView(label("Devices on your Wi-Fi", 16f, true))
        val now = System.currentTimeMillis()
        val fresh = synchronized(discovered) {
            discovered.values.filter { now - it.lastSeenMs < 30_000 }
        }
        if (fresh.isEmpty()) {
            d.addView(label(
                "None found yet. On the other Android phone open GX6 Share and " +
                "tap Start receiving. For iPhone/PC use the Receive tab QR instead.",
                13f, color = MUTED))
        }
        val pinInput = input("PIN shown on the receiving phone")
        for (device in fresh) {
            d.addView(actionButton("${device.name}  (${device.host})", false) {
                sendTo(device.host, device.port, device.name,
                    pinInput.text.toString().trim(), textInput.text.toString())
            })
        }
        d.addView(pinInput)
        d.addView(actionButton("Search again", false) {
            discovery.query(); toast("Searching your Wi-Fi…")
            content.postDelayed({ if (currentTab == "send") showTab("send") }, 1500)
        })
        content.addView(d)

        val m = card()
        m.addView(label("Send by address", 16f, true))
        val recents = prefs.getStringSet("recentDevices", emptySet()) ?: emptySet()
        val hostInput = input("Address, e.g. 192.168.1.46")
        val manualPin = input("PIN")
        for (recent in recents.sorted()) {
            val host = recent.substringBefore('|')
            val name = recent.substringAfter('|', host)
            m.addView(actionButton("$name  ($host)", false) {
                hostInput.setText(host)
            })
        }
        m.addView(hostInput); m.addView(manualPin)
        m.addView(actionButton("Send to this address") {
            val host = hostInput.text.toString().trim()
                .removePrefix("http://").removePrefix("https://")
                .substringBefore('/').substringBefore(':')
            if (host.isBlank()) { toast("Type the other device's address"); return@actionButton }
            sendTo(host, ShareConst.HTTP_PORT, host,
                manualPin.text.toString().trim(), textInput.text.toString())
        })
        content.addView(m)
    }

    private fun pickFiles(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try {
            startActivityForResult(intent, request)
        } catch (e: Exception) {
            toast("No file picker available: ${e.message}")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        Thread {
            val picked = uris.mapNotNull { copyIn(it) }
            runOnUiThread {
                when (requestCode) {
                    REQ_PICK_SEND -> { sendFiles.addAll(picked); showTab("send") }
                    REQ_PICK_SHARED -> { sharedFiles.addAll(picked); showTab("receive") }
                }
                if (picked.isEmpty()) toast("Could not read those files")
            }
        }.start()
    }

    private fun copyIn(uri: Uri): PendingFile? {
        return try {
            var name = "shared-file"
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) name = it.getString(0) ?: name }
            name = FileNames.sanitize(name)
            val mime = contentResolver.getType(uri) ?: FileNames.mimeFor(name)
            val dir = File(cacheDir, "picked").apply { mkdirs() }
            val dest = File(dir, "${System.nanoTime()}-$name")
            contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { input.copyTo(it, 64 * 1024) }
            } ?: return null
            PendingFile(name, mime, dest)
        } catch (e: Exception) {
            null
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val uris = ArrayList<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
                intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                    if (uris.isEmpty()) {
                        sharedTextValue = text
                        toast("Text ready in Receive → Share for download")
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
            }
            else -> return
        }
        if (uris.isEmpty()) return
        Thread {
            val picked = uris.mapNotNull { copyIn(it) }
            runOnUiThread {
                sendFiles.addAll(picked)
                showTab("send")
                toast("${picked.size} file(s) ready to send")
            }
        }.start()
    }

    private fun sendTo(host: String, port: Int, deviceLabel: String, pin: String, text: String) {
        if (sending) { toast("A send is already running"); return }
        if (sendFiles.isEmpty() && text.isBlank()) {
            toast("Pick files or type text first"); return
        }
        if (pin.length != 6) { toast("Type the 6-digit PIN from the receiving phone"); return }
        sending = true
        cancelSend.set(false)
        showTab("send")
        val filesSnapshot = ArrayList(sendFiles)
        Thread {
            var allOk = true
            try {
                if (text.isNotBlank()) {
                    setStatus("Sending text to $deviceLabel…")
                    val ok = postText(host, port, pin, text)
                    allOk = allOk && ok
                    addHistory(HistoryEntry(System.currentTimeMillis(), "out",
                        deviceLabel, "Text message", text.length.toLong(), ok))
                }
                for ((index, f) in filesSnapshot.withIndex()) {
                    if (cancelSend.get()) { allOk = false; break }
                    setStatus("Sending ${f.name} (${index + 1}/${filesSnapshot.size})…")
                    val ok = postFile(host, port, pin, f)
                    allOk = allOk && ok
                    addHistory(HistoryEntry(System.currentTimeMillis(), "out",
                        deviceLabel, f.name, f.file.length(), ok))
                    if (!ok) break
                }
                if (allOk) {
                    val recents = (prefs.getStringSet("recentDevices", emptySet()) ?: emptySet())
                        .toMutableSet()
                    recents.add("$host|$deviceLabel")
                    prefs.edit().putStringSet("recentDevices", recents.take(8).toSet()).apply()
                    runOnUiThread { sendFiles.clear() }
                }
                setStatus(when {
                    cancelSend.get() -> "Send cancelled. Nothing was saved on the other device."
                    allOk -> "Done — sent to $deviceLabel."
                    else -> "Send failed. Check both devices are on the same Wi-Fi, " +
                            "receiving is on, and the PIN is right."
                })
            } finally {
                sending = false
                runOnUiThread { if (currentTab == "send") showTab("send") }
            }
        }.start()
    }

    private fun setStatus(msg: String) = runOnUiThread { statusView?.text = msg }
    private fun showProgress(pct: Int) = runOnUiThread { progressView?.progress = pct }

    private fun postText(host: String, port: Int, pin: String, text: String): Boolean {
        return try {
            val conn = URL("http://$host:$port/api/text").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("X-GX6-Pin", pin)
            conn.setRequestProperty("X-GX6-Name", DiscoveryMsg.enc(deviceName()))
            conn.doOutput = true
            val body = "text=" + URLEncoder.encode(text, "UTF-8") +
                "&from=" + URLEncoder.encode(deviceName(), "UTF-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            conn.responseCode == 200
        } catch (e: Exception) {
            false
        }
    }

    private fun postFile(host: String, port: Int, pin: String, f: PendingFile): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val sha = Hashing.sha256Hex(f.file)
            conn = URL("http://$host:$port/api/upload").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 300_000
            conn.setRequestProperty("X-GX6-Pin", pin)
            conn.setRequestProperty("X-GX6-Name", DiscoveryMsg.enc(deviceName()))
            conn.setRequestProperty("X-GX6-File", DiscoveryMsg.enc(f.name))
            conn.setRequestProperty("X-GX6-Sha256", sha)
            conn.setRequestProperty("Content-Type", f.mime)
            conn.setFixedLengthStreamingMode(f.file.length())
            conn.doOutput = true
            val total = f.file.length().coerceAtLeast(1)
            var sent = 0L
            f.file.inputStream().use { input ->
                conn.outputStream.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelSend.get()) throw InterruptedException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        showProgress((sent * 100 / total).toInt())
                    }
                }
            }
            setStatus("Waiting for approval on the other device…")
            val code = conn.responseCode
            showProgress(if (code == 200) 100 else 0)
            code == 200
        } catch (e: Exception) {
            try { conn?.disconnect() } catch (_: Exception) {}
            false
        }
    }

    // ---------------- History / Settings ----------------

    private fun buildHistory() {
        val c = card()
        c.addView(label("Transfer history", 18f, true))
        val entries = HistoryCodec.decode(prefs.getString("history", "") ?: "")
        if (entries.isEmpty()) {
            c.addView(label("Nothing sent or received yet.", 14f, color = MUTED))
        }
        val fmt = java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault())
        for (e in entries) {
            val arrow = if (e.direction == "in") "Received from" else "Sent to"
            c.addView(label(
                "${if (e.ok) "✓" else "✗"} $arrow ${e.device}\n${e.name} · ${humanSize(e.sizeBytes)} · ${fmt.format(java.util.Date(e.timeMs))}",
                14f))
        }
        if (entries.isNotEmpty()) {
            c.addView(actionButton("Clear history", false) {
                prefs.edit().remove("history").apply()
                showTab("history")
            })
        }
        content.addView(c)
    }

    private fun buildSettings() {
        val c = card()
        c.addView(label("Settings", 18f, true))
        c.addView(label("This device's name (shown to other devices)", 13f, color = MUTED))
        val nameInput = input("Device name", deviceName())
        c.addView(nameInput)
        c.addView(actionButton("Save name", false) {
            val name = nameInput.text.toString().trim().take(60)
            if (name.isNotBlank()) {
                prefs.edit().putString("deviceName", name).apply()
                toast("Saved — other devices will see \"$name\"")
            }
        })
        val autoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        autoRow.addView(label("Auto-accept files (no approval tap)", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        autoRow.addView(Switch(this).apply {
            isChecked = autoAccept()
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("autoAccept", checked).apply()
            }
        })
        c.addView(autoRow)
        c.addView(actionButton("New PIN (ends current sessions)", false) {
            val pin = server.sessions.regeneratePin()
            toast("New PIN: $pin")
            showTab("receive")
        })
        content.addView(c)

        val u = card()
        u.addView(label("Updates", 16f, true))
        u.addView(label("GX6 Share version $VERSION · free and unlimited", 13f, color = MUTED))
        u.addView(actionButton("Check for updates") { maybeCheckUpdates(manual = true) })
        u.addView(actionButton("What's new", false) { showWhatsNew() })
        content.addView(u)

        val a = card()
        a.addView(label("About & safety", 16f, true))
        a.addView(label(
            "GX6 Share moves files directly between devices on your local " +
            "Wi-Fi. No account, no cloud, no ads, no analytics, no tracking.\n\n" +
            "Honest security note: v1.0 uses plain HTTP on your local network " +
            "with a 6-digit PIN and approval before saving. That is right for " +
            "trusted home Wi-Fi — do not use it on public or shared Wi-Fi. " +
            "Encrypted transport is on the roadmap.\n\n" +
            "Permissions: internet/network state/Wi-Fi state only, so the app " +
            "can run its local server and find devices on your Wi-Fi. Files " +
            "come from the system picker — GX6 Share never scans your photos, " +
            "contacts or messages.\n\n" +
            "Independent app by GeniusX6 (Adhip Pandey), not affiliated with " +
            "or endorsed by Apple, Samsung or Google. Other product names " +
            "belong to their owners and are mentioned only to describe " +
            "compatibility.\n\n" +
            "More free GX6 apps: GX6 Find, GX6 Remote, GX6 Cam, GX6 Sound, " +
            "GX6 Sentinel, GX6 Turbo — github.com/Geniusx6techtips",
            13f, color = MUTED))
        a.addView(actionButton("Licences", false) { showLicences() })
        content.addView(a)
    }

    private fun showWhatsNew() {
        AlertDialog.Builder(this)
            .setTitle("What's new in GX6 Share $VERSION")
            .setMessage(
                "• Receive from iPhone/PC browser via QR + PIN — nothing to install there\n" +
                "• Send photos/files/text to other GX6 Share devices found on your Wi-Fi\n" +
                "• Share files for download, share text both ways\n" +
                "• Approval before saving, SHA-256 verified sends, history\n" +
                "• In-app updates with changelog")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showLicences() {
        AlertDialog.Builder(this)
            .setTitle("Licences")
            .setMessage(
                "GX6 Share is MIT licensed.\n" +
                "Copyright (c) 2026 GeniusX6 (Adhip Pandey).\n\n" +
                "Bundled: Kotlin standard library, Copyright JetBrains s.r.o. " +
                "and Kotlin contributors, Apache License 2.0 " +
                "(apache.org/licenses/LICENSE-2.0). Full texts in " +
                "THIRD-PARTY-LICENSES.md in the source repository.\n\n" +
                "No other third-party libraries.")
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------------- updater ----------------

    private fun maybeCheckUpdates(manual: Boolean) {
        val now = System.currentTimeMillis()
        val last = prefs.getLong("lastUpdateCheck", 0)
        if (!manual && now - last < 6 * 60 * 60 * 1000L) return
        prefs.edit().putLong("lastUpdateCheck", now).apply()
        if (manual) toast("Checking for updates…")
        Thread {
            try {
                val conn = URL(
                    "https://api.github.com/repos/Geniusx6techtips/gx6-share/releases/latest"
                ).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "GX6-Share/$VERSION")
                if (conn.responseCode != 200) {
                    if (manual) runOnUiThread { toast("Could not check right now. Try again later.") }
                    return@Thread
                }
                val json = conn.inputStream.bufferedReader().readText()
                val release = UpdateLogic.parseRelease(json)
                runOnUiThread {
                    when {
                        release == null ->
                            if (manual) toast("Could not read the latest release info.")
                        UpdateLogic.isNewer(release.version, VERSION) -> promptUpdate(release)
                        manual -> toast("GX6 Share $VERSION is up to date.")
                    }
                }
            } catch (e: Exception) {
                if (manual) runOnUiThread { toast("Could not check right now. Try again later.") }
            }
        }.start()
    }

    private fun promptUpdate(release: ReleaseInfo) {
        val notes = UpdateLogic.notesSummary(release.notes)
        AlertDialog.Builder(this)
            .setTitle("GX6 Share ${release.version} is available")
            .setMessage(
                (if (notes.isNotBlank()) "$notes\n\n" else "") +
                "Download and install? Android will ask you to tap Install once.")
            .setPositiveButton("Download & install") { _, _ -> downloadUpdate(release) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadUpdate(release: ReleaseInfo) {
        val asset = release.apk
        if (asset == null) {
            toast("That release has no APK attached yet.")
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Allow installs from GX6 Share")
                .setMessage(
                    "Android needs your permission for GX6 Share to install its " +
                    "own update. Turn on \"Allow from this source\", come back, " +
                    "and tap Check for updates again.")
                .setPositiveButton("Open settings") { _, _ ->
                    try {
                        startActivity(Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")))
                    } catch (e: Exception) {
                        toast("Open Settings → Apps → GX6 Share → Install unknown apps")
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val progress = AlertDialog.Builder(this)
            .setTitle("Downloading GX6 Share ${release.version}")
            .setMessage("Starting…")
            .setCancelable(false)
            .create()
        progress.show()
        val cancelled = AtomicBoolean(false)
        progress.setButton(AlertDialog.BUTTON_NEGATIVE, "Cancel") { _, _ -> cancelled.set(true) }
        Thread {
            try {
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val dest = File(dir, FileNames.sanitize(asset.name))
                val conn = URL(asset.downloadUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 120_000
                conn.setRequestProperty("User-Agent", "GX6-Share/$VERSION")
                val total = if (asset.sizeBytes > 0) asset.sizeBytes else conn.contentLengthLong
                var done = 0L
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled.get()) throw InterruptedException("cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                runOnUiThread { progress.setMessage("$pct% of ${humanSize(total)}") }
                            }
                        }
                    }
                }
                if (total > 0 && dest.length() != total) {
                    throw IllegalStateException("download size mismatch")
                }
                runOnUiThread {
                    progress.dismiss()
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(ApkProvider.uriFor(dest),
                            "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        startActivity(intent)
                    } catch (e: Exception) {
                        toast("Downloaded, but Android could not open the installer.")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress.dismiss()
                    if (!cancelled.get()) toast("Update download failed. Try again later.")
                }
            }
        }.start()
    }
}
