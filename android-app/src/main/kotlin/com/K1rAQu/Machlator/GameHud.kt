package com.K1rAQu.Machlator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The HUD over the game: one small card in the app's look (dark glass, a hairline, the system sans with digits of
 * equal width so the numbers do not jump) instead of rows of coloured monospaced text on the picture.
 *
 * Modes (LiveSettings.HUD_*): off; compact: frames per second and the frame time; detailed: also the load of the
 * CPU, the GPU and the memory, the temperatures, the pipeline compiler and, when they apply, FSR 4 and the PC a game
 * is played from. How it looks and where it stands is [HudLook]: a finger drags it to any place, a tap on it asks for its
 * settings ([onTap]). Where a button of the game's controls lies under it the touch is the button's ([takes]); a locked
 * card takes none.
 *
 * Colour means state only: a number is plain until it is a warning (amber: hot, FSR 4 fell back) or a failure (red:
 * about to throttle, shaders stubbed after GPU faults). GameActivity fills the rows; two of them show in every mode,
 * the HUD switched off included: the stub-shader warning and a message of the app itself (quitting, the exit code).
 */
class GameHud(private val ctx: Context) {
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    /** Kept free at the screen's edges. Before [root], which is made with them. */
    private val sideRoom = dp(14f)
    private val topRoom = dp(8f)

    private val sizes = HashMap<TextView, Float>()

