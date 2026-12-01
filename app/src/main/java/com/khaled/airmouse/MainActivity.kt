package com.khaled.airmouse

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

class MainActivity : AppCompatActivity(), SensorEventListener {

    private val bgColor = Color.parseColor("#0B0E14")
    private val cardColor = Color.parseColor("#151A24")
    private val accentColor = Color.parseColor("#00E5A0")
    private val accentDim = Color.parseColor("#2600E5A0")
    private val borderColor = Color.parseColor("#18FFFFFF")
    private val mutedColor = Color.parseColor("#8B97AD")

    private val mainHandler = Handler(Looper.getMainLooper())
    private val udpExecutor = Executors.newSingleThreadExecutor()
    private var pingThread: Thread? = null

    private var udpSocket: DatagramSocket? = null
    private var targetHost: String = ""
    private var targetPort: Int = 5005
    @Volatile private var isConnected = false
    @Volatile private var pingRunning = false

    private var screenSocket: Socket? = null
    @Volatile private var screenRunning = false
    private var screenThread: Thread? = null

    private lateinit var sensorManager: SensorManager
    private var gyroSensor: Sensor? = null
    private var isTracking = false
    private var touchpadMode = false
    private var showScreen = false
    private var showKeyboard = false
    private var remoteGrip = true
    private var invertX = false
    private var invertY = false
    private var sensitivity = 1.4f

    private lateinit var statusDot: View
    private lateinit var statusLabel: TextView
    private lateinit var manualIpBar: LinearLayout
    private lateinit var ipEdit: EditText
    private lateinit var kbBar: LinearLayout
    private lateinit var kbEdit: EditText
    private lateinit var screenContainer: FrameLayout
    private lateinit var screenImage: ImageView
    private lateinit var screenStatus: TextView
    private lateinit var touchPadContainer: FrameLayout
    private lateinit var touchPadHint: TextView
    private lateinit var airBtnLayout: LinearLayout
    private lateinit var airTitle: TextView
    private lateinit var airSub: TextView
    private lateinit var extraControlsRow: LinearLayout
    private lateinit var extraInvertRow: LinearLayout
    private lateinit var btnScreen: Button
    private lateinit var btnMode: Button
    private lateinit var btnKb: Button
    private lateinit var btnGrip: Button
    private lateinit var btnInvX: Button
    private lateinit var btnInvY: Button
    private lateinit var sensLabel: TextView

    private val qrLauncher = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents?.trim() ?: return@registerForActivityResult
        val parsed = parseEndpoint(raw) ?: return@registerForActivityResult
        saveAndConnect(parsed.first, parsed.second)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        buildUi()

