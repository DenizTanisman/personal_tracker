package com.tanisman.tracker.debug

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.tanisman.tracker.R
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The money test mode's bar: the app's date, a day back, a day on, and the
 * full panel — on top of whatever screen is open, so the date can move while
 * the Para screen is being watched.
 *
 * Plain views rather than Compose: an overlay window has no activity to lend
 * it a lifecycle, and five labels do not need one.
 */
class ParaTestOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private var bar: View? = null
    private var dateLabel: TextView? = null
    private var busy = false

    private val clockChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = showDate()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        ContextCompat.registerReceiver(
            this,
            clockChanged,
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_TICK)
            },
            // System broadcasts arrive either way; nothing else should.
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        addBar()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(clockChanged) }
        bar?.let { runCatching { windowManager.removeView(it) } }
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun addBar() {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(0xE62A3346.toInt())
                setStroke(dp(1), 0xFF5B8DEF.toInt())
            }
            elevation = dp(6).toFloat()
        }

        fun button(text: String, description: String, onClick: () -> Unit) = TextView(this).apply {
            this.text = text
            contentDescription = description
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            // 48dp is the smallest target a finger hits reliably.
            minWidth = dp(48)
            minHeight = dp(48)
            setOnClickListener { if (!busy) onClick() }
        }

        row.addView(button("◀", "Bir gün geri") { move(LocalDate.now().minusDays(1)) })
        val label = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(6), 0, dp(6), 0)
        }
        dateLabel = label
        row.addView(label)
        row.addView(button("▶", "Bir gün ileri") { move(LocalDate.now().plusDays(1)) })
        row.addView(button("⋯", "Para test paneli") { openPanel() })

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Above the tab bar, on the left, clear of the + button. It sat in
            // a blank band over the Para header until that band — a status-bar
            // inset applied twice — was removed (D-091), and would now cover
            // the figure every test reads.
            gravity = Gravity.BOTTOM or Gravity.START
            x = dp(12)
            y = dp(96)
        }

        // Dragged by the date: it may sit over something the test needs.
        var startY = 0
        var touchY = 0f
        var startX = 0
        var touchX = 0f
        label.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = event.rawX; touchY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(row, params)
                }
            }
            true
        }

        windowManager.addView(row, params)
        bar = row
        showDate()
    }

    private fun showDate() {
        val today = LocalDate.now()
        val label = dateLabel ?: return
        label.text = if (busy) "🧪 …" else "🧪 ${today.format(DATE)}"
        label.contentDescription = "Uygulamanın tarihi ${today.format(DATE)}"
    }

    private fun move(day: LocalDate) {
        busy = true
        showDate()
        scope.launch {
            val reply = ParaBridge.moveTo(this@ParaTestOverlayService, day)
            busy = false
            showDate()
            if (reply?.startsWith("ok") == true) {
                ParaBridge.reopenOnMoney(this@ParaTestOverlayService)
            } else {
                Toast.makeText(this@ParaTestOverlayService, reply ?: ParaBridge.NOT_RUNNING, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openPanel() {
        startActivity(
            Intent(this, ParaTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Para test modu", NotificationManager.IMPORTANCE_MIN),
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Para test modu açık")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "para_test"
        private const val NOTIFICATION_ID = 4712
        private const val ACTION_STOP = "com.tanisman.tracker.debug.STOP_PARA_TEST"
        private val DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy EEE", Locale.forLanguageTag("tr"))

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            context.startForegroundService(Intent(context, ParaTestOverlayService::class.java))
        }
    }
}
