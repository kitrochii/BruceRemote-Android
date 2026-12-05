// SPDX-License-Identifier: AGPL-3.0-only
@file:Suppress("DEPRECATION")
package computer.bruce.remote

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import computer.bruce.remote.ble.BruceBle
import computer.bruce.remote.mirror.MirrorView
import computer.bruce.remote.mirror.TftRenderer
import computer.bruce.remote.protocol.*
import computer.bruce.remote.protocol.Display
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), BruceBle.Listener {
    private val bg = Color.rgb(14, 12, 20)
    private val panel = Color.rgb(27, 23, 36)
    private val purple = Color.rgb(180, 138, 255)
    private val muted = Color.rgb(164, 153, 180)
    private val ink = Color.rgb(242, 235, 255)
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var ble: BruceBle
    private val renderer = TftRenderer()
    private var foreground = false
    private var selectedTab = 0
    private var state = BruceBle.State.IDLE
    private var streaming = false
    private var mirrorGeneration = 0
    private var mirror: MirrorView? = null
    private var frame: AspectFrame? = null
    private lateinit var status: TextView
    private lateinit var connect: Button
    private lateinit var body: LinearLayout
    private var errorView: TextView? = null
    private var logView: TextView? = null
    private var logScroll: ScrollView? = null
    private val connectedControls = ArrayList<View>()
    private val lines = ArrayDeque<String>()
    private var scanDialog: AlertDialog? = null
    private var scanList: LinearLayout? = null
    private var scanMessage: TextView? = null
    private val found = linkedMapOf<String, BruceBle.Device>()
    private var pendingScreenshot: Bitmap? = null
    private var lastError: String? = null
    private val logUpdate = Runnable { renderLog() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ble = BruceBle(applicationContext, this)
        selectedTab = savedInstanceState?.getInt("tab") ?: 0
        buildUi()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tab", selectedTab)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        if (selectedTab == 0 && ble.ready) startMirror()
    }

    override fun onStop() {
        foreground = false
        stopMirror()
        scanDialog?.dismiss()
        ble.stopScan()
        super.onStop()
    }

    override fun onDestroy() {
        stopMirror()
        ble.disconnect()
        ui.removeCallbacksAndMessages(null)
        pendingScreenshot?.recycle()
        io.shutdown()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scanDialog?.dismiss()
        buildUi()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun label(text: String, size: Float = 14f, color: Int = ink) =
        TextView(this).apply { this.text = text; textSize = size; setTextColor(color) }
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun horizontal() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun shape(color: Int = panel, radius: Int = 16, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            stroke?.let { setStroke(dp(1), it) }
        }

    private fun button(text: String, primary: Boolean = false, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            setTextColor(if (primary) bg else ink)
            background = shape(if (primary) purple else panel, 12)
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            stateListAnimator = null
            setOnClickListener { action() }
        }

    private fun needsConnection(view: View): View {
        connectedControls += view
        view.isEnabled = ble.ready
        view.alpha = if (ble.ready) 1f else 0.4f
        return view
    }

    private fun LinearLayout.addGap(height: Int = 12) {
        addView(View(this@MainActivity), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun buildUi() {
        connectedControls.clear()
        mirror = null
        frame = null
        logView = null
        logScroll = null
        window.statusBarColor = bg
        window.navigationBarColor = bg
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val root = vertical().apply { setBackgroundColor(bg); setPadding(dp(18), dp(10), dp(18), dp(8)) }
        setContentView(root)
        val header = horizontal()
        val brand = vertical()
        brand.addView(label("BRUCE", 28f, purple).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            letterSpacing = 0.18f
        })
        header.addView(brand, if (landscape) LinearLayout.LayoutParams(-2, -2)
            else LinearLayout.LayoutParams(0, -2, 1f))
        connect = button(getString(if (ble.ready) R.string.disconnect else R.string.connect), true) {
            if (state in listOf(BruceBle.State.READY, BruceBle.State.CONNECTING, BruceBle.State.DISCOVERING)) {
                stopMirror()
                // Give display stop a chance to reach the radio before closing GATT.
                ui.postDelayed({ ble.disconnect() }, 180)
            } else requestScan()
        }
        root.addView(header)
        status = label(stateLabel(), 12f, muted).apply { setPadding(0, dp(8), 0, dp(6)) }
        root.addView(status)
        errorView = label(lastError.orEmpty(), 12f, Color.rgb(255, 171, 171)).apply {
            visibility = if (lastError == null) View.GONE else View.VISIBLE
            setPadding(0, dp(4), 0, dp(8))
            setOnClickListener { lastError = null; visibility = View.GONE }
        }
        root.addView(errorView)
        body = vertical()
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = horizontal().apply { if (!landscape) setPadding(0, dp(8), 0, 0) }
        listOf(R.string.tab_remote, R.string.tab_terminal, R.string.tab_device).forEachIndexed { index, text ->
            nav.addView(button(getString(text), selectedTab == index) {
                if (selectedTab != index) {
                    if (selectedTab == 0) stopMirror()
                    selectedTab = index
                    buildUi()
                    if (index == 0 && ble.ready && foreground) startMirror()
                }
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
        if (landscape) {
            header.addView(nav, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            })
        } else {
            root.addView(nav)
        }
        header.addView(connect)
        when (selectedTab) { 0 -> buildRemote(); 1 -> buildTerminal(); else -> buildDevice() }
    }

    private fun buildRemote() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val compactPortrait = !landscape && resources.configuration.screenHeightDp < 540
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = if (landscape) horizontal() else vertical()
        scroll.addView(content)
        body.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        val display = vertical()
        val chassis = vertical().apply {
            background = shape(Color.rgb(38, 29, 51), 18, purple)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        mirror = MirrorView(this, renderer).apply {
            placeholder = getString(when {
                !ble.ready -> R.string.mirror_disconnected
                streaming -> R.string.mirror_waiting
                else -> R.string.mirror_stalled
            })
        }
        frame = AspectFrame(this).apply {
            ratio = renderer.bitmap.width.toFloat() / renderer.bitmap.height
            addView(mirror, android.widget.FrameLayout.LayoutParams(-1, -1))
        }
        val currentFrame = frame
        body.addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
            // Reserve room for the action row and, in portrait, the D-pad below it.
            val reserved = when {
                landscape -> 78
                compactPortrait -> 248
                else -> 310
            }
            val limit = (bottom - top - dp(reserved)).coerceAtLeast(dp(if (landscape) 32 else 72))
            view.post {
                currentFrame?.heightLimit = limit
                currentFrame?.requestLayout()
            }
        }
        chassis.addView(frame, LinearLayout.LayoutParams(-1, -2))
        display.addView(chassis)
        display.addGap(10)
        val actions = horizontal()
        val back = button(getString(R.string.back)) { press(Nav.ESCAPE, false) }.apply {
            setOnLongClickListener { press(Nav.ESCAPE, true); true }
        }
        val refresh = button(getString(R.string.refresh)) {
            if (renderer.operations == 0L) startMirror() else repaint()
        }
        val screenshot = button(getString(R.string.screenshot)) { saveScreenshot() }
        listOf(back, refresh, screenshot).forEachIndexed { index, action ->
            actions.addView(needsConnection(action),
                LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (index > 0) marginStart = dp(8) })
        }
        display.addView(actions)
        if (landscape) content.addView(display, LinearLayout.LayoutParams(0, -2, 1f))
        else content.addView(display, LinearLayout.LayoutParams(-1, -2))
        val controls = vertical().apply {
            gravity = Gravity.CENTER
            if (landscape) setPadding(dp(10), 0, 0, 0)
            else setPadding(0, dp(if (compactPortrait) 8 else 14), 0, dp(if (compactPortrait) 4 else 8))
        }
        val grid = android.widget.GridLayout(this).apply { columnCount = 3; rowCount = 3 }
        val keys = listOf(
            Triple(0 to 1, "▲", Nav.UP), Triple(1 to 0, "◀", Nav.PREVIOUS),
            Triple(1 to 1, "OK", Nav.SELECT), Triple(1 to 2, "▶", Nav.NEXT),
            Triple(2 to 1, "▼", Nav.DOWN)
        )
        val labels = mapOf(Nav.UP to R.string.up, Nav.DOWN to R.string.down,
            Nav.PREVIOUS to R.string.previous, Nav.NEXT to R.string.next, Nav.SELECT to R.string.select)
        for ((position, symbol, nav) in keys) {
            val key = button(symbol, nav == Nav.SELECT) { press(nav, false) }.apply {
                textSize = if (landscape) 16f else 20f
                setPadding(0, 0, 0, 0)
                isSingleLine = true
                contentDescription = getString(labels.getValue(nav))
                setOnLongClickListener { press(nav, true); true }
            }
            grid.addView(needsConnection(key), android.widget.GridLayout.LayoutParams().apply {
                rowSpec = android.widget.GridLayout.spec(position.first)
                columnSpec = android.widget.GridLayout.spec(position.second)
                width = dp(when {
                    landscape -> 40
                    compactPortrait -> 48
                    else -> 64
                })
                height = width
                val margin = dp(when {
                    landscape -> 1
                    compactPortrait -> 2
                    else -> 3
                })
                setMargins(margin, margin, margin, margin)
            })
        }
        controls.addView(grid, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER })
        content.addView(controls, LinearLayout.LayoutParams(if (landscape) dp(150) else -1, -2))
    }

    private fun press(nav: Nav, long: Boolean) {
        if (!ble.ready) return
        window.decorView.performHapticFeedback(if (long) HapticFeedbackConstants.LONG_PRESS
            else HapticFeedbackConstants.KEYBOARD_TAP)
        ble.send(if (long) nav.held() else nav, false)
    }

    private fun buildTerminal() {
        body.addView(label(getString(R.string.terminal_title), 22f))
        body.addGap(12)
        val shortcuts = horizontal()
        Diagnostic.entries.forEach { command ->
            shortcuts.addView(needsConnection(button(command.line) { ble.send(command) }),
                LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(4) })
        }
        body.addView(shortcuts)
        body.addGap(8)
        addLog(body, true)
        body.addGap(8)
        val row = horizontal()
        val input = EditText(this).apply {
            hint = getString(R.string.command_hint)
            setHintTextColor(muted); setTextColor(ink)
            textSize = 14f
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        fun submit() {
            if (!ble.ready) return
            if (ble.send(Raw(input.text.toString()))) input.text.clear()
            else toast(R.string.invalid_command)
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) { submit(); true } else false
        }
        row.addView(needsConnection(input), LinearLayout.LayoutParams(0, dp(52), 1f))
        row.addView(needsConnection(button(getString(R.string.send), true) { submit() }))
        body.addView(row)
        body.addView(button(getString(R.string.clear)) { lines.clear(); renderLog() },
            LinearLayout.LayoutParams(-1, dp(40)))
    }

    private fun buildDevice() {
        val scroll = ScrollView(this)
        val content = vertical()
        scroll.addView(content)
        body.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        content.addView(label(getString(R.string.device_title), 24f))
        content.addGap(20)
        content.addView(label(getString(R.string.diagnostics), 11f, purple))
        listOf(R.string.device_info to Diagnostic.INFO, R.string.memory to Diagnostic.MEMORY,
            R.string.uptime to Diagnostic.UPTIME, R.string.clock to Diagnostic.DATE).forEach { (text, cmd) ->
            content.addGap(7)
            content.addView(needsConnection(button("${getString(text)}  →") { ble.send(cmd) }),
                LinearLayout.LayoutParams(-1, dp(48)))
        }
        content.addGap(12)
        addLog(content, false)
        content.addGap(20)
        content.addView(label(getString(R.string.power), 11f, purple))
        listOf(R.string.reboot to Power.REBOOT, R.string.sleep to Power.SLEEP, R.string.power_off to Power.OFF)
            .forEach { (title, cmd) ->
                content.addGap(7)
                content.addView(needsConnection(button(getString(title)) {
                    AlertDialog.Builder(this).setTitle(title)
                        .setMessage(getString(R.string.confirm_power, cmd.line))
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.confirm) { _, _ -> ble.send(cmd) }.show()
                }), LinearLayout.LayoutParams(-1, dp(48)))
            }
        content.addGap(24)
        content.addView(label(getString(R.string.about), 12f, muted))
        content.addGap(8)
        content.addView(button(getString(R.string.source)) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/BruceDevices/App-IOS"))) }
            catch (_: android.content.ActivityNotFoundException) { }
        })
    }

    private fun addLog(parent: LinearLayout, weighted: Boolean) {
        logView = label("", 12f, ink).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        logScroll = ScrollView(this).apply {
            background = shape(panel, 12)
            addView(logView)
        }
        parent.addView(logScroll, if (weighted) LinearLayout.LayoutParams(-1, 0, 1f)
            else LinearLayout.LayoutParams(-1, dp(200)))
        renderLog()
    }

    private fun renderLog() {
        logView?.text = if (lines.isEmpty()) getString(R.string.empty_terminal) else lines.joinToString("\n")
        logScroll?.post { logScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onText(line: String) {
        lines.addLast(line)
        while (lines.size > 300) lines.removeFirst()
        ui.removeCallbacks(logUpdate)
        ui.postDelayed(logUpdate, 80)
    }

    private fun stateLabel(): String = when (state) {
        BruceBle.State.SCANNING -> getString(R.string.state_scanning)
        BruceBle.State.CONNECTING -> getString(R.string.state_connecting)
        BruceBle.State.DISCOVERING -> getString(R.string.state_discovering)
        BruceBle.State.READY -> getString(R.string.state_ready, ble.deviceName ?: "Bruce")
        else -> getString(R.string.state_idle)
    }

    override fun onState(state: BruceBle.State) {
        this.state = state
        if (!::status.isInitialized) return
        status.text = stateLabel()
        connect.text = getString(if (state in listOf(BruceBle.State.READY,
            BruceBle.State.CONNECTING, BruceBle.State.DISCOVERING)) R.string.disconnect else R.string.connect)
        connectedControls.forEach { it.isEnabled = ble.ready; it.alpha = if (ble.ready) 1f else 0.4f }
        if (state == BruceBle.State.READY) {
            lastError = null
            errorView?.visibility = View.GONE
            if (selectedTab == 0 && foreground) startMirror()
        } else if (state == BruceBle.State.DISCONNECTED) {
            mirrorGeneration++
            streaming = false
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            renderer.clear()
            mirror?.placeholder = getString(R.string.mirror_disconnected)
        }
        if (state == BruceBle.State.IDLE && found.isEmpty())
            scanMessage?.text = getString(R.string.scan_done)
    }

    override fun onError(error: BruceBle.Error) {
        val resource = when (error) {
            BruceBle.Error.PERMISSION -> R.string.error_permission
            BruceBle.Error.BLUETOOTH_OFF -> R.string.error_bluetooth
            BruceBle.Error.SCAN -> R.string.error_scan
            BruceBle.Error.CONNECTION -> R.string.error_connection
            BruceBle.Error.SERVICE -> R.string.error_service
            BruceBle.Error.SUBSCRIPTION -> R.string.error_subscription
            BruceBle.Error.WRITE -> R.string.error_write
            BruceBle.Error.TIMEOUT -> R.string.error_timeout
        }
        lastError = getString(resource)
        errorView?.text = lastError
        errorView?.visibility = View.VISIBLE
        scanMessage?.text = lastError
    }

    override fun onPackets(packets: List<TftPacket>) {
        if (!streaming || selectedTab != 0 || !foreground) return
        packets.forEach(renderer::accept)
        frame?.let {
            val ratio = renderer.bitmap.width.toFloat() / renderer.bitmap.height
            if (it.ratio != ratio) { it.ratio = ratio; it.requestLayout() }
        }
        mirror?.postInvalidateOnAnimation()
    }

    private fun later(generation: Int, delay: Long, action: () -> Unit) {
        ui.postDelayed({
            if (generation == mirrorGeneration && foreground && streaming && ble.ready) action()
        }, delay)
    }

    private fun startMirror() {
        if (!foreground || !ble.ready || selectedTab != 0) return
        val generation = ++mirrorGeneration
        streaming = true
        renderer.clear()
        mirror?.placeholder = getString(R.string.mirror_waiting)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Reset a logger left running by an interrupted/previous session.
        ble.send(Display.STOP, false)
        later(generation, 200) { ble.send(Display.START, false) }
        later(generation, 450) { repaint() }
        for (attempt in 1..2) later(generation, attempt * 3_000L) {
            if (renderer.operations == 0L) repaint()
        }
        later(generation, 9_000) {
            if (renderer.operations == 0L) mirror?.placeholder = getString(R.string.mirror_stalled)
        }
    }

    private fun stopMirror() {
        mirrorGeneration++
        if (streaming && ble.ready) ble.send(Display.STOP, false)
        streaming = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun repaint() {
        if (!ble.ready || !streaming) return
        // Same nudge as upstream. Avoid display dump (firmware stack overflow).
        ble.send(Nav.NEXT, false)
        later(mirrorGeneration, 180) { ble.send(Nav.PREVIOUS, false) }
    }

    private fun requestScan() {
        if (!ble.permitted()) {
            requestPermissions(if (Build.VERSION.SDK_INT >= 31) arrayOf(
                Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 100)
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                onError(BruceBle.Error.PERMISSION)
                return
            }
            val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            if (adapter?.isEnabled != true) {
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 101)
                return
            }
        } catch (_: SecurityException) {
            onError(BruceBle.Error.PERMISSION)
            return
        } catch (_: android.content.ActivityNotFoundException) {
            onError(BruceBle.Error.BLUETOOTH_OFF)
            return
        }
        showScanner()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 100) {
            if (ble.permitted()) requestScan() else onError(BruceBle.Error.PERMISSION)
        }
    }

    private fun showScanner() {
        found.clear()
        val content = vertical().apply { setPadding(dp(20), dp(10), dp(20), dp(10)) }
        content.addView(label(getString(R.string.scan_hint), 13f, muted))
        content.addGap()
        scanMessage = label(getString(R.string.scan_empty), 12f, purple)
        content.addView(scanMessage)
        scanList = vertical()
        content.addView(ScrollView(this).apply { addView(scanList) }, LinearLayout.LayoutParams(-1, dp(240)))
        scanDialog = AlertDialog.Builder(this).setTitle(R.string.nearby).setView(content)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.scan, null).create().apply {
                setOnDismissListener {
                    ble.stopScan()
                    scanList = null
                    scanMessage = null
                    scanDialog = null
                }
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        found.clear(); scanList?.removeAllViews()
                        scanMessage?.text = getString(R.string.scan_empty)
                        ble.scan()
                    }
                }
                show()
            }
        ble.scan()
    }

    override fun onDevice(device: BruceBle.Device) {
        found[device.address] = device
        scanMessage?.text = getString(R.string.nearby)
        scanList?.removeAllViews()
        found.values.forEach { item ->
            scanList?.addView(button("${item.name}  ·  ${item.rssi} dBm\n${item.address}") {
                scanDialog?.dismiss()
                ble.connect(item)
            }, LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(6) })
        }
    }

    private fun saveScreenshot() {
        if (renderer.operations == 0L) { toast(R.string.no_frame); return }
        pendingScreenshot?.recycle()
        pendingScreenshot = renderer.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val date = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        try {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "image/png"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_TITLE, "Bruce-$date.png")
            }, 200)
        } catch (_: android.content.ActivityNotFoundException) {
            pendingScreenshot?.recycle(); pendingScreenshot = null
            toast(R.string.save_failed)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 101 && resultCode == RESULT_OK) requestScan()
        if (requestCode != 200) return
        val bitmap = pendingScreenshot ?: return
        pendingScreenshot = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) { bitmap.recycle(); return }
        io.execute {
            val saved = try {
                contentResolver.openOutputStream(uri)?.use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                } ?: false
            } catch (_: Exception) { false }
            bitmap.recycle()
            ui.post { if (!isDestroyed) toast(if (saved) R.string.saved else R.string.save_failed) }
        }
    }

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private class AspectFrame(context: android.content.Context) : FrameLayout(context) {
        var ratio = 320f / 170f
        var heightLimit = Int.MAX_VALUE
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(minOf((width / ratio).toInt(), heightLimit), MeasureSpec.EXACTLY))
        }
    }
}
