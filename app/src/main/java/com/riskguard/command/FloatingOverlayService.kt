package com.riskguard.command

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class FloatingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var rootView: LinearLayout? = null
    private var panelContainer: LinearLayout? = null
    private var tabHandle: TextView? = null

    private var spinnerSymbol: Spinner? = null
    private var tvSymTrades: TextView? = null
    private var tvDailyRisk: TextView? = null
    private var tvPendingBadge: TextView? = null
    private var btnBuy: Button? = null
    private var btnSell: Button? = null

    private var isCollapsed = false
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var baseUrl = "http://192.168.43.72:8000"
    private var apiKey = ""
    private var eaId = "mt5-vps-01"
    private var selectedSymbol = "XAUUSD"
    private var symbolLots = mutableMapOf(
        "XAUUSD" to "0.02",
        "GBPUSD" to "0.10",
        "USDJPY" to "0.10",
        "EURJPY" to "0.10"
    )
    private var symbolTradesUsed = 0
    private var symbolTradesMax = 5
    private var riskUsed = 0.0
    private var riskMax = 200.0
    private var pendingCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        loadCachedState()
        buildFloatingView()
        refreshUiFromState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra("state_json")?.let { raw ->
            applyStateJson(raw)
        }
        return START_STICKY
    }

    private fun startAsForeground() {
        val channelId = "riskguard_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                channelId,
                "RiskGuard Floating HUD",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("RiskGuard فعال است")
            .setContentText("پنجره شناور سریع روی صفحه نمایش")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pending)
            .build()
        startForeground(4011, notif)
    }

    private fun loadCachedState() {
        val prefs = getSharedPreferences("rg_overlay_prefs", Context.MODE_PRIVATE)
        prefs.getString("last_state_json", null)?.let { applyStateJson(it) }
    }

    fun applyStateJson(raw: String) {
        try {
            val obj = JSONObject(raw)
            getSharedPreferences("rg_overlay_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("last_state_json", raw)
                .apply()

            if (obj.has("symbol")) selectedSymbol = obj.getString("symbol")
            if (obj.has("symbolTradesUsed")) symbolTradesUsed = obj.getInt("symbolTradesUsed")
            if (obj.has("symbolTradesMax")) symbolTradesMax = obj.getInt("symbolTradesMax")
            if (obj.has("riskUsed")) riskUsed = obj.getDouble("riskUsed")
            if (obj.has("riskMax")) riskMax = obj.getDouble("riskMax")
            if (obj.has("pendingCount")) pendingCount = obj.getInt("pendingCount")

            obj.optJSONObject("symbolLots")?.let { lotsObj ->
                val map = mutableMapOf<String, String>()
                val keys = lotsObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = lotsObj.optString(k, "0.01")
                }
                if (map.isNotEmpty()) symbolLots = map
            }

            obj.optJSONObject("conn")?.let { conn ->
                baseUrl = conn.optString("baseUrl", baseUrl).trimEnd('/')
                apiKey = conn.optString("apiKey", apiKey)
                eaId = conn.optString("eaId", eaId)
            }

            mainHandler.post { refreshUiFromState() }
        } catch (_: Exception) {
        }
    }

    private fun roundedBg(colorHex: String, radiusDp: Float, strokeHex: String? = null): GradientDrawable {
        val d = density()
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = radiusDp * d
            if (strokeHex != null) {
                setStroke((1 * d).toInt(), Color.parseColor(strokeHex))
            }
        }
    }

    private fun density(): Float = resources.displayMetrics.density

    private fun buildFloatingView() {
        val d = density()
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = (160 * d).toInt()
        }

        rootView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // بدنه اصلی پنجره شناور جمع‌وجور
        panelContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F00F172A", 14f, "#6638BDF8")
            setPadding((9 * d).toInt(), (8 * d).toInt(), (9 * d).toInt(), (8 * d).toInt())
            layoutParams = LinearLayout.LayoutParams((198 * d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        // ردیف بالا: انتخاب نماد + آیکون درخواست‌ها + دکمه باز کردن برنامه
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        spinnerSymbol = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, (32 * d).toInt(), 1f)
            background = roundedBg("#1E293B", 8f)
        }
        topRow.addView(spinnerSymbol)

        // آیکون درخواست‌های در انتظار تایید
        val reqWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams((32 * d).toInt(), (32 * d).toInt()).apply {
                marginStart = (5 * d).toInt()
            }
            background = roundedBg("#1E293B", 8f, "#475569")
            setOnClickListener { openMainActivity("pending") }
        }
        val tvReqIcon = TextView(this).apply {
            text = "✓"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        tvPendingBadge = TextView(this).apply {
            text = "0"
            setTextColor(Color.parseColor("#090D16"))
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg("#F59E0B", 8f)
            layoutParams = FrameLayout.LayoutParams((15 * d).toInt(), (15 * d).toInt(), Gravity.TOP or Gravity.END)
        }
        reqWrap.addView(tvReqIcon)
        reqWrap.addView(tvPendingBadge)
        topRow.addView(reqWrap)

        // دکمه باز کردن نرم‌افزار
        val btnOpenApp = TextView(this).apply {
            text = "↗"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg("#334155", 8f, "#64748B")
            layoutParams = LinearLayout.LayoutParams((32 * d).toInt(), (32 * d).toInt()).apply {
                marginStart = (5 * d).toInt()
            }
            setOnClickListener { openMainActivity("home") }
        }
        topRow.addView(btnOpenApp)
        panelContainer?.addView(topRow)

        // ردیف وسط: تعداد معاملات نماد + کل ریسک روز
        val statsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * d).toInt()
                bottomMargin = (6 * d).toInt()
            }
        }

        tvSymTrades = TextView(this).apply {
            text = "نماد: 0/5"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg("#090D16", 8f)
            setPadding((4 * d).toInt(), (5 * d).toInt(), (4 * d).toInt(), (5 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (3 * d).toInt()
            }
        }

        tvDailyRisk = TextView(this).apply {
            text = "ریسک: $0/$200"
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg("#090D16", 8f)
            setPadding((4 * d).toInt(), (5 * d).toInt(), (4 * d).toInt(), (5 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (3 * d).toInt()
            }
        }

        statsRow.addView(tvSymTrades)
        statsRow.addView(tvDailyRisk)
        panelContainer?.addView(statsRow)

        // ردیف پایین: دکمه‌های Buy و Sell با حجم ذخیره شده هر نماد
        val tradeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        btnBuy = Button(this).apply {
            text = "▲ BUY 0.02"
            setTextColor(Color.parseColor("#04130D"))
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBg("#10B981", 9f)
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, (36 * d).toInt(), 1f).apply {
                marginEnd = (3 * d).toInt()
            }
            setOnClickListener { sendQuickOrder("buy") }
        }

        btnSell = Button(this).apply {
            text = "▼ SELL 0.02"
            setTextColor(Color.WHITE)
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBg("#F43F5E", 9f)
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, (36 * d).toInt(), 1f).apply {
                marginStart = (3 * d).toInt()
            }
            setOnClickListener { sendQuickOrder("sell") }
        }

        tradeRow.addView(btnBuy)
        tradeRow.addView(btnSell)
        panelContainer?.addView(tradeRow)

        // زبانه جمع‌شونده و قابل جابه‌جایی عمودی
        tabHandle = TextView(this).apply {
            text = "RG
◀"
            setTextColor(Color.parseColor("#06101D"))
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg("#38BDF8", 11f)
            layoutParams = LinearLayout.LayoutParams((30 * d).toInt(), (52 * d).toInt())
        }

        var initialY = 0
        var initialTouchY = 0f
        var moved = false
        tabHandle?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (kotlin.math.abs(dy) > 8) moved = true
                    params.y = initialY + dy
                    windowManager.updateViewLayout(rootView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        isCollapsed = !isCollapsed
                        panelContainer?.visibility = if (isCollapsed) View.GONE else View.VISIBLE
                        tabHandle?.text = if (isCollapsed) "RG
▶" else "RG
◀"
                    }
                    true
                }
                else -> false
            }
        }

        rootView?.addView(panelContainer)
        rootView?.addView(tabHandle)
        windowManager.addView(rootView, params)
    }

    private fun refreshUiFromState() {
        val symbols = symbolLots.keys.toList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, symbols).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinnerSymbol?.adapter = adapter
        val idx = symbols.indexOf(selectedSymbol).coerceAtLeast(0)
        spinnerSymbol?.setSelection(idx)
        spinnerSymbol?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                (view as? TextView)?.apply {
                    setTextColor(Color.WHITE)
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                }
                selectedSymbol = symbols[pos]
                updateLotButtons()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        tvSymTrades?.text = "معامله: $symbolTradesUsed/$symbolTradesMax"
        tvDailyRisk?.text = "ریسک: $${riskUsed.toInt()}/$${riskMax.toInt()}"
        tvPendingBadge?.text = pendingCount.toString()
        updateLotButtons()
    }

    private fun updateLotButtons() {
        val lot = symbolLots[selectedSymbol] ?: "0.01"
        btnBuy?.text = "▲ BUY $lot"
        btnSell?.text = "▼ SELL $lot"
    }

    private fun openMainActivity(targetSection: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("open_section", targetSection)
        }
        if (intent != null) startActivity(intent)
    }

    private fun sendQuickOrder(side: String) {
        val sym = selectedSymbol
        val lot = symbolLots[sym]?.toDoubleOrNull() ?: 0.01
        ioExecutor.execute {
            try {
                val url = URL("$baseUrl/v1/confirmations")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-API-Key", apiKey)
                    doOutput = true
                    connectTimeout = 4000
                    readTimeout = 4000
                }
                val payload = JSONObject().apply {
                    put("ea_id", eaId)
                    put("symbol", sym)
                    put("direction", side)
                    put("side", side)
                    put("volume", lot)
                    put("quiz_score", 100.0)
                    put("source", "floating_overlay")
                    put("timeout_seconds", 180)
                    put("checklist", JSONArray(listOf(
                        "آیا معامله بر اساس قوانین استراتژی است؟",
                        "آیا حجم معامله با حد ریسک حساب هماهنگ است؟"
                    )))
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(payload.toString())
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    pendingCount += 1
                    mainHandler.post { tvPendingBadge?.text = pendingCount.toString() }
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        rootView?.let { windowManager.removeView(it) }
        ioExecutor.shutdownNow()
    }
}
