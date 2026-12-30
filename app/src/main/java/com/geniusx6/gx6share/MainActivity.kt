// Share GX6 — send photos/files/text between Android, iPhone and PC
// on the same home Wi-Fi. No account, no cloud, no compression.
// Free and unlimited. Created by GeniusX6 (Adhip Pandey).
//
// Original implementation: local HTTP server + web page for browsers,
// UDP discovery for other Share GX6 phones, PIN pairing, approval
// before saving, SHA-256 verify on app-to-app sends. Transport is
// plain HTTP on the local network — stated in-app; trusted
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
    // v1.1 UI state (drafts survive tab refreshes; banners persist
    // until the next action so results are never just a toast)
    private var picking = 0
    private var searching = false
    private var lastProgress = 0
    private var sendTextDraft = ""
    private var pinDraft = ""
    private var hostDraft = ""
    private var manualPinDraft = ""
    private var sharedTextDraft = ""
    private var receiveBanner: Triple<String, String, String>? = null
    private var sendBanner: Triple<String, String, String>? = null
    private var updateStatus = ""
    private val sessionDismissedTips = HashSet<String>()

    // views refreshed in place
    private lateinit var content: LinearLayout
    private lateinit var tabBar: LinearLayout
    private var currentTab = "receive"
    private var statusView: TextView? = null
    private var progressView: ProgressBar? = null
    private var progressPctView: TextView? = null

    companion object {
        const val VERSION = "1.1"
        private const val REQ_PICK_SEND = 41
        private const val REQ_PICK_SHARED = 42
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
                    if (currentTab == "receive") showTab("receive", animate = false)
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
                runOnUiThread { refreshIfIdle("send") }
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
                receiveBanner = null
                toast("Receiving on — keep Share GX6 open")
            } else {
                receiveBanner = Triple("error", "Could not start receiving",
                    "Another app may be using port ${ShareConst.HTTP_PORT}. " +
                    "Close it, or restart Share GX6, then try again.")
            }
        } else {
            server.stop()
            discovery.broadcasting = false
            receiveBanner = null
        }
        showTab(currentTab, animate = false)
    }

    private fun receiveUrl(): String? =
        Discovery.localIpv4()?.let { "http://$it:${ShareConst.HTTP_PORT}/" }

    private fun askApproval(from: String, name: String, size: Long): Boolean {
        val latch = CountDownLatch(1)
        var approved = false
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle("Receive file?")
                .setMessage("$from wants to send:\n\n$name (${humanSize(size)})\n\nSave it to your GX6 Share folder?")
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
        runOnUiThread { if (currentTab == "history") showTab("history", animate = false) }
    }

    // ---------------- GX design system ----------------
    // One token set for every GX6 app surface: app bar, cards,
    // buttons, inputs, banners, empty/loading/error states.
    // Light + dark, 48dp minimum targets, sp typography.

    private data class Palette(
        val bg: Int, val surface: Int, val surface2: Int, val border: Int,
        val text: Int, val muted: Int, val primary: Int, val onPrimary: Int,
        val primarySoft: Int, val danger: Int, val dangerSoft: Int,
        val warn: Int, val warnSoft: Int, val ok: Int, val okSoft: Int,
        val dark: Boolean
    )

    private lateinit var pal: Palette

    private fun resolvePalette(): Palette {
        val mode = prefs.getString("appearance", "system") ?: "system"
        val systemDark = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val dark = when (mode) { "dark" -> true; "light" -> false; else -> systemDark }
        return if (dark) Palette(
            bg = Color.rgb(11, 15, 22), surface = Color.rgb(21, 29, 42),
            surface2 = Color.rgb(29, 40, 57), border = Color.rgb(42, 56, 80),
            text = Color.rgb(238, 242, 247), muted = Color.rgb(169, 186, 205),
            primary = Color.rgb(45, 212, 191), onPrimary = Color.rgb(5, 46, 41),
            primarySoft = Color.rgb(18, 59, 54), danger = Color.rgb(255, 138, 143),
            dangerSoft = Color.rgb(61, 29, 34), warn = Color.rgb(245, 198, 107),
            warnSoft = Color.rgb(58, 46, 20), ok = Color.rgb(111, 227, 165),
            okSoft = Color.rgb(20, 51, 37), dark = true
        ) else Palette(
            bg = Color.rgb(244, 247, 250), surface = Color.WHITE,
            surface2 = Color.rgb(234, 240, 245), border = Color.rgb(205, 216, 228),
            text = Color.rgb(20, 32, 46), muted = Color.rgb(74, 94, 117),
            primary = Color.rgb(11, 110, 99), onPrimary = Color.WHITE,
            primarySoft = Color.rgb(221, 242, 238), danger = Color.rgb(190, 24, 34),
            dangerSoft = Color.rgb(253, 232, 233), warn = Color.rgb(122, 82, 0),
            warnSoft = Color.rgb(255, 243, 214), ok = Color.rgb(18, 107, 57),
            okSoft = Color.rgb(226, 244, 232), dark = false
        )
    }

    private fun applyWindowColors() {
        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.surface
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (pal.dark) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        pal = resolvePalette()
        buildUi()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int = 16, strokeColor: Int? = null) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun pressable(base: GradientDrawable, rippleColor: Int): android.graphics.drawable.Drawable {
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE); cornerRadius = base.cornerRadius
        }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(rippleColor), base, mask)
    }

    private fun animationsOn(): Boolean = try {
        android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    } catch (_: Exception) { true }

    // ---- typography ----
    private fun text(s: String, size: Float = 15f, bold: Boolean = false,
                     color: Int = pal.text, lineSpacing: Float = 1.25f): TextView =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(0f, lineSpacing)
            includeFontPadding = true
        }

    private fun heading(s: String, size: Float = 20f): TextView =
        text(s, size, bold = true).apply {
            if (Build.VERSION.SDK_INT >= 28) setAccessibilityHeading(true)
        }

    private fun caption(s: String): TextView = text(s, 13f, color = pal.muted)

    private fun spacer(h: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(h))
    }

    // ---- containers ----
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(pal.surface, 20, pal.border)
        elevation = dp(1).toFloat()
        setPadding(dp(20), dp(18), dp(20), dp(18))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
    }

    private fun row(gravityCenter: Boolean = true): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        if (gravityCenter) gravity = Gravity.CENTER_VERTICAL
    }

    // ---- buttons (all >= 48dp) ----
    private fun button(label: String, kind: String = "primary",
                       onClick: () -> Unit): Button = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        minHeight = dp(52); minimumHeight = dp(52)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        when (kind) {
            "primary" -> {
                setTextColor(pal.onPrimary)
                background = pressable(rounded(pal.primary, 14),
                    if (pal.dark) Color.argb(60, 0, 0, 0) else Color.argb(50, 255, 255, 255))
            }
            "danger" -> {
                setTextColor(pal.danger)
                background = pressable(rounded(pal.dangerSoft, 14, pal.border),
                    Color.argb(40, 232, 38, 45))
            }
            else -> {
                setTextColor(pal.text)
                background = pressable(rounded(pal.surface2, 14, pal.border),
                    if (pal.dark) Color.argb(50, 255, 255, 255) else Color.argb(30, 0, 0, 0))
            }
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        setOnClickListener { onClick() }
    }

    private fun inlineButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label; isAllCaps = false; textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.primary)
        minHeight = dp(48); minimumHeight = dp(48); minWidth = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = pressable(rounded(pal.primarySoft, 12),
            if (pal.dark) Color.argb(50, 255, 255, 255) else Color.argb(30, 0, 0, 0))
        setOnClickListener { onClick() }
    }

    private fun iconButton(kind: String, desc: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
            contentDescription = desc
            minimumWidth = dp(48); minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            background = pressable(rounded(Color.TRANSPARENT, 12),
                if (pal.dark) Color.argb(50, 255, 255, 255) else Color.argb(30, 0, 0, 0))
            addView(GxIcon(this@MainActivity, kind, pal.muted).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            setOnClickListener { onClick() }
        }

    // ---- inputs ----
    private class Field(val root: LinearLayout, val edit: EditText, val error: TextView) {
        fun setError(msg: String?) {
            error.text = msg ?: ""
            error.visibility = if (msg.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }

    private fun field(label: String, hint: String, initial: String = "",
                      helper: String? = null, numeric: Boolean = false,
                      onChange: ((String) -> Unit)? = null): Field {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        root.addView(text(label, 14f, bold = true))
        val edit = EditText(this).apply {
            this.hint = hint; setText(initial); setSelection(text.length)
            textSize = 16f; setTextColor(pal.text); setHintTextColor(pal.muted)
            minHeight = dp(56)
            if (numeric) inputType = android.text.InputType.TYPE_CLASS_NUMBER
            background = rounded(pal.bg, 14, pal.border)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            setOnFocusChangeListener { _, focused ->
                background = rounded(pal.bg, 14, if (focused) pal.primary else pal.border)
            }
            if (onChange != null) addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { onChange(s?.toString() ?: "") }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val error = text("", 13f, color = pal.danger).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(edit)
        if (helper != null) root.addView(caption(helper).apply {
            setPadding(0, dp(4), 0, 0)
        })
        root.addView(error)
        return Field(root, edit, error)
    }

    // ---- switch row / setting row ----
    private fun switchRow(title: String, subtitle: String, checked: Boolean,
                          onChange: (Boolean) -> Unit): LinearLayout {
        val r = row().apply {
            minimumHeight = dp(56)
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true; isFocusable = true
            contentDescription = "$title. $subtitle"
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        texts.addView(text(title, 15f, bold = true))
        texts.addView(caption(subtitle))
        val sw = Switch(this).apply {
            isChecked = checked
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnCheckedChangeListener { _, c -> onChange(c) }
        }
        r.addView(texts); r.addView(sw)
        r.setOnClickListener { sw.isChecked = !sw.isChecked }
        return r
    }

    private fun settingRow(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
        val r = row().apply {
            minimumHeight = dp(56)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            isClickable = true; isFocusable = true
            contentDescription = "$title. $subtitle"
            background = pressable(rounded(Color.TRANSPARENT, 12),
                if (pal.dark) Color.argb(40, 255, 255, 255) else Color.argb(24, 0, 0, 0))
            setOnClickListener { onClick() }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        texts.addView(text(title, 15f, bold = true))
        texts.addView(caption(subtitle))
        r.addView(texts)
        r.addView(GxIcon(this, "chevron", pal.muted).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        return r
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(pal.border)
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(4); bottomMargin = dp(4)
        }
    }

    // ---- banners / empty / loading ----
    private fun banner(kind: String, title: String, message: String,
                       actionLabel: String? = null, onAction: (() -> Unit)? = null): LinearLayout {
        val (fg, bg, icon) = when (kind) {
            "error" -> Triple(pal.danger, pal.dangerSoft, "alert")
            "warn" -> Triple(pal.warn, pal.warnSoft, "alert")
            "ok" -> Triple(pal.ok, pal.okSoft, "check")
            else -> Triple(pal.primary, pal.primarySoft, "info")
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(bg, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val head = row()
        head.addView(GxIcon(this, icon, fg).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        head.addView(text(title, 15f, bold = true, color = fg))
        box.addView(head)
        if (message.isNotBlank()) box.addView(text(message, 14f, color = pal.text).apply {
            setPadding(dp(32), dp(4), 0, 0)
        })
        if (actionLabel != null && onAction != null) {
            box.addView(inlineButton(actionLabel, onAction).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    topMargin = dp(8); leftMargin = dp(32)
                }
            })
        }
        return box
    }

    private fun emptyState(icon: String, title: String, message: String,
                           actionLabel: String? = null,
                           onAction: (() -> Unit)? = null): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(20), dp(16), dp(12))
        }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = rounded(pal.primarySoft, 28)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
            addView(GxIcon(this@MainActivity, icon, pal.primary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        })
        box.addView(text(title, 16f, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(4))
        })
        box.addView(caption(message).apply { gravity = Gravity.CENTER })
        if (actionLabel != null && onAction != null) {
            box.addView(inlineButton(actionLabel, onAction).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) }
            })
        }
        return box
    }

    private fun loadingRow(message: String): LinearLayout = row().apply {
        setPadding(0, dp(10), 0, dp(6))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(ProgressBar(this@MainActivity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(12) }
            contentDescription = message
        })
        addView(caption(message))
    }

    // ---- one-time dismissible tip ----
    private fun tipCard(id: String, title: String, message: String): View? {
        if (prefs.getBoolean("tip_${id}_done", false) || id in sessionDismissedTips) return null
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(pal.primarySoft, 16, pal.border)
            setPadding(dp(16), dp(14), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
        }
        val head = row()
        head.addView(text("TIP", 11f, bold = true, color = pal.primary).apply {
            background = rounded(pal.surface, 8)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) }
        })
        head.addView(text(title, 15f, bold = true))
        box.addView(head)
        box.addView(text(message, 14f, color = pal.text).apply { setPadding(0, dp(6), 0, dp(2)) })
        val actions = row().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        actions.addView(Button(this).apply {
            text = "Show next time"; isAllCaps = false; textSize = 14f
            setTextColor(pal.muted); minHeight = dp(48); minimumHeight = dp(48)
            background = pressable(rounded(Color.TRANSPARENT, 12),
                if (pal.dark) Color.argb(40, 255, 255, 255) else Color.argb(24, 0, 0, 0))
            setOnClickListener { sessionDismissedTips.add(id); showTab(currentTab, animate = false) }
        })
        actions.addView(inlineButton("Got it") {
            prefs.edit().putBoolean("tip_${id}_done", true).apply()
            showTab(currentTab, animate = false)
        })
        box.addView(actions)
        return box
    }

    private fun fileRow(name: String, sizeBytes: Long, onRemove: () -> Unit): LinearLayout {
        val r = row().apply {
            minimumHeight = dp(56)
            setPadding(0, dp(6), 0, dp(6))
        }
        r.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = rounded(pal.surface2, 12)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) }
            addView(GxIcon(this@MainActivity, "file", pal.primary).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(text(name, 15f, bold = true).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        texts.addView(caption(humanSize(sizeBytes)))
        r.addView(texts)
        r.addView(iconButton("x", "Remove $name", onRemove))
        return r
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun copyToClipboard(label: String, value: String, doneMsg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        toast(doneMsg)
    }

    // ---------------- app scaffold ----------------

    private fun buildUi() {
        pal = resolvePalette()
        applyWindowColors()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        // App bar: original GX mark, name, one-line promise.
        val appBar = row().apply {
            setPadding(dp(20), dp(16), dp(20), dp(12))
            setBackgroundColor(pal.bg)
        }
        appBar.addView(TextView(this).apply {
            text = "6"; textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = rounded(Color.rgb(232, 38, 45), 14)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        titles.addView(heading("Share GX6", 22f))
        titles.addView(caption("Files on your Wi-Fi · no account · no cloud"))
        appBar.addView(titles)
        appBar.addView(text("v$VERSION", 12f, bold = true, color = pal.muted).apply {
            background = rounded(pal.surface2, 10, pal.border)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            contentDescription = "Version $VERSION"
        })
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            isFillViewport = true
        }
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(pal.surface, 0)
            setPadding(dp(8), dp(6), dp(8), dp(8))
            elevation = dp(8).toFloat()
        }
        root.addView(appBar); root.addView(scroll)
        root.addView(View(this).apply {
            setBackgroundColor(pal.border)
            layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        })
        root.addView(tabBar)
        setContentView(root)
        showTab(currentTab, animate = false)
    }

    private fun showTab(tab: String, animate: Boolean = true) {
        currentTab = tab
        tabBar.removeAllViews()
        for ((id, name, icon) in listOf(
            Triple("receive", "Receive", "download"),
            Triple("send", "Send", "upload"),
            Triple("history", "History", "history"),
            Triple("settings", "Settings", "settings"))) {
            val selected = id == tab
            tabBar.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                isClickable = true; isFocusable = true
                minimumHeight = dp(56)
                contentDescription = if (selected) "$name, selected" else name
                background = pressable(
                    rounded(if (selected) pal.primarySoft else Color.TRANSPARENT, 14),
                    if (pal.dark) Color.argb(40, 255, 255, 255) else Color.argb(24, 0, 0, 0))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    leftMargin = dp(2); rightMargin = dp(2)
                }
                addView(GxIcon(this@MainActivity, icon,
                    if (selected) pal.primary else pal.muted).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                addView(text(name, 12f, bold = selected,
                    color = if (selected) pal.primary else pal.muted).apply {
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                setOnClickListener { if (currentTab != id) showTab(id) }
            })
        }
        content.removeAllViews()
        statusView = null; progressView = null; progressPctView = null
        when (tab) {
            "receive" -> buildReceive()
            "send" -> buildSend()
            "history" -> buildHistory()
            else -> buildSettings()
        }
        if (animate && animationsOn()) {
            content.alpha = 0.4f
            content.translationY = dp(10).toFloat()
            content.animate().alpha(1f).translationY(0f).setDuration(180).start()
        } else {
            content.alpha = 1f; content.translationY = 0f
        }
    }

    private fun refreshIfIdle(tab: String) {
        if (currentTab == tab && currentFocus !is EditText) showTab(tab, animate = false)
    }

    // ---------------- Receive tab ----------------

    private fun buildReceive() {
        tipCard("receive", "iPhone and PC need no app",
            "Tap Start receiving, then scan the QR code with the other " +
            "device's camera. It opens in their browser — nothing to install there."
        )?.let { content.addView(it) }

        val on = server.isRunning
        val url = if (on) receiveUrl() else null
        if (Discovery.localIpv4() == null) {
            content.addView(banner("warn", "No Wi-Fi connection found",
                "Join your home Wi-Fi, then try again. Share GX6 only " +
                "works between devices on the same network.",
                "Try again") { showTab("receive", animate = false) })
        }
        receiveBanner?.let { (kind, title, msg) ->
            content.addView(banner(kind, title, msg))
        }

        val c = card()
        val head = row()
        head.addView(View(this).apply {
            background = rounded(if (on) pal.ok else pal.muted, 6)
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(10) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        head.addView(heading(if (on) "Receiving is on" else "Receiving is off", 20f))
        c.addView(head)
        c.addView(text(
            if (on) "Devices on your home Wi-Fi can send photos, files and text to ${deviceName()}."
            else "Let devices on your home Wi-Fi send photos, files and text to ${deviceName()}.",
            14f, color = pal.muted).apply { setPadding(0, dp(6), 0, dp(2)) })
        c.addView(button(if (on) "Stop receiving" else "Start receiving",
            if (on) "secondary" else "primary") { setReceiving(!on) })

        if (on && url == null) {
            c.addView(spacer(8))
            c.addView(banner("error", "No Wi-Fi address yet",
                "Receiving is on but this phone has no Wi-Fi address. " +
                "Join your home Wi-Fi and reopen this tab."))
        } else if (on && url != null) {
            c.addView(spacer(10))
            c.addView(text("Scan with the other device's camera", 15f, bold = true)
                .apply { gravity = Gravity.CENTER })
            val qrUrl = "$url?pin=${server.sessions.pin}"
            Qr.encode(qrUrl)?.let { matrix ->
                c.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER
                    background = rounded(Color.WHITE, 20, pal.border)
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = dp(12); bottomMargin = dp(6)
                    }
                    addView(ImageView(this@MainActivity).apply {
                        setImageBitmap(qrBitmap(matrix, dp(228)))
                        layoutParams = LinearLayout.LayoutParams(dp(228), dp(228))
                        contentDescription = "QR code to connect to ${deviceName()}. " +
                            "The address and PIN below do the same job."
                    })
                    if (animationsOn()) {
                        alpha = 0f
                        animate().alpha(1f).setDuration(260).start()
                    }
                })
            }
            c.addView(caption("…or open this address in their browser:")
                .apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
            val urlRow = row().apply { gravity = Gravity.CENTER }
            urlRow.addView(text(url, 16f, bold = true).apply {
                setTextIsSelectable(true)
                layoutParams = LinearLayout.LayoutParams(-2, -2)
            })
            urlRow.addView(iconButton("copy", "Copy address") {
                copyToClipboard("Share GX6 address", url, "Address copied")
            })
            c.addView(urlRow)
            c.addView(caption("PIN, if asked:").apply {
                gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0)
            })
            val pinRow = row().apply { gravity = Gravity.CENTER }
            pinRow.addView(text(server.sessions.pin.chunked(3).joinToString("  "),
                36f, bold = true).apply {
                letterSpacing = 0.08f
                contentDescription = "PIN ${server.sessions.pin.toCharArray().joinToString(" ")}"
            })
            pinRow.addView(iconButton("copy", "Copy PIN") {
                copyToClipboard("Share GX6 PIN", server.sessions.pin, "PIN copied")
            })
            c.addView(pinRow)
            c.addView(caption(
                "Session lasts ${ShareConst.SESSION_MINUTES} minutes. Keep Share GX6 " +
                "open while receiving. Trusted home Wi-Fi only — never public Wi-Fi.")
                .apply { gravity = Gravity.CENTER })
        }
        c.addView(divider())
        c.addView(switchRow("Auto-accept files",
            "Save incoming files without an approval tap. Off is safer.",
            autoAccept()) { checked ->
            prefs.edit().putBoolean("autoAccept", checked).apply()
        })
        statusView = caption("").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        c.addView(statusView)
        content.addView(c)

        if (lastReceivedText.isNotBlank()) {
            val t = card()
            t.addView(heading("Last text received", 17f))
            t.addView(text(lastReceivedText, 15f).apply {
                setTextIsSelectable(true); setPadding(0, dp(8), 0, 0)
            })
            t.addView(button("Copy text", "secondary") {
                copyToClipboard("Share GX6", lastReceivedText, "Copied")
            })
            content.addView(t)
        }

        val s = card()
        s.addView(heading("Share for download", 17f))
        s.addView(caption("Connected devices can download these from the web page.")
            .apply { setPadding(0, dp(4), 0, dp(4)) })
        if (picking == REQ_PICK_SHARED) {
            s.addView(loadingRow("Adding files…"))
        } else if (sharedFiles.isEmpty()) {
            s.addView(emptyState("share", "Nothing shared yet",
                "Pick files and they appear on the web page for download."))
        } else {
            for (f in ArrayList(sharedFiles)) {
                s.addView(fileRow(f.name, f.file.length()) {
                    sharedFiles.remove(f); showTab("receive", animate = false)
                })
            }
        }
        s.addView(button("Pick files to share", "secondary") { pickFiles(REQ_PICK_SHARED) })
        if (sharedFiles.isNotEmpty()) {
            s.addView(button("Stop sharing these files", "danger") {
                sharedFiles.clear(); showTab("receive", animate = false)
            })
        }
        val textField = field("Text on the web page", "Type text to show connected devices",
            sharedTextDraft) { sharedTextDraft = it }
        s.addView(textField.root)
        s.addView(button("Share this text", "secondary") {
            sharedTextValue = textField.edit.text.toString()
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
        tipCard("send", "Same Wi-Fi, PIN from the other phone",
            "Open Share GX6 on the receiving phone, tap Start receiving, " +
            "then type its 6-digit PIN here. Sends are SHA-256 verified."
        )?.let { content.addView(it) }

        if (Discovery.localIpv4() == null) {
            content.addView(banner("warn", "No Wi-Fi connection found",
                "Join the same home Wi-Fi as the receiving device, then search again.",
                "Try again") { showTab("send", animate = false) })
        }
        sendBanner?.let { (kind, title, msg) ->
            content.addView(banner(kind, title, msg))
        }

        val c = card()
        c.addView(heading("What are you sending?", 18f))
        if (picking == REQ_PICK_SEND) {
            c.addView(loadingRow("Adding files…"))
        } else if (sendFiles.isEmpty()) {
            c.addView(emptyState("file", "No files picked yet",
                "Original quality, no compression. Interrupted sends restart from the beginning."))
        } else {
            for (f in ArrayList(sendFiles)) {
                c.addView(fileRow(f.name, f.file.length()) {
                    sendFiles.remove(f); showTab("send", animate = false)
                })
            }
        }
        c.addView(button("Pick photos / files") { pickFiles(REQ_PICK_SEND) })
        if (sendFiles.isNotEmpty()) {
            c.addView(button("Clear picked files", "secondary") {
                sendFiles.clear(); showTab("send", animate = false)
            })
        }
        val textField = field("Text to send (optional)", "…or type text to send",
            sendTextDraft) { sendTextDraft = it }
        c.addView(textField.root)
        if (sending) {
            c.addView(spacer(12))
            val progHead = row()
            progHead.addView(text("Sending…", 14f, bold = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            progressPctView = text("0%", 14f, bold = true, color = pal.primary)
            progHead.addView(progressPctView)
            c.addView(progHead)
            progressView = ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal).apply {
                max = 100; progress = lastProgress
                layoutParams = LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(8) }
                contentDescription = "Send progress"
            }
            c.addView(progressView)
            statusView = caption("").apply {
                setPadding(0, dp(8), 0, 0)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            c.addView(statusView)
            c.addView(button("Cancel send", "danger") { cancelSend.set(true) })
        }
        content.addView(c)

        val d = card()
        d.addView(heading("Devices on your Wi-Fi", 17f))
        val now = System.currentTimeMillis()
        val fresh = synchronized(discovered) {
            discovered.values.filter { now - it.lastSeenMs < 30_000 }
        }
        val pinField = field("PIN", "6-digit PIN on the receiving phone", pinDraft,
            helper = "Shown under the QR code on the other phone.", numeric = true) { pinDraft = it }
        if (searching) {
            d.addView(loadingRow("Searching your Wi-Fi…"))
        } else if (fresh.isEmpty()) {
            d.addView(emptyState("search", "No devices found yet",
                "On the other Android phone, open Share GX6 and tap Start " +
                "receiving. For iPhone or PC, use the Receive tab QR instead.",
                "Search again") { searchDevices() })
        } else {
            for (device in fresh) {
                val r = row().apply {
                    minimumHeight = dp(64)
                    setPadding(0, dp(8), 0, dp(8))
                }
                r.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER
                    background = rounded(pal.primarySoft, 14)
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                        .apply { rightMargin = dp(12) }
                    addView(GxIcon(this@MainActivity, "download", pal.primary).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                })
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                texts.addView(text(device.name, 16f, bold = true))
                texts.addView(caption(device.host))
                r.addView(texts)
                r.addView(inlineButton("Send") {
                    val pin = pinField.edit.text.toString().trim()
                    if (pin.length != 6) {
                        pinField.setError("Type the 6-digit PIN from ${device.name}.")
                        pinField.edit.requestFocus()
                    } else {
                        pinField.setError(null)
                        sendTo(device.host, device.port, device.name, pin,
                            textField.edit.text.toString())
                    }
                }.apply { contentDescription = "Send to ${device.name}" })
                d.addView(r)
            }
            d.addView(button("Search again", "secondary") { searchDevices() })
        }
        d.addView(pinField.root)
        content.addView(d)

        val m = card()
        m.addView(heading("Send by address", 17f))
        m.addView(caption("If the device does not appear above, type its address and PIN.")
            .apply { setPadding(0, dp(4), 0, 0) })
        val hostField = field("Address", "e.g. 192.168.1.46", hostDraft) { hostDraft = it }
        val manualPinField = field("PIN", "6-digit PIN", manualPinDraft, numeric = true) {
            manualPinDraft = it
        }
        val recents = prefs.getStringSet("recentDevices", emptySet()) ?: emptySet()
        for (recent in recents.sorted()) {
            val host = recent.substringBefore('|')
            val name = recent.substringAfter('|', host)
            m.addView(settingRow(name, host) {
                hostDraft = host
                hostField.edit.setText(host)
                hostField.setError(null)
            })
        }
        m.addView(hostField.root); m.addView(manualPinField.root)
        m.addView(button("Send to this address") {
            val host = hostField.edit.text.toString().trim()
                .removePrefix("http://").removePrefix("https://")
                .substringBefore('/').substringBefore(':')
            val pin = manualPinField.edit.text.toString().trim()
            when {
                host.isBlank() -> {
                    hostField.setError("Type the other device's address.")
                    hostField.edit.requestFocus()
                }
                pin.length != 6 -> {
                    manualPinField.setError("Type the 6-digit PIN from the receiving phone.")
                    manualPinField.edit.requestFocus()
                }
                else -> {
                    hostField.setError(null); manualPinField.setError(null)
                    sendTo(host, ShareConst.HTTP_PORT, host, pin,
                        textField.edit.text.toString())
                }
            }
        })
        content.addView(m)
    }

    private fun searchDevices() {
        searching = true
        discovery.query()
        showTab("send", animate = false)
        content.postDelayed({
            searching = false
            refreshIfIdle("send")
        }, 1600)
    }

    private fun pickFiles(request: Int) {
        picking = request
        showTab(currentTab, animate = false)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try {
            startActivityForResult(intent, request)
        } catch (e: Exception) {
            picking = 0
            toast("No file picker available: ${e.message}")
            showTab(currentTab, animate = false)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) {
            picking = 0
            showTab(currentTab, animate = false)
            return
        }
        val uris = ArrayList<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        Thread {
            val picked = uris.mapNotNull { copyIn(it) }
            runOnUiThread {
                picking = 0
                when (requestCode) {
                    REQ_PICK_SEND -> { sendFiles.addAll(picked); showTab("send", animate = false) }
                    REQ_PICK_SHARED -> { sharedFiles.addAll(picked); showTab("receive", animate = false) }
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
                        sharedTextDraft = text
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
                showTab("send", animate = false)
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
        lastProgress = 0
        sendBanner = null
        showTab("send", animate = false)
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
                sendBanner = when {
                    cancelSend.get() -> Triple("warn", "Send cancelled",
                        "Nothing was saved on the other device.")
                    allOk -> Triple("ok", "Sent to $deviceLabel",
                        "SHA-256 verified. Files arrived at original quality.")
                    else -> Triple("error", "Send failed",
                        "Check both devices are on the same Wi-Fi, receiving " +
                        "is on, and the PIN is right. Then try again.")
                }
                setStatus(sendBanner!!.second)
            } finally {
                sending = false
                runOnUiThread { refreshIfIdle("send") }
            }
        }.start()
    }

    private fun setStatus(msg: String) = runOnUiThread { statusView?.text = msg }
    private fun showProgress(pct: Int) = runOnUiThread {
        lastProgress = pct
        progressView?.progress = pct
        progressPctView?.text = "$pct%"
    }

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
        val entries = HistoryCodec.decode(prefs.getString("history", "") ?: "")
        val c = card()
        c.addView(heading("Transfer history", 18f))
        if (entries.isEmpty()) {
            c.addView(emptyState("history", "Nothing sent or received yet",
                "Your transfers will appear here with the device, file and time.",
                "Go to Receive") { showTab("receive") })
        } else {
            val fmt = java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault())
            for ((i, e) in entries.withIndex()) {
                if (i > 0) c.addView(divider())
                val incoming = e.direction == "in"
                val r = row(gravityCenter = false).apply {
                    minimumHeight = dp(56)
                    setPadding(0, dp(10), 0, dp(10))
                    contentDescription = "${if (e.ok) "Completed" else "Failed"}. " +
                        "${if (incoming) "Received from" else "Sent to"} ${e.device}. " +
                        "${e.name}, ${humanSize(e.sizeBytes)}, ${fmt.format(java.util.Date(e.timeMs))}"
                }
                r.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER
                    background = rounded(if (e.ok) pal.okSoft else pal.dangerSoft, 14)
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                        .apply { rightMargin = dp(12) }
                    addView(GxIcon(this@MainActivity,
                        if (incoming) "download" else "upload",
                        if (e.ok) pal.ok else pal.danger).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                })
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
                texts.addView(text(
                    "${if (incoming) "Received from" else "Sent to"} ${e.device}",
                    15f, bold = true))
                texts.addView(caption(
                    "${e.name} · ${humanSize(e.sizeBytes)} · ${fmt.format(java.util.Date(e.timeMs))}"))
                r.addView(texts)
                r.addView(text(if (e.ok) "Done" else "Failed", 12f, bold = true,
                    color = if (e.ok) pal.ok else pal.danger).apply {
                    background = rounded(if (e.ok) pal.okSoft else pal.dangerSoft, 9)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                c.addView(r)
            }
            c.addView(button("Clear history", "danger") {
                AlertDialog.Builder(this)
                    .setTitle("Clear transfer history?")
                    .setMessage("This only clears the list on this phone. " +
                        "Files you sent or received stay where they are.")
                    .setPositiveButton("Clear") { _, _ ->
                        prefs.edit().remove("history").apply()
                        showTab("history", animate = false)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            })
        }
        content.addView(c)
    }

    private fun buildSettings() {
        // Appearance
        val look = card()
        look.addView(heading("Appearance", 17f))
        look.addView(caption("Follow your phone, or pick a theme for Share GX6.")
            .apply { setPadding(0, dp(4), 0, dp(12)) })
        val mode = prefs.getString("appearance", "system") ?: "system"
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(pal.surface2, 14, pal.border)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        for ((value, label) in listOf("system" to "System", "light" to "Light", "dark" to "Dark")) {
            val selected = mode == value
            seg.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                minHeight = dp(48); minimumHeight = dp(48)
                setTextColor(if (selected) pal.onPrimary else pal.muted)
                background = pressable(
                    rounded(if (selected) pal.primary else Color.TRANSPARENT, 11),
                    if (pal.dark) Color.argb(40, 255, 255, 255) else Color.argb(24, 0, 0, 0))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                contentDescription = "$label theme${if (selected) ", selected" else ""}"
                setOnClickListener {
                    if (mode != value) {
                        prefs.edit().putString("appearance", value).apply()
                        buildUi()
                    }
                }
            })
        }
        look.addView(seg)
        content.addView(look)

        // This device
        val c = card()
        c.addView(heading("This device", 17f))
        val nameField = field("Device name", "Shown to other devices", deviceName(),
            helper = "Other devices see this name when they connect.")
        c.addView(nameField.root)
        c.addView(button("Save name", "secondary") {
            val name = nameField.edit.text.toString().trim().take(60)
            if (name.isBlank()) {
                nameField.setError("Type a name for this device.")
            } else {
                nameField.setError(null)
                prefs.edit().putString("deviceName", name).apply()
                toast("Saved — other devices will see \"$name\"")
            }
        })
        c.addView(divider())
        c.addView(switchRow("Auto-accept files",
            "Save incoming files without an approval tap. Off is safer.",
            autoAccept()) { checked ->
            prefs.edit().putBoolean("autoAccept", checked).apply()
        })
        c.addView(divider())
        c.addView(settingRow("New PIN", "Ends current sessions and makes a fresh PIN") {
            val pin = server.sessions.regeneratePin()
            toast("New PIN: $pin")
            showTab("receive")
        })
        c.addView(settingRow("Show tips again", "Bring back the one-time tips") {
            prefs.edit().remove("tip_receive_done").remove("tip_send_done").apply()
            sessionDismissedTips.clear()
            toast("Tips will show again")
        })
        content.addView(c)

        // Updates
        val u = card()
        u.addView(heading("Updates", 17f))
        u.addView(caption("Share GX6 version $VERSION · free and unlimited")
            .apply { setPadding(0, dp(4), 0, 0) })
        if (updateStatus.isNotBlank()) {
            u.addView(caption(updateStatus).apply {
                setPadding(0, dp(6), 0, 0)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
        }
        u.addView(button("Check for updates") { maybeCheckUpdates(manual = true) })
        u.addView(button("What's new in $VERSION", "secondary") { showWhatsNew() })
        content.addView(u)

        // About
        val a = card()
        a.addView(heading("About", 17f))
        a.addView(text("Share GX6 by GeniusX6 (Adhip Pandey)", 15f, bold = true)
            .apply { setPadding(0, dp(8), 0, 0) })
        a.addView(caption("Same app, new name: Share GX6 was GX6 Share in " +
            "v1.0 — your settings and data stay.")
            .apply { setPadding(0, dp(4), 0, 0) })
        a.addView(caption("Free and unlimited. No account, no cloud, no ads, " +
            "no analytics, no tracking. Files go device-to-device on your Wi-Fi.")
            .apply { setPadding(0, dp(4), 0, dp(6)) })
        a.addView(divider())
        a.addView(settingRow("Safety & privacy", "Plain HTTP on local Wi-Fi, PIN, approval") {
            infoDialog("Safety & privacy",
                "Share GX6 uses plain HTTP on your local network, protected by " +
                "a 6-digit PIN, expiring sessions, lockout after wrong PINs, " +
                "and your approval before anything is saved.\n\n" +
                "That is right for trusted home Wi-Fi. Do not use it on " +
                "public or shared Wi-Fi. Encrypted transport is on the " +
                "roadmap — this app never claims encryption it does not have.\n\n" +
                "Keep Share GX6 open while receiving. Interrupted sends " +
                "restart from the beginning.")
        })
        a.addView(settingRow("Permissions", "Only what local sharing needs") {
            infoDialog("Permissions",
                "Internet, network state and Wi-Fi state: run the local " +
                "server and find Share GX6 devices on your Wi-Fi.\n\n" +
                "Install unknown apps (optional, revocable): only so the " +
                "in-app updater can offer Android's install prompt.\n\n" +
                "Files come from the Android system picker. Share GX6 " +
                "never scans your photos, contacts or messages.")
        })
        a.addView(settingRow("Licences", "MIT, plus the Kotlin standard library") {
            showLicences()
        })
        a.addView(divider())
        a.addView(caption(
            "Independent app by GeniusX6 (Adhip Pandey), not affiliated with " +
            "or endorsed by Apple, Samsung or Google. Other product names " +
            "belong to their owners and are mentioned only to describe compatibility.")
            .apply { setPadding(0, dp(8), 0, 0) })
        a.addView(caption("More free GX6 apps: GX6 Find, GX6 Remote, GX6 Cam, " +
            "GX6 Sound, GX6 Sentinel, GX6 Turbo — github.com/Geniusx6techtips")
            .apply { setPadding(0, dp(6), 0, 0) })
        content.addView(a)
    }

    private fun infoDialog(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showWhatsNew() {
        infoDialog("What's new in Share GX6 $VERSION",
            "Same app, new name: Share GX6 (was GX6 Share). " +
            "Your settings and data stay.\n\n" +
            "A polished, professional refresh:\n\n" +
            "• New GX design — consistent app bar, cards, buttons and spacing\n" +
            "• Light, dark and system themes (Settings → Appearance)\n" +
            "• Clear loading, empty, offline and error states\n" +
            "• One-time tips you can dismiss for good\n" +
            "• Bigger touch targets and better screen-reader support\n" +
            "• Tidier Settings, About and Licences\n" +
            "• The browser page other devices see is polished too\n\n" +
            "Everything from 1.0 still works the same: QR + PIN receiving, " +
            "SHA-256 verified sends, approval before saving, history and " +
            "in-app updates.")
    }

    private fun showLicences() {
        infoDialog("Licences",
            "Share GX6 is MIT licensed.\n" +
            "Copyright (c) 2026 GeniusX6 (Adhip Pandey).\n\n" +
            "Bundled: Kotlin standard library, Copyright JetBrains s.r.o. " +
            "and Kotlin contributors, Apache License 2.0 " +
            "(apache.org/licenses/LICENSE-2.0). Full texts in " +
            "THIRD-PARTY-LICENSES.md in the source repository.\n\n" +
            "No other third-party libraries. All icons and artwork in " +
            "Share GX6 are original.")
    }

    // ---------------- updater ----------------

    private fun maybeCheckUpdates(manual: Boolean) {
        val now = System.currentTimeMillis()
        val last = prefs.getLong("lastUpdateCheck", 0)
        if (!manual && now - last < 6 * 60 * 60 * 1000L) return
        prefs.edit().putLong("lastUpdateCheck", now).apply()
        if (manual) { updateStatus = "Checking for updates…"; refreshIfIdle("settings") }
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
                    if (manual) runOnUiThread { updateStatus = "Could not check right now — check your internet connection and try again."; refreshIfIdle("settings") }
                    return@Thread
                }
                val json = conn.inputStream.bufferedReader().readText()
                val release = UpdateLogic.parseRelease(json)
                runOnUiThread {
                    when {
                        release == null ->
                            if (manual) { updateStatus = "Could not read the latest release info."; refreshIfIdle("settings") }
                        UpdateLogic.isNewer(release.version, VERSION) -> promptUpdate(release)
                        manual -> { updateStatus = "Share GX6 $VERSION is up to date."; refreshIfIdle("settings") }
                    }
                }
            } catch (e: Exception) {
                if (manual) runOnUiThread { updateStatus = "Could not check right now — check your internet connection and try again."; refreshIfIdle("settings") }
            }
        }.start()
    }

    private fun promptUpdate(release: ReleaseInfo) {
        val notes = UpdateLogic.notesSummary(release.notes)
        AlertDialog.Builder(this)
            .setTitle("Share GX6 ${release.version} is available")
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
                .setTitle("Allow installs from Share GX6")
                .setMessage(
                    "Android needs your permission for Share GX6 to install its " +
                    "own update. Turn on \"Allow from this source\", come back, " +
                    "and tap Check for updates again.")
                .setPositiveButton("Open settings") { _, _ ->
                    try {
                        startActivity(Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")))
                    } catch (e: Exception) {
                        toast("Open Settings → Apps → Share GX6 → Install unknown apps")
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val progress = AlertDialog.Builder(this)
            .setTitle("Downloading Share GX6 ${release.version}")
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

/** Original GX line icons, drawn in code — no third-party artwork. */
private class GxIcon(context: Context, private val kind: String, color: Int) : View(context) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        paint.strokeWidth = w * 0.09f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            canvas.drawLine(x1 * w, y1 * h, x2 * w, y2 * h, paint)
        fun circle(cx: Float, cy: Float, r: Float) =
            canvas.drawCircle(cx * w, cy * h, r * w, paint)
        fun rect(l: Float, t: Float, r: Float, b: Float, rad: Float = 0.08f) =
            canvas.drawRoundRect(l * w, t * h, r * w, b * h, rad * w, rad * w, paint)
        when (kind) {
            "download" -> {
                line(0.5f, 0.12f, 0.5f, 0.58f)
                line(0.3f, 0.4f, 0.5f, 0.6f); line(0.7f, 0.4f, 0.5f, 0.6f)
                line(0.16f, 0.72f, 0.16f, 0.86f); line(0.16f, 0.86f, 0.84f, 0.86f)
                line(0.84f, 0.86f, 0.84f, 0.72f)
            }
            "upload" -> {
                line(0.5f, 0.6f, 0.5f, 0.14f)
                line(0.3f, 0.34f, 0.5f, 0.14f); line(0.7f, 0.34f, 0.5f, 0.14f)
                line(0.16f, 0.72f, 0.16f, 0.86f); line(0.16f, 0.86f, 0.84f, 0.86f)
                line(0.84f, 0.86f, 0.84f, 0.72f)
            }
            "history" -> {
                circle(0.5f, 0.5f, 0.36f)
                line(0.5f, 0.5f, 0.5f, 0.3f); line(0.5f, 0.5f, 0.66f, 0.58f)
            }
            "settings" -> {
                line(0.14f, 0.3f, 0.86f, 0.3f); circle(0.64f, 0.3f, 0.1f)
                line(0.14f, 0.55f, 0.86f, 0.55f); circle(0.34f, 0.55f, 0.1f)
                line(0.14f, 0.8f, 0.86f, 0.8f); circle(0.56f, 0.8f, 0.1f)
            }
            "file" -> {
                rect(0.24f, 0.1f, 0.76f, 0.9f)
                line(0.38f, 0.38f, 0.62f, 0.38f)
                line(0.38f, 0.55f, 0.62f, 0.55f)
                line(0.38f, 0.72f, 0.54f, 0.72f)
            }
            "share" -> {
                circle(0.26f, 0.5f, 0.11f); circle(0.74f, 0.24f, 0.11f)
                circle(0.74f, 0.76f, 0.11f)
                line(0.36f, 0.44f, 0.64f, 0.3f); line(0.36f, 0.56f, 0.64f, 0.7f)
            }
            "search" -> {
                circle(0.44f, 0.44f, 0.28f)
                line(0.65f, 0.65f, 0.86f, 0.86f)
            }
            "copy" -> {
                rect(0.34f, 0.34f, 0.86f, 0.86f)
                line(0.66f, 0.34f, 0.66f, 0.16f); line(0.66f, 0.16f, 0.16f, 0.16f)
                line(0.16f, 0.16f, 0.16f, 0.66f); line(0.16f, 0.66f, 0.34f, 0.66f)
            }
            "x" -> {
                line(0.28f, 0.28f, 0.72f, 0.72f); line(0.72f, 0.28f, 0.28f, 0.72f)
            }
            "chevron" -> {
                line(0.38f, 0.24f, 0.64f, 0.5f); line(0.64f, 0.5f, 0.38f, 0.76f)
            }
            "check" -> {
                line(0.2f, 0.54f, 0.42f, 0.74f); line(0.42f, 0.74f, 0.8f, 0.28f)
            }
            "alert" -> {
                line(0.5f, 0.16f, 0.86f, 0.8f); line(0.86f, 0.8f, 0.14f, 0.8f)
                line(0.14f, 0.8f, 0.5f, 0.16f)
                line(0.5f, 0.42f, 0.5f, 0.62f)
                canvas.drawCircle(0.5f * w, 0.71f * h, w * 0.035f,
                    android.graphics.Paint(paint).apply {
                        style = android.graphics.Paint.Style.FILL
                    })
            }
            else -> { // info
                circle(0.5f, 0.5f, 0.36f)
                line(0.5f, 0.46f, 0.5f, 0.68f)
                canvas.drawCircle(0.5f * w, 0.33f * h, w * 0.04f,
                    android.graphics.Paint(paint).apply {
                        style = android.graphics.Paint.Style.FILL
                    })
            }
        }
    }
}
