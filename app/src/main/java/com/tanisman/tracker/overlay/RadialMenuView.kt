package com.tanisman.tracker.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The radial menu (M12.2, M12.3).
 *
 * Four slots. Three are filled — note, today's program, off-plan log — and the
 * fourth stays empty and **visibly reserved**: a menu that silently has three
 * items teaches a different muscle memory than one that has four, and changing
 * that later costs more than the empty slot does now.
 *
 * The fan direction and radius are computed from where the bubble currently
 * sits, so a bubble docked on the right fans left and one near the bottom fans
 * upward. A fixed fan would put half its options off-screen.
 */
class RadialMenuView(
    context: Context,
    private val onSelect: (Slot) -> Unit,
    private val onDismiss: () -> Unit,
) : View(context) {

    enum class Slot(val label: String, val filled: Boolean) {
        NOTE("Not", true),
        PROGRAM("Program", true),
        OFFPLAN("Plan dışı", true),

        /**
         * Today's spending, and a way into the entry screen.
         *
         * Deliberately not a full entry form in the overlay. Money is the one
         * part of this app where the number you are about to type depends on
         * three others — what is left, what is already committed, what it costs
         * per day — and an overlay that shows the figure without showing the
         * reasoning invites exactly the spending it is meant to prevent. So the
         * bubble answers "how much today" and hands over to the app for the
         * rest, which is also a chance to look at the screens next to it.
         */
        SPEND("Harcama", true),
    }

    /**
     * Every measurement below is in dp, converted here.
     *
     * They used to be raw pixels, which on a 420-dpi screen made each slot
     * about 35 dp across — under the 48 dp minimum touch target, and shrinking
     * further on every denser screen. A menu whose buttons get harder to hit as
     * the display improves is a menu measured in the wrong unit.
     */
    private val density = context.resources.displayMetrics.density
    private val slotRadius = SLOT_RADIUS_DP * density
    private val radiusMax = RADIUS_MAX_DP * density
    private val radiusMin = RADIUS_MIN_DP * density
    private val touchSlop = TOUCH_SLOP_DP * density
    private val edgeGap = EDGE_GAP_DP * density
    private val originRadius = ORIGIN_RADIUS_DP * density

    private var originX = 0f
    private var originY = 0f
    private var slotCentres: List<PointF> = emptyList()
    private var pressedSlot: Slot? = null

    private val scrimPaint = Paint().apply { color = Color.argb(140, 0, 0, 0) }
    private val slotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E2A38") }
    private val slotPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2B5FB0") }
    private val reservedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2C3A4A")
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * context.resources.displayMetrics.density
        val dash = 4f * context.resources.displayMetrics.density
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(dash, dash), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6EDF5")
        // sp, not px: the label follows the user's font size like any other.
        textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            13f,
            context.resources.displayMetrics,
        )
        textAlign = Paint.Align.CENTER
    }
    private val originPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5AA0FF")
    }

    /**
     * Virtual accessibility nodes, one per filled slot.
     *
     * The menu is a single `Canvas` view, so without this it is one unlabelled
     * rectangle to a screen reader: three of the app's four fastest actions,
     * unreachable. Each slot now reports its own label, its own bounds and its
     * own click action.
     */
    private val slotNodes = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int =
            slotAt(x, y)?.takeIf { it.filled }?.ordinal ?: HOST_ID

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            if (slotCentres.isEmpty()) return
            Slot.entries.forEachIndexed { index, slot ->
                if (slot.filled) virtualViewIds.add(index)
            }
        }

        override fun onPopulateNodeForVirtualView(
            virtualViewId: Int,
            node: AccessibilityNodeInfoCompat,
        ) {
            val slot = Slot.entries.getOrNull(virtualViewId)
            val centre = slotCentres.getOrNull(virtualViewId)
            if (slot == null || centre == null) {
                // A node still has to describe *something* or the framework
                // throws; an empty box that reports nothing is the safe answer.
                node.contentDescription = ""
                @Suppress("DEPRECATION")
                node.setBoundsInParent(Rect(0, 0, 1, 1))
                return
            }
            node.contentDescription = slot.label
            node.className = Button::class.java.name
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            // Deprecated in the compat class, but `ExploreByTouchHelper`
            // requires parent-relative bounds and throws without them.
            @Suppress("DEPRECATION")
            node.setBoundsInParent(
                Rect(
                    (centre.x - slotRadius).toInt(),
                    (centre.y - slotRadius).toInt(),
                    (centre.x + slotRadius).toInt(),
                    (centre.y + slotRadius).toInt(),
                ),
            )
        }

        override fun onPerformActionForVirtualView(
            virtualViewId: Int,
            action: Int,
            arguments: Bundle?,
        ): Boolean {
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
            val slot = Slot.entries.getOrNull(virtualViewId) ?: return false
            if (!slot.filled) return false
            onSelect(slot)
            return true
        }
    }

    init {
        // Anything drawn over this window by another app makes every touch here
        // untrustworthy, so the framework filter is on as well as the explicit
        // check in `onTouchEvent`.
        filterTouchesWhenObscured = true
        isFocusable = false
        contentDescription = "Balon menüsü"
        ViewCompat.setAccessibilityDelegate(this, slotNodes)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        slotNodes.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    /** Test seams: the geometry is the contract, so it is readable. */
    internal val slotCentresForTest: List<PointF> get() = slotCentres
    internal val slotRadiusPx: Float get() = slotRadius

    fun openAt(x: Float, y: Float) {
        originX = x
        originY = y
        pressedSlot = null
        computeSlots()
        invalidate()
    }

    /**
     * Lay the four slots on an arc that always points into the screen.
     *
     * The arc opens away from the nearest edge, and the radius shrinks when the
     * bubble sits in a corner so no slot lands outside the window.
     */
    private fun computeSlots() {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val onRight = originX > w / 2f
        val nearBottom = originY > h * 0.7f
        val nearTop = originY < h * 0.3f

        // Base direction points inward from the docked edge.
        val baseDegrees = when {
            onRight && nearBottom -> 200f
            onRight && nearTop -> 20f
            onRight -> 180f
            nearBottom -> 340f
            nearTop -> 160f
            else -> 0f
        }
        // Four slots across 180°, so the outermost two sit exactly on the line
        // through the bubble rather than beyond it. At the old 66° the fan
        // spanned 198° and its end slots leaned back towards the edge it was
        // supposed to be opening away from.
        val spread = 60f
        val start = baseDegrees - spread * 1.5f
        val angles = List(Slot.entries.size) { Math.toRadians((start + spread * it).toDouble()) }

        // The radius the *whole fan* fits in, not just its middle. Clamping on
        // the inward margin alone was what pushed a slot off the right edge:
        // the margin was enormous, and the slot that overflowed was the one
        // pointing the other way.
        val radius = angles.minOf { fitRadius(it, w, h) }
            .coerceIn(radiusMin, radiusMax)

        slotCentres = angles.map { angle ->
            PointF(
                // A last clamp for the case where even `radiusMin` does not
                // fit — a slot nudged inward is worse than a tidy arc, and much
                // better than one drawn off the screen.
                (originX + (radius * cos(angle)).toFloat())
                    .coerceIn(slotRadius, (w - slotRadius).coerceAtLeast(slotRadius)),
                (originY + (radius * sin(angle)).toFloat())
                    .coerceIn(slotRadius, (h - slotRadius).coerceAtLeast(slotRadius)),
            )
        }
        // The slots moved, so their accessibility bounds did too.
        slotNodes.invalidateRoot()
    }

    /**
     * The largest radius at which a slot on [angle] still sits fully on screen.
     *
     * Solved per axis: moving out along the angle, whichever wall is reached
     * first sets the limit. An axis the angle does not move along cannot
     * constrain it, hence the guards on a near-zero cosine or sine.
     */
    private fun fitRadius(angle: Double, w: Float, h: Float): Float {
        val cx = cos(angle).toFloat()
        val cy = sin(angle).toFloat()
        val limitX = when {
            cx > 0.001f -> (w - slotRadius - edgeGap - originX) / cx
            cx < -0.001f -> (slotRadius + edgeGap - originX) / cx
            else -> Float.MAX_VALUE
        }
        val limitY = when {
            cy > 0.001f -> (h - slotRadius - edgeGap - originY) / cy
            cy < -0.001f -> (slotRadius + edgeGap - originY) / cy
            else -> Float.MAX_VALUE
        }
        return minOf(limitX, limitY).coerceAtLeast(0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (originX != 0f || originY != 0f) computeSlots()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        canvas.drawCircle(originX, originY, originRadius, originPaint)

        slotCentres.forEachIndexed { index, centre ->
            val slot = Slot.entries[index]
            if (!slot.filled) {
                // Drawn as an outline so the fourth position reads as reserved
                // rather than missing.
                canvas.drawCircle(centre.x, centre.y, slotRadius, reservedPaint)
                return@forEachIndexed
            }
            canvas.drawCircle(
                centre.x,
                centre.y,
                slotRadius,
                if (pressedSlot == slot) slotPressedPaint else slotPaint,
            )
            // Centres the label on the circle rather than on its baseline.
            val baseline = centre.y - (textPaint.ascent() + textPaint.descent()) / 2f
            canvas.drawText(slot.label, centre.x, baseline, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // M12.7 — a touch delivered while another window covers this one cannot
        // be attributed to the user.
        if ((event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                pressedSlot = slotAt(event.x, event.y)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val slot = slotAt(event.x, event.y)
                pressedSlot = null
                invalidate()
                when {
                    slot != null && slot.filled -> onSelect(slot)
                    // Tapping the scrim dismisses (M12.5).
                    slot == null -> onDismiss()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedSlot = null
                invalidate()
            }
        }
        return true
    }

    private fun slotAt(x: Float, y: Float): Slot? {
        slotCentres.forEachIndexed { index, centre ->
            if (hypot(x - centre.x, y - centre.y) <= slotRadius + touchSlop) {
                return Slot.entries[index]
            }
        }
        return null
    }

    private companion object {
        /**
         * 26 dp of radius is a 52 dp target, just over the 48 dp minimum.
         *
         * The minimum fan radius follows from it: adjacent slots sit 66° apart,
         * so the gap between their centres is `2·R·sin(33°) ≈ 1.09·R`, and they
         * stop overlapping at R ≈ 48 dp. 68 dp leaves room to spare.
         */
        const val SLOT_RADIUS_DP = 26f
        const val RADIUS_MAX_DP = 96f
        const val RADIUS_MIN_DP = 68f
        const val TOUCH_SLOP_DP = 5f
        const val EDGE_GAP_DP = 4f
        const val ORIGIN_RADIUS_DP = 7f
    }
}