        val prefs = getSharedPreferences("airmouse_prefs", MODE_PRIVATE)
        val savedIp = prefs.getString("last_ip", "") ?: ""
        if (savedIp.isNotEmpty()) {
            ipEdit.setText(savedIp)
            connectUdp(savedIp, 5005)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopScreenStream()
        disconnectUdp()
        sensorManager.unregisterListener(this)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun roundedBg(fill: Int, stroke: Int = borderColor, radiusDp: Int = 16): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        // 1. Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(cardColor, borderColor, 16)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "AirMouse"
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        })
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF5C77"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) }
        }
        statusLabel = TextView(this).apply {
            text = "غير متصل"
            setTextColor(mutedColor)
            textSize = 12f
        }
        statusRow.addView(statusDot)
        statusRow.addView(statusLabel)
        titleCol.addView(statusRow)
        header.addView(titleCol)

        val btnIp = Button(this).apply {
            text = "IP"
            setTextColor(Color.WHITE)
            textSize = 12f
            isAllCaps = false
            background = roundedBg(Color.parseColor("#1C2333"), borderColor, 14)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(36)).apply { marginEnd = dp(8) }
            setOnClickListener {
                manualIpBar.visibility = if (manualIpBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        val btnQr = Button(this).apply {
            text = "مسح QR"
            setTextColor(Color.BLACK)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            isAllCaps = false
            background = roundedBg(accentColor, accentColor, 18)
            setPadding(dp(14), 0, dp(14), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
            setOnClickListener {
                val opts = ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt("وجّه الكاميرا نحو رمز QR على اللابتوب")
                    setBeepEnabled(false)
                    setOrientationLocked(true)
                }
                qrLauncher.launch(opts)
            }
        }
        header.addView(btnIp)
        header.addView(btnQr)
        root.addView(header)

        // 2. Manual IP bar
        manualIpBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            background = roundedBg(cardColor, borderColor, 14)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        ipEdit = EditText(this).apply {
            hint = "IP اللابتوب (192.168.1.x)"
            setHintTextColor(mutedColor)
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_PHONE
            background = roundedBg(Color.parseColor("#0D1119"), borderColor, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        }
        val btnConnectIp = Button(this).apply {
            text = "اتصال"
            setTextColor(Color.BLACK)
            setTypeface(null, Typeface.BOLD)
            isAllCaps = false
            background = roundedBg(accentColor, accentColor, 10)
            setOnClickListener {
                val ip = ipEdit.text.toString().trim()
                if (ip.isNotEmpty()) {
                    saveAndConnect(ip, 5005)
                    manualIpBar.visibility = View.GONE
                }
            }
        }
        manualIpBar.addView(ipEdit)
        manualIpBar.addView(btnConnectIp)
        root.addView(manualIpBar)

        // 3. Mode Bar (Screen, Touchpad/Air, Keyboard)
        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        btnScreen = makeModeButton("📺 الشاشة") { toggleScreenMode() }
        btnMode = makeModeButton("👆 ماوس باد") { toggleTouchpadMode() }
        btnKb = makeModeButton("⌨️ الكيبورد") { toggleKeyboardBar() }
        modeBar.addView(btnScreen, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) })
        modeBar.addView(btnMode, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) })
        modeBar.addView(btnKb, LinearLayout.LayoutParams(0, dp(40), 1f))
        root.addView(modeBar)

        // 4. Keyboard Input Bar
        kbBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = roundedBg(cardColor, accentColor, 14)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        kbEdit = EditText(this).apply {
            hint = "اكتب هنا ليظهر في اللابتوب..."
            setHintTextColor(mutedColor)
            setTextColor(Color.WHITE)
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = roundedBg(Color.parseColor("#0D1119"), borderColor, 10)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        }
        setupKeyboardSync(kbEdit)
        val btnBack = makeSmallAction("⌫") { sendUdp(JSONObject().put("type", "key").put("key", "backspace")) }
        val btnEnter = makeSmallAction("↵") {
            sendUdp(JSONObject().put("type", "key").put("key", "enter"))
            kbEdit.setText("")
        }
        val btnCloseKb = makeSmallAction("✕") { toggleKeyboardBar(forceClose = true) }
        kbBar.addView(kbEdit)
        kbBar.addView(btnBack, LinearLayout.LayoutParams(dp(42), dp(36)).apply { marginEnd = dp(4) })
        kbBar.addView(btnEnter, LinearLayout.LayoutParams(dp(42), dp(36)).apply { marginEnd = dp(4) })
        kbBar.addView(btnCloseKb, LinearLayout.LayoutParams(dp(38), dp(36)))
        root.addView(kbBar)

        // 5. Screen Mirror Box (Top, 16:9 fit)
        screenContainer = FrameLayout(this).apply {
            visibility = View.GONE
            background = roundedBg(Color.BLACK, accentColor, 16)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(195)).apply {
                topMargin = dp(8)
            }
        }
        screenImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        screenStatus = TextView(this).apply {
            text = "جاري تشغيل بث الشاشة..."
            setTextColor(mutedColor)
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        screenContainer.addView(screenImage)
        screenContainer.addView(screenStatus)
        root.addView(screenContainer)

        // 6. Center Area: TouchPad / AirMouse + Scroll Strip
        val middleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(8)
            }
        }

        val leftCenterFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(8)
            }
        }

        // AirMouse Clutch
        airBtnLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(cardColor, borderColor, 20)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setOnClickListener { toggleAirTracking() }
        }
        airTitle = TextView(this).apply {
            text = "🎯 تشغيل الماوس الهوائي"
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        airSub = TextView(this).apply {
            text = "اضغط هنا لتفعيل حركة المؤشر"
            setTextColor(mutedColor)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        airBtnLayout.addView(airTitle)
        airBtnLayout.addView(airSub)
        leftCenterFrame.addView(airBtnLayout)

        // TouchPad Surface
        touchPadContainer = FrameLayout(this).apply {
            visibility = View.GONE
            background = roundedBg(accentDim, accentColor, 20)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        touchPadHint = TextView(this).apply {
            text = "👆 ماوس باد باللمس\nسحب = تحريك • لمسة = يسار • إصبعين = يمين"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        touchPadContainer.addView(touchPadHint)
        setupTouchPad(touchPadContainer)
        leftCenterFrame.addView(touchPadContainer)
        middleRow.addView(leftCenterFrame)

        // Side Scroll Strip
        val scrollStrip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(cardColor, borderColor, 18)
            setPadding(dp(6), dp(14), dp(6), dp(14))
            layoutParams = LinearLayout.LayoutParams(dp(60), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        scrollStrip.addView(TextView(this).apply { text = "▲"; setTextColor(mutedColor); textSize = 12f })
        scrollStrip.addView(TextView(this).apply {
            text = "سكرول"
            setTextColor(mutedColor)
            textSize = 11f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f)
        })
        scrollStrip.addView(TextView(this).apply { text = "▼"; setTextColor(mutedColor); textSize = 12f })
        setupScrollStrip(scrollStrip)
        middleRow.addView(scrollStrip)
        root.addView(middleRow)

        // 7. Controls Card
        val controlsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cardColor, borderColor, 15)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        val sensRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sensRow.addView(TextView(this).apply { text = "الحساسية"; setTextColor(mutedColor); textSize = 12f })
        val seek = SeekBar(this).apply {
            max = 26
            progress = 10
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8); marginEnd = dp(8)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    sensitivity = 0.4f + (p * 0.1f)
                    sensLabel.text = String.format("%.1fx", sensitivity)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sensLabel = TextView(this).apply { text = "1.4x"; setTextColor(Color.WHITE); textSize = 12f }
        sensRow.addView(seek)
        sensRow.addView(sensLabel)
        controlsCard.addView(sensRow)

        extraControlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        btnGrip = makeSmallAction("مسكة ريموت") {
            remoteGrip = !remoteGrip
            btnGrip.text = if (remoteGrip) "مسكة ريموت" else "مسكة عمودية"
        }
        val btnPrev = makeSmallAction("◀ السابق") { sendUdp(JSONObject().put("type", "key").put("key", "left")) }
        val btnNext = makeSmallAction("التالي ▶") { sendUdp(JSONObject().put("type", "key").put("key", "right")) }
        extraControlsRow.addView(btnGrip, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(6) })
        extraControlsRow.addView(btnPrev, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(6) })
        extraControlsRow.addView(btnNext, LinearLayout.LayoutParams(0, dp(34), 1f))
        controlsCard.addView(extraControlsRow)

        extraInvertRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        btnInvX = makeSmallAction("عكس أفقي") {
            invertX = !invertX
            btnInvX.background = roundedBg(if (invertX) accentDim else Color.parseColor("#1C2333"), if (invertX) accentColor else borderColor, 10)
        }
        btnInvY = makeSmallAction("عكس عمودي") {
            invertY = !invertY
            btnInvY.background = roundedBg(if (invertY) accentDim else Color.parseColor("#1C2333"), if (invertY) accentColor else borderColor, 10)
        }
        extraInvertRow.addView(btnInvX, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(6) })
        extraInvertRow.addView(btnInvY, LinearLayout.LayoutParams(0, dp(32), 1f))
        controlsCard.addView(extraInvertRow)
        root.addView(controlsCard)

        // 8. Bottom Left & Right Clicks (ALWAYS Left on left, Right on right)
        val clicksRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72)).apply {
                topMargin = dp(8)
            }
        }
        val leftClickBtn = makeClickButton("كليك يسار", "Left Click", "left")
        val rightClickBtn = makeClickButton("كليك يمين", "Right Click", "right")
        clicksRow.addView(leftClickBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) })
        clicksRow.addView(rightClickBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(clicksRow)

        setContentView(root)
    }

    private fun makeModeButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        isAllCaps = false
        background = roundedBg(cardColor, borderColor, 13)
        setOnClickListener { onClick() }
    }

    private fun makeSmallAction(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        isAllCaps = false
        background = roundedBg(Color.parseColor("#1C2333"), borderColor, 10)
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    private fun makeClickButton(title: String, sub: String, buttonName: String): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(cardColor, borderColor, 16)
        }
        box.addView(TextView(this).apply {
            text = title; setTextColor(Color.WHITE); textSize = 15f; setTypeface(null, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = sub; setTextColor(mutedColor); textSize = 11f
        })
        box.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.background = roundedBg(accentDim, accentColor, 16)
                    sendUdp(JSONObject().put("type", "click").put("button", buttonName).put("action", "down"))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.background = roundedBg(cardColor, borderColor, 16)
                    sendUdp(JSONObject().put("type", "click").put("button", buttonName).put("action", "up"))
                }
            }
            true
        }
        return box
    }

    private fun setupTouchPad(view: View) {
        var lastX = 0f
        var lastY = 0f
        var downTime = 0L
        var movedDist = 0f
        var maxPointers = 0
        var scrollAcc = 0f

        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = ev.x
                    lastY = ev.y
                    downTime = System.currentTimeMillis()
                    movedDist = 0f
                    maxPointers = 1
                    scrollAcc = 0f
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (ev.pointerCount > maxPointers) maxPointers = ev.pointerCount
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ev.pointerCount == 1 && maxPointers == 1) {
                        val dx = ev.x - lastX
                        val dy = ev.y - lastY
                        movedDist += hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        lastX = ev.x
                        lastY = ev.y
                        val speed = 1.45f * sensitivity
                        val mx = (dx * speed).toDouble()
                        val my = (dy * speed).toDouble()
                        if (abs(mx) > 0.05 || abs(my) > 0.05) {
                            sendUdp(JSONObject().put("type", "move").put("dx", mx).put("dy", my))
                        }
                    } else if (ev.pointerCount >= 2) {
                        val dy = ev.getY(0) - lastY
                        lastY = ev.getY(0)
                        movedDist += abs(dy)
                        scrollAcc += dy
                        if (abs(scrollAcc) >= 18f) {
                            sendUdp(JSONObject().put("type", "scroll").put("dy", if (scrollAcc > 0) 1.5 else -1.5))
                            scrollAcc = 0f
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val elapsed = System.currentTimeMillis() - downTime
                    if (movedDist < 18f && elapsed < 280) {
                        val btn = if (maxPointers >= 2) "right" else "left"
                        sendUdp(JSONObject().put("type", "click").put("button", btn).put("action", "tap"))
                    }
                    maxPointers = 0
                }
                MotionEvent.ACTION_CANCEL -> {
                    maxPointers = 0
                }
            }
            true
        }
    }

    private fun setupScrollStrip(view: View) {
        var lastY: Float? = null
        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> lastY = ev.y
                MotionEvent.ACTION_MOVE -> {
                    val prev = lastY
                    if (prev != null) {
                        val delta = prev - ev.y
                        if (abs(delta) >= 8f) {
                            sendUdp(JSONObject().put("type", "scroll").put("dy", if (delta > 0) 1.5 else -1.5))
                            lastY = ev.y
                        }
                    } else {
                        lastY = ev.y
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lastY = null
            }
            true
        }
    }

    private fun setupKeyboardSync(edit: EditText) {
        var prevText = ""
        var updating = false
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                val curr = s?.toString() ?: ""
                val prefix = prevText.commonPrefixWith(curr).length
                val deleted = prevText.length - prefix
                for (i in 0 until deleted) {
                    sendUdp(JSONObject().put("type", "key").put("key", "backspace"))
                }
                val added = curr.substring(prefix)
                if (added.isNotEmpty()) {
                    sendUdp(JSONObject().put("type", "text").put("text", added))
                }
                if (curr.endsWith(" ") || curr.length > 32) {
                    updating = true
                    edit.setText("")
                    prevText = ""
                    updating = false
                } else {
                    prevText = curr
                }
            }
        })
        edit.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DEL && edit.text.isEmpty()) {
                sendUdp(JSONObject().put("type", "key").put("key", "backspace"))
                return@setOnKeyListener true
            }
            false
        }
        edit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                sendUdp(JSONObject().put("type", "key").put("key", "enter"))
                edit.setText("")
                return@setOnEditorActionListener true
            }
            false
        }
    }

    private fun toggleScreenMode() {
        showScreen = !showScreen
        btnScreen.background = roundedBg(if (showScreen) accentDim else cardColor, if (showScreen) accentColor else borderColor, 13)
        btnScreen.setTextColor(if (showScreen) accentColor else Color.WHITE)
        screenContainer.visibility = if (showScreen) View.VISIBLE else View.GONE
        extraControlsRow.visibility = if (showScreen) View.GONE else View.VISIBLE
        extraInvertRow.visibility = if (showScreen) View.GONE else View.VISIBLE

        if (showScreen) {
            if (!touchpadMode) toggleTouchpadMode()
            if (targetHost.isNotEmpty()) startScreenStream(targetHost)
        } else {
            stopScreenStream()
        }
    }

    private fun toggleTouchpadMode() {
        touchpadMode = !touchpadMode
        btnMode.text = if (touchpadMode) "🎯 هوائي" else "👆 ماوس باد"
        btnMode.background = roundedBg(if (touchpadMode) accentDim else cardColor, if (touchpadMode) accentColor else borderColor, 13)
        btnMode.setTextColor(if (touchpadMode) accentColor else Color.WHITE)
        touchPadContainer.visibility = if (touchpadMode) View.VISIBLE else View.GONE
        airBtnLayout.visibility = if (touchpadMode) View.GONE else View.VISIBLE
        if (touchpadMode && isTracking) {
            stopAirTracking()
        }
    }

    private fun toggleKeyboardBar(forceClose: Boolean = false) {
        showKeyboard = if (forceClose) false else !showKeyboard
        btnKb.background = roundedBg(if (showKeyboard) accentDim else cardColor, if (showKeyboard) accentColor else borderColor, 13)
        btnKb.setTextColor(if (showKeyboard) accentColor else Color.WHITE)
        kbBar.visibility = if (showKeyboard) View.VISIBLE else View.GONE
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (showKeyboard) {
            kbEdit.requestFocus()
            imm.showSoftInput(kbEdit, InputMethodManager.SHOW_IMPLICIT)
        } else {
            imm.hideSoftInputFromWindow(kbEdit.windowToken, 0)
        }
    }

    private fun toggleAirTracking() {
        if (isTracking) stopAirTracking() else startAirTracking()
    }

    private fun startAirTracking() {
        val g = gyroSensor ?: return
        isTracking = true
        sensorManager.registerListener(this, g, SensorManager.SENSOR_DELAY_GAME)
        airBtnLayout.background = roundedBg(accentDim, accentColor, 20)
        airTitle.text = "🎯 الماوس الهوائي شغّال"
        airSub.text = "حرّك الجوال كالريموت — اضغط للتجميد"
    }

    private fun stopAirTracking() {
        isTracking = false
        sensorManager.unregisterListener(this)
        airBtnLayout.background = roundedBg(cardColor, borderColor, 20)
        airTitle.text = "🎯 تشغيل الماوس الهوائي"
        airSub.text = "اضغط هنا لتفعيل حركة المؤشر"
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!isTracking || event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        val rx = event.values[0]
        val ry = event.values[1]
        val rz = event.values[2]

        var rawX = if (remoteGrip) -rz else -ry
        var rawY = -rx
        if (invertX) rawX = -rawX
        if (invertY) rawY = -rawY

        val deadzone = 0.032f
        val fx = if (abs(rawX) > deadzone) rawX else 0f
        val fy = if (abs(rawY) > deadzone) rawY else 0f
        if (fx == 0f && fy == 0f) return

        val scale = 22.0f * sensitivity
        sendUdp(JSONObject().put("type", "move").put("dx", (fx * scale).toDouble()).put("dy", (fy * scale).toDouble()))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun parseEndpoint(raw: String): Pair<String, Int>? {
        val cleaned = raw
            .replace("airmouse://", "")
            .replace("https://", "")
            .replace("http://", "")
            .trim()
        val parts = cleaned.split(":")
        val host = parts.firstOrNull()?.trim() ?: return null
        if (host.isEmpty()) return null
        val parsedPort = parts.getOrNull(1)?.toIntOrNull()
        val port = if (parsedPort == null || parsedPort == 8443) 5005 else parsedPort
        return Pair(host, port)
    }

    private fun saveAndConnect(host: String, port: Int) {
        getSharedPreferences("airmouse_prefs", MODE_PRIVATE).edit().putString("last_ip", host).apply()
        connectUdp(host, port)
        if (showScreen) startScreenStream(host)
    }

    private fun connectUdp(host: String, port: Int) {
        disconnectUdp()
        targetHost = host
        targetPort = port
        isConnected = false
        updateStatus("بانتظار الكمبيوتر ($host)", false)

        pingThread = Thread {
            try {
                val sock = DatagramSocket()
                sock.soTimeout = 1500
                udpSocket = sock
                pingRunning = true

                val addr = InetAddress.getByName(host)
                val pingBytes = """{"type":"ping"}""".toByteArray()
                val recvBuf = ByteArray(256)

                while (pingRunning && !sock.isClosed) {
                    try {
                        sock.send(DatagramPacket(pingBytes, pingBytes.size, addr, port))
                        val rp = DatagramPacket(recvBuf, recvBuf.size)
                        sock.receive(rp)
                        if (rp.length > 0 && !isConnected) {
                            isConnected = true
                            mainHandler.post { updateStatus("متصل: $host", true) }
                        }
                    } catch (_: Exception) {
                    }
                    Thread.sleep(1500)
                }
            } catch (e: Exception) {
                mainHandler.post { updateStatus("فشل الاتصال: ${e.localizedMessage}", false) }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun disconnectUdp() {
        pingRunning = false
        isConnected = false
        try { udpSocket?.close() } catch (_: Exception) {}
        udpSocket = null
        pingThread = null
    }

    private fun sendUdp(json: JSONObject) {
        val host = targetHost
        val port = targetPort
        if (host.isEmpty()) return
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        udpExecutor.execute {
            try {
                val s = udpSocket ?: return@execute
                val addr = InetAddress.getByName(host)
                s.send(DatagramPacket(bytes, bytes.size, addr, port))
            } catch (_: Exception) {}
        }
    }

    private fun updateStatus(msg: String, connected: Boolean) {
        statusLabel.text = msg
        (statusDot.background as? GradientDrawable)?.setColor(
            if (connected) accentColor else Color.parseColor("#FF5C77")
        )
    }

    private fun startScreenStream(host: String) {
        stopScreenStream()
        screenRunning = true
        mainHandler.post {
            screenStatus.visibility = View.VISIBLE
            screenStatus.text = "جاري الاتصال بالشاشة..."
        }
        screenThread = Thread {
            try {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(host, 5006), 4000)
                screenSocket = sock
                val dis = DataInputStream(BufferedInputStream(sock.getInputStream(), 65536))
                while (screenRunning && !sock.isClosed) {
                    val len = dis.readInt()
                    if (len <= 0 || len > 10_000_000) break
                    val buf = ByteArray(len)
                    dis.readFully(buf)
                    val bmp: Bitmap? = BitmapFactory.decodeByteArray(buf, 0, len)
                    if (bmp != null) {
                        mainHandler.post {
                            screenStatus.visibility = View.GONE
                            screenImage.setImageBitmap(bmp)
                        }
                    }
                }
            } catch (_: Exception) {
                mainHandler.post {
                    if (screenRunning) {
                        screenStatus.visibility = View.VISIBLE
                        screenStatus.text = "تعذّر الاتصال بالشاشة"
                    }
                }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun stopScreenStream() {
        screenRunning = false
        try { screenSocket?.close() } catch (_: Exception) {}
        screenSocket = null
        mainHandler.post {
            screenImage.setImageBitmap(null)
            screenStatus.visibility = View.VISIBLE
        }
    }
}
