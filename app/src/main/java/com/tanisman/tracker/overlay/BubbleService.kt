package com.tanisman.tracker.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.tanisman.tracker.R
import com.tanisman.tracker.data.repo.BlockState
import com.tanisman.tracker.data.repo.ItemRepository
import com.tanisman.tracker.data.repo.PlanRepository
import com.tanisman.tracker.data.repo.hhmmToMinutes
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * The floating bubble (M12).
 *
 * A foreground service holding a `SYSTEM_ALERT_WINDOW`. The build is sideloaded,
 * so the Play policy on overlays does not apply, and the Bubbles API cannot
 * render a custom radial menu — hence the raw window.
 *
 * Three windows, added and removed as needed:
 *
 * * the bubble itself, never focusable, so the host app keeps its keyboard;
 * * the radial menu with its scrim, also not focusable;
 * * the note panel, which **is** focusable, because it has a text field.
 *
 * The focus flag is the subtle part. Leaving it cleared after the note panel
 * closes steals every tap from the app underneath (M12.4).
 */
@AndroidEntryPoint
class BubbleService : Service() {

    @Inject lateinit var items: ItemRepository
    @Inject lateinit var plan: PlanRepository
    @Inject lateinit var money: com.tanisman.tracker.data.repo.MoneyRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var menuView: RadialMenuView? = null
    private var panelView: View? = null
    private var visibilityJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, buildNotification())
        addBubble()
        startVisibilityLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        visibilityJob?.cancel()
        scope.coroutineContext[Job]?.cancel()
        closeMenu()
        closePanel()
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        bubbleView = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- bubble

    private fun addBubble() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val size = (56 * resources.displayMetrics.density).toInt()
        val view = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#5AA0FF"))
                setStroke(2, Color.parseColor("#0A1120"))
            }
            addView(
                TextView(this@BubbleService).apply {
                    text = "•••"
                    setTextColor(Color.parseColor("#08111C"))
                    textSize = 14f
                    gravity = Gravity.CENTER
                },
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            filterTouchesWhenObscured = true
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
            // Not focusable and not touch-modal: the host app keeps its keyboard
            // and every touch outside the bubble reaches it normally.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - 16
            y = resources.displayMetrics.heightPixels / 3
        }

        view.setOnTouchListener(DragListener(params, size))
        runCatching { windowManager.addView(view, params) }
        bubbleView = view
        bubbleParams = params
    }

    /** Drag to move, tap to open. */
    private inner class DragListener(
        private val params: WindowManager.LayoutParams,
        private val size: Int,
    ) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if ((event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > TOUCH_SLOP || abs(dy) > TOUCH_SLOP)) dragging = true
                    if (dragging) {
                        params.x = (startX + dx).toInt()
                        params.y = (startY + dy).toInt()
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        dockToNearestEdge(view, params, size)
                    } else {
                        openMenu(params.x + size / 2f, params.y + size / 2f)
                    }
                }
            }
            return true
        }
    }

    /** Edge-docking keeps the bubble out of the way of the app underneath. */
    private fun dockToNearestEdge(view: View, params: WindowManager.LayoutParams, size: Int) {
        val screenWidth = resources.displayMetrics.widthPixels
        params.x = if (params.x + size / 2 > screenWidth / 2) screenWidth - size - 8 else 8
        params.y = params.y.coerceIn(0, resources.displayMetrics.heightPixels - size)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    // ------------------------------------------------------------------ menu

    private fun openMenu(x: Float, y: Float) {
        if (menuView != null) return
        val view = RadialMenuView(
            context = this,
            onSelect = { slot ->
                closeMenu()
                when (slot) {
                    RadialMenuView.Slot.NOTE -> openNotePanel()
                    RadialMenuView.Slot.PROGRAM -> openProgramPanel()
                    RadialMenuView.Slot.OFFPLAN -> openOffplanPanel()
                    RadialMenuView.Slot.SPEND -> openSpendPanel()
                }
            },
            onDismiss = { closeMenu() },
        )
        val params = fullScreenParams(focusable = false)
        runCatching { windowManager.addView(view, params) }
        view.post { view.openAt(x, y) }
        menuView = view
    }

    private fun closeMenu() {
        menuView?.let { runCatching { windowManager.removeView(it) } }
        menuView = null
    }

    // ---------------------------------------------------------------- panels

    /**
     * The note panel is the one window that takes focus, because it has a text
     * field and a keyboard needs somewhere to deliver its keys.
     */
    private fun openNotePanel() {
        closePanel()
        scope.launch {
            // The topics the user already files things under, most-used first.
            // Offering a free-text topic field in an overlay would create a
            // fourth spelling of every subject.
            val topics = runCatching { items.frequentTopics() }.getOrDefault(emptyList())
            val panel = OverlayPanels.notePanel(
                context = this@BubbleService,
                topics = topics,
                onSave = { draft ->
                    scope.launch {
                        // Capture without launching an Activity (C2), with
                        // everything the sheet collected — a bubble capture used
                        // to arrive at triage with four decisions still to make,
                        // which is the opposite of why it exists.
                        items.capture(
                            kind = "note",
                            url = null,
                            why = draft.why,
                            source = com.tanisman.tracker.data.repo.SOURCE_BUBBLE,
                            note = draft.note,
                            topic = draft.topic,
                            priority = draft.priority?.let {
                                com.tanisman.tracker.data.repo.Priority.from(it)
                            },
                            expiry = draft.expiryInDays?.let {
                                java.time.LocalDate.now().plusDays(it.toLong())
                            },
                            outcome = draft.outcome?.let {
                                com.tanisman.tracker.data.repo.Outcome.from(it)
                            },
                        )
                        closePanel()
                    }
                },
                onCancel = { closePanel() },
            )
            runCatching { windowManager.addView(panel, fullScreenParams(focusable = true)) }
            panelView = panel
        }
    }

    /**
     * Today's spending, and the way into the entry screen.
     *
     * The panel shows the figure; the button opens the app. Typing an amount in
     * an overlay against a cap you cannot see is the spending this app exists to
     * catch, and the trip into the app is also a chance to look at what is next
     * to it.
     */
    private fun openSpendPanel() {
        closePanel()
        scope.launch {
            val state = runCatching { money.state() }.getOrNull()
            val spentToday = runCatching { money.spentOn(java.time.LocalDate.now()) }
                .getOrDefault(0L)
            val panel = OverlayPanels.spendPanel(
                context = this@BubbleService,
                spentTodayLabel = com.tanisman.tracker.ui.common.Money.format(spentToday),
                capLabel = state?.let {
                    com.tanisman.tracker.ui.common.Money.format(it.dailyCap)
                } ?: "—",
                headroomLabel = state?.let {
                    com.tanisman.tracker.ui.common.Money.format(it.headroom)
                } ?: "—",
                overCap = state != null && spentToday > state.dailyCap,
                onOpenEntry = {
                    closePanel()
                    startActivity(
                        android.content.Intent(this@BubbleService, com.tanisman.tracker.MainActivity::class.java)
                            .apply {
                                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                                putExtra(
                                    com.tanisman.tracker.notify.Notifications.EXTRA_OPEN_ROUTE,
                                    com.tanisman.tracker.notify.Notifications.ROUTE_MONEY,
                                )
                                putExtra(EXTRA_OPEN_ENTRY, true)
                            },
                    )
                },
                onCancel = { closePanel() },
            )
            runCatching { windowManager.addView(panel, fullScreenParams(focusable = true)) }
            panelView = panel
        }
    }


    /** Read-only apart from the tick (M12.8). No editing happens in the overlay. */
    private fun openProgramPanel() {
        closePanel()
        scope.launch {
            val blocks = withContext(Dispatchers.IO) { plan.blocksForDateOnce(LocalDate.now()) }
            val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
            val panel = OverlayPanels.programPanel(
                context = this@BubbleService,
                blocks = blocks.sortedBy { hhmmToMinutes(it.start) },
                nowMinutes = nowMin,
                onComplete = { blockId ->
                    scope.launch {
                        plan.setBlockState(blockId, BlockState.DONE)
                        closePanel()
                    }
                },
                onCancel = { closePanel() },
            )
            runCatching { windowManager.addView(panel, fullScreenParams(focusable = false)) }
            panelView = panel
        }
    }

    private fun openOffplanPanel() {
        closePanel()
        scope.launch {
            val active = withContext(Dispatchers.IO) { plan.activeBlock() }
            val panel = OverlayPanels.offplanPanel(
                context = this@BubbleService,
                displacingTitle = active?.title,
                onSave = { minutes, category ->
                    scope.launch {
                        plan.logOffplan(
                            durationMin = minutes,
                            category = category,
                            displacedBlockId = active?.id,
                        )
                        closePanel()
                    }
                },
                onCancel = { closePanel() },
            )
            runCatching { windowManager.addView(panel, fullScreenParams(focusable = false)) }
            panelView = panel
        }
    }

    private fun closePanel() {
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        // Restoring the bubble's own non-focusable state matters even though it
        // was never changed: a panel that took focus and a bubble that did not
        // must not end up sharing a state.
        bubbleParams?.let { params ->
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            bubbleView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
        }
    }

    // ------------------------------------------------------------ visibility

    /**
     * M12.6 — fully opaque only when a block is running or something is about to
     * expire. The rest of the time the bubble is a hint, not a presence.
     */
    private fun startVisibilityLoop() {
        visibilityJob = scope.launch {
            while (true) {
                val urgent = withContext(Dispatchers.IO) {
                    val active = plan.activeBlock() != null
                    val expiringSoon = items
                        .upcoming(LocalDate.now())
                        .first()
                        .any { item ->
                            item.expiry != null &&
                                LocalDate.parse(item.expiry) <= LocalDate.now().plusDays(2)
                        }
                    active || expiringSoon
                }
                bubbleView?.alpha = if (urgent) 1f else DOCKED_ALPHA
                delay(60_000)
            }
        }
    }

    // ------------------------------------------------------------- plumbing

    private fun fullScreenParams(focusable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!focusable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        // FLAG_ALT_FOCUSABLE_IM is deliberately never set on a focusable panel:
        // it tells the window manager this window does not want input, which is
        // exactly what stops the keyboard appearing.
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = if (focusable) {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
        }
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Balon", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Ekranda duran hızlı yakalama balonu"
            },
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Tracker balonu açık")
            .setOngoing(true)
            .build()
    }

    companion object {
        /** Tells the app to open the money entry sheet straight away. */
        const val EXTRA_OPEN_ENTRY = "open_money_entry"

        private const val CHANNEL = "bubble"
        private const val NOTIFICATION_ID = 4711
        private const val TOUCH_SLOP = 12f
        /** Semi-transparent when nothing is running, so it stays a hint. */
        private const val DOCKED_ALPHA = 0.45f
        const val ACTION_STOP = "com.tanisman.tracker.STOP_BUBBLE"

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, BubbleService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, BubbleService::class.java).apply { action = ACTION_STOP },
            )
        }
    }
}
