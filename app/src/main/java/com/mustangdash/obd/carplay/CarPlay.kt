package com.mustangdash.obd.carplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.mustangdash.obd.MainActivity
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.probe.CarBus
import com.mustangdash.obd.ui.Units
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * CarPlay on the Dynavin is ZLINK5 (com.zjinnova.zlink), a system app that owns the iPhone link,
 * the video decoding and the touch input. Another app can't host that inside its own screen, so
 * MustangDash opens ZLINK5 and, optionally, floats a small gauge strip over it (speed, RPM, coolant)
 * that can be dragged anywhere and tapped to come back.
 */
object CarPlay {
    const val ZLINK = "com.zjinnova.zlink"
    private const val PREFS = "ui"

    private val _overlayEnabled = MutableStateFlow(false)
    val overlayEnabled: StateFlow<Boolean> = _overlayEnabled.asStateFlow()

    fun init(ctx: Context) {
        _overlayEnabled.value = ctx.getSharedPreferences(PREFS, 0).getBoolean("overlay", false)
    }

    /** Opens ZLINK5. Returns false if it isn't installed. */
    fun launch(ctx: Context): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(ZLINK) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(i); true } catch (t: Throwable) { LogStore.write("ZLINK5 launch failed: $t"); false }
    }

    fun setOverlay(ctx: Context, on: Boolean) {
        _overlayEnabled.value = on
        ctx.getSharedPreferences(PREFS, 0).edit().putBoolean("overlay", on).apply()
        if (on && !canDrawOverlays(ctx)) requestOverlayPermission(ctx)
    }

    fun canDrawOverlays(ctx: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

    fun requestOverlayPermission(ctx: Context) {
        try {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            LogStore.write("Overlay permission screen not available: $t")
        }
    }

    // ---------------------------------------------------------------- overlay

    private var view: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null

    /** Called when MustangDash goes to the background. */
    fun onAppHidden(ctx: Context) {
        if (_overlayEnabled.value && canDrawOverlays(ctx)) show(ctx.applicationContext)
    }

    /** Called when MustangDash comes back to the front. */
    fun onAppShown() = hide()

    @SuppressLint("ClickableViewAccessibility")
    private fun show(ctx: Context) {
        if (view != null) return
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dp = ctx.resources.displayMetrics.density
        val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        fun label(size: Float, color: Int) = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size * dp)
            setTextColor(color)
            typeface = condensed
            setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        }
        val speed = label(26f, Color.WHITE)
        val gear = label(20f, Color.WHITE)
        val rpm = label(20f, Color.rgb(0xFF, 0x33, 0x47))
        val coolant = label(16f, Color.rgb(0xE9, 0xD7, 0xD9))
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12 * dp
                setColor(Color.argb(0xE6, 0x0E, 0x08, 0x09))
                setStroke((1.5f * dp).toInt(), Color.rgb(0xD7, 0x14, 0x2B))
            }
            addView(speed); addView(gear); addView(rpm); addView(coolant)
        }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val p = ctx.getSharedPreferences(PREFS, 0)
            x = p.getInt("ox", (16 * dp).toInt()); y = p.getInt("oy", (16 * dp).toInt())
        }
        // Drag to move; a tap (no real movement) opens MustangDash again.
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        root.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; true }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - downX).toInt(); lp.y = startY + (e.rawY - downY).toInt()
                    try { wm.updateViewLayout(v, lp) } catch (_: Throwable) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(e.rawX - downX) < 10 * dp && abs(e.rawY - downY) < 10 * dp) {
                        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    } else {
                        ctx.getSharedPreferences(PREFS, 0).edit().putInt("ox", lp.x).putInt("oy", lp.y).apply()
                    }
                    true
                }
                else -> false
            }
        }
        try {
            wm.addView(root, lp)
        } catch (t: Throwable) {
            LogStore.write("Overlay failed: $t")
            return
        }
        view = root
        val tick = object : Runnable {
            override fun run() {
                val v = ObdManager.values.value
                val imperial = ObdManager.imperial.value
                speed.text = v["speed"]?.let { "%.0f %s".format(Units.speed(it, imperial), if (imperial) "mph" else "km/h") } ?: "-- mph"
                rpm.text = v["rpm"]?.let { "%,.0f rpm".format(it) } ?: "---- rpm"
                gear.text = when {
                    CarBus.state.value.reverse == true -> "R"
                    else -> v[ObdManager.Derived.GEAR]?.toInt()?.let { listOf("1st", "2nd", "3rd", "4th", "5th", "6th").getOrNull(it - 1) } ?: ""
                }
                coolant.text = v["coolant"]?.let { "%.0f°".format(if (imperial) Units.cToF(it) else it) } ?: "--°"
                handler.postDelayed(this, 250)
            }
        }
        ticker = tick
        handler.post(tick)
    }

    private fun hide() {
        ticker?.let { handler.removeCallbacks(it) }
        ticker = null
        val v = view ?: return
        view = null
        try { (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Throwable) {}
    }
}