    /** A row that can carry an outline of its own: without the card under it white figures are lost on a light picture. */
    private class Row(ctx: Context) : TextView(ctx) {
        private val black = Paint().apply { colorFilter = PorterDuffColorFilter(0xFF000000.toInt(), PorterDuff.Mode.SRC_IN) }
        var outlined = false
            set(v) {
                if (field == v) return
                field = v
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            if (outlined) {
                // Through a layer that turns everything black: the spans of a row bring colours of their own.
                val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), black)
                paint.style = Paint.Style.STROKE
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = textSize * 0.2f
                super.onDraw(canvas)
                paint.style = Paint.Style.FILL
                canvas.restoreToCount(layer)
            }
            super.onDraw(canvas)
        }
    }

    private fun row(size: Float, color: Int, bold: Boolean = false, mono: Boolean = false): TextView = Row(ctx).apply {
        setTextColor(color)
        textSize = size
        typeface = if (mono) Ui.MONO else if (bold) Ui.MEDIUM else Ui.REGULAR
        if (!mono) fontFeatureSettings = "tnum"
        // A soft shadow keeps the text readable when the card itself is made nearly transparent.
        setShadowLayer(3f, 0f, 1f, 0xB0000000.toInt())
        maxLines = 1
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4f), 0, dp(4f), 0)  // room for the outline
        sizes[this] = size
    }

    /** Frames per second and the frame time: the one row of the compact mode. */
    val fps: TextView = row(15f, Ui.TEXT, bold = true)
    /** The app's own word (quitting, the exit code, a PC that is no longer paired): shown in every mode. */
    val message: TextView = row(13f, Ui.TEXT).apply { visibility = View.GONE }
    /** Shaders stubbed after GPU faults: shown in every mode. */
    val warning: TextView = row(12f, Ui.DANGER).apply { visibility = View.GONE }
    val load: TextView = row(12f, Ui.MUTED)
    val temps: TextView = row(12f, Ui.MUTED)
    val pipe: TextView = row(11f, Ui.MUTED)
    val pipe2: TextView = row(11f, Ui.MUTED).apply { visibility = View.GONE }
    val fsr4: TextView = row(11f, Ui.MUTED).apply { visibility = View.GONE }
    val net: TextView = row(11f, Ui.MUTED).apply { visibility = View.GONE }
    /** The last lines of the runtime log (the shader warm-up run, which has no picture to show). */
    val log: List<TextView> = List(LOG_ROWS) { row(10.5f, Ui.MUTED, mono = true) }

    val root: LinearLayout = Card().apply {
        orientation = LinearLayout.VERTICAL
        for (v in listOf(fps, message, warning, load, temps, pipe, pipe2, fsr4, net) + log) addView(v)
        // The full width at most, clear of the screen's rounded corners; the place itself is a shift from there ([place]).
        layoutParams = placeParams(false)
    }

    // ---- its place

    private inner class Card : LinearLayout(ctx) {
        private val screenLaid = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(false) }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            (parent as? View)?.addOnLayoutChangeListener(screenLaid)
        }

        override fun onDetachedFromWindow() {
            (parent as? View)?.removeOnLayoutChangeListener(screenLaid)
            super.onDetachedFromWindow()
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            place(false)
            // At the screen's edge a pull at the card is not Android's back gesture.
            if (changed) systemGestureExclusionRects = if (movable) listOf(Rect(0, 0, r - l, b - t)) else emptyList()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean = finger(e)
    }

    private var look = HudLook(LiveSettings.HUD_FPS)
    private var goalX = Int.MIN_VALUE
    private var goalY = Int.MIN_VALUE

    /** Whether the touch at that point of the screen is the card's, and not that of a button lying under it. */
    var takes: (Float, Float) -> Boolean = { _, _ -> false }
    /** A tap on the card, with the time its finger came down. */
    var onTap: (Long) -> Unit = {}
    /** The card was let go in a new place ([HudLook.x], [HudLook.y]). */
    var onMoved: (Int, Int) -> Unit = { _, _ -> }

    private fun placeParams(wide: Boolean) = FrameLayout.LayoutParams(
        if (wide) FrameLayout.LayoutParams.MATCH_PARENT else FrameLayout.LayoutParams.WRAP_CONTENT,
        FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT).apply { setMargins(sideRoom, topRoom, sideRoom, topRoom) }

    /** The part of the screen an open panel takes, from left to right; nothing when both are the same. */
    private var coveredFrom = 0
    private var coveredTo = 0

    /** The panel has opened over the screen between [from] and [to] (closed: 0, 0): the card moves out from under it. */
    fun cover(from: Int, to: Int) {
        coveredFrom = from
        coveredTo = to
        place(true)
    }

    private fun besidePanel(x: Int, screen: Int) = HudPlace.clear(x, screen, root.width, sideRoom, coveredFrom, coveredTo)

    /** The card to where its share of the free room puts it. */
    private fun place(smooth: Boolean) {
        val screen = root.parent as? View ?: return
        if (dragging || screen.width == 0 || root.width == 0) return
        val x = besidePanel(HudPlace.at(look.x, screen.width, root.width, sideRoom), screen.width)
        val y = HudPlace.at(look.y, screen.height, root.height, topRoom)
        if (x == goalX && y == goalY) return  // it stands there, or is on its way
        goalX = x
        goalY = y
        root.animate().cancel()
        val shiftX = (x - root.left).toFloat()
        val shiftY = (y - root.top).toFloat()
        if (smooth) root.animate().translationX(shiftX).translationY(shiftY).setDuration(MOVE_MS).setInterpolator(Motion.EASE).start()
        else {
            root.translationX = shiftX
            root.translationY = shiftY
        }
    }

    // ---- a finger on it

    private val movable: Boolean get() = !look.locked && look.mode != LiveSettings.HUD_OFF && look.mode != LiveSettings.HUD_FULL_LOG
    private val slop = dp(7f)
    private var pointer = -1
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var fromX = 0f
    private var fromY = 0f
    private var dragging = false

    /** That point of the screen lies on the card. */
    fun holds(x: Float, y: Float): Boolean =
        root.visibility == View.VISIBLE && x >= root.x && y >= root.y && x < root.x + root.width && y < root.y + root.height

    private fun finger(e: MotionEvent): Boolean {
        val screen = root.parent as? View ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!movable || !takes(root.x + e.x, root.y + e.y)) return false
                pointer = e.getPointerId(0)
                downAt = e.eventTime
                downX = e.rawX
                downY = e.rawY
                fromX = root.x
                fromY = root.y
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pointer)
                if (i < 0) return true
                val dx = e.getRawX(i) - downX
                val dy = e.getRawY(i) - downY
                if (!dragging) {
                    if (dx * dx + dy * dy < slop.toFloat() * slop) return true
                    dragging = true
                    goalX = Int.MIN_VALUE
                    root.animate().cancel()
                    paintCard()
                }
                val x = (fromX + dx).toInt().coerceIn(sideRoom, (screen.width - root.width - sideRoom).coerceAtLeast(sideRoom))
                val y = (fromY + dy).toInt().coerceIn(topRoom, (screen.height - root.height - topRoom).coerceAtLeast(topRoom))
                root.x = besidePanel(x, screen.width).toFloat()
                root.y = y.toFloat()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pointer = -1
                if (dragging) {
                    dragging = false
                    val x = HudPlace.settle(HudPlace.share(root.x.toInt(), screen.width, root.width, sideRoom), middle = true)
                    val y = HudPlace.settle(HudPlace.share(root.y.toInt(), screen.height, root.height, topRoom), middle = false)
                    look = look.copy(x = x, y = y)
                    paintCard()
                    place(true)
                    onMoved(x, y)
                } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                    root.performClick()
                    onTap(downAt)
                }
            }
        }
        return true
    }

    // ---- its look

    /** Its settings are open beside it: a ring says whose they are. */
    var chosen = false
        set(v) {
            field = v
            paintCard()
        }

    private fun paintCard() {
        val k = look.scale / 100f
        val ring = chosen || dragging
        root.background = if (!look.background && !ring) null
            else RoundDrawable(if (look.background) Ui.alpha(Ui.BG, 0xCC) else 0, if (ring) Ui.ACCENT else Ui.alpha(Ui.LINE, 0xCC),
                density * if (ring) 2f else 1f, 12f * density * k)
        root.setPadding(dp(7f * k), dp(6f * k), dp(7f * k), dp(7f * k))
    }

    /** "label value   label value": the labels quiet, the values in the text colour (or the colour they carry). */
    fun line(vararg parts: Pair<String, CharSequence>): CharSequence {
        val sb = SpannableStringBuilder()
        for ((label, value) in parts) {
            if (sb.isNotEmpty()) sb.append("   ")
            if (label.isNotEmpty()) sb.append(label).append(' ')
            val start = sb.length
            sb.append(value)
            // A value that brought its own colour keeps it; the rest of the value takes the text colour.
            if (value !is Spanned || value.getSpans(0, value.length, ForegroundColorSpan::class.java).isEmpty()) {
                sb.setSpan(ForegroundColorSpan(Ui.TEXT), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    /** A value in a state colour (Ui.WARN, Ui.DANGER). */
    fun colored(text: String, color: Int): CharSequence = SpannableStringBuilder(text).apply {
        setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** The first row: "58.3 fps  17.2 ms", and "→ 116.6" when frame generation adds frames. */
    fun setFps(fpsText: String, frameMs: String, generated: String) {
        val sb = SpannableStringBuilder(fpsText).append(" fps")
        if (generated.isNotEmpty()) sb.append(" → ").append(generated)
        val start = sb.length
        sb.append("   ").append(frameMs)
        sb.setSpan(ForegroundColorSpan(Ui.MUTED), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(android.text.style.RelativeSizeSpan(0.82f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        fps.text = sb
    }

    /**
     * True: the card is not on screen whatever the mode. The game screen holds it while a start stands upright (the
     * card is placed for a screen on its side and comes with it). A message or a warning of the app ends the hold:
     * those are always shown.
     */
    var held = false
        set(v) {
            field = v
            show(wanted)
        }

    /** What the mode and the messages ask for; [held] keeps a visible card off the screen. */
    private var wanted = View.VISIBLE

    private fun show(visibility: Int) {
        wanted = visibility
        root.visibility = if (held && visibility == View.VISIBLE) View.INVISIBLE else visibility
    }

    /** A message of the app itself; it stays on screen whatever the mode. */
    fun say(text: String) {
        message.text = text
        message.visibility = View.VISIBLE
        held = false
        show(View.VISIBLE)
    }

    /** The stub-shader warning (shown with the HUD off too). */
    fun warn(text: String) {
        warning.text = text
        warning.visibility = View.VISIBLE
        held = false
        show(View.VISIBLE)
    }

    /** Rows by mode, the card's place, opacity and size. */
    fun apply(to: HudLook) {
        val moved = to.x != look.x || to.y != look.y
        val wide = to.mode == LiveSettings.HUD_FULL_LOG
        if (wide != (look.mode == LiveSettings.HUD_FULL_LOG)) root.layoutParams = placeParams(wide)
        look = to
        val mode = to.mode
        val always = warning.visibility == View.VISIBLE || message.visibility == View.VISIBLE
        show(if (mode == LiveSettings.HUD_OFF && !always) View.GONE else View.VISIBLE)
        fps.visibility = if (mode == LiveSettings.HUD_OFF) View.GONE else View.VISIBLE
        val full = if (mode >= LiveSettings.HUD_FULL) View.VISIBLE else View.GONE
        load.visibility = full
        temps.visibility = full
        // The pipeline rows are a debugging aid: the detailed mode shows them only when the overlay's Debug page asks
        // for them (user, 2026-12-10).
        pipe.visibility = if (showsPipelines) View.VISIBLE else View.GONE
        if (!showsPipelines) pipe2.visibility = View.GONE
        if (full != View.VISIBLE) {
            fsr4.visibility = View.GONE
            net.visibility = View.GONE
        }
        val logRows = if (wide) View.VISIBLE else View.GONE
        for (r in log) r.visibility = logRows
        root.alpha = to.opacity.coerceIn(20, 100) / 100f
        val k = to.scale.coerceIn(HudPlace.SCALE_MIN, HudPlace.SCALE_MAX) / 100f
        for ((v, s) in sizes) {
            v.textSize = s * k
            (v as Row).outlined = !to.background
        }
        paintCard()
        if (moved) place(true)
    }

    /** Whether the rows of the detailed mode are on screen (GameActivity fills them only then). */
    val detailed: Boolean get() = look.mode >= LiveSettings.HUD_FULL

    /** Whether the pipeline rows are on screen: the detailed mode with the Debug switch on, or the warm-up run's log mode. */
    val showsPipelines: Boolean get() = look.mode == LiveSettings.HUD_FULL_LOG || (look.mode >= LiveSettings.HUD_FULL && look.pipelines)

    companion object {
        const val LOG_ROWS = 3
        private const val MOVE_MS = 240L
    }
}
