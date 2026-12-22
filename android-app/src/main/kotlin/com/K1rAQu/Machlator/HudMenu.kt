package com.K1rAQu.Machlator

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Outline
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast

/**
 * What a tap on the HUD opens beside it: its size and opacity, the card behind the figures, how much it says, the lock.
 * The same settings stand in the panel; here the picture is in full view while they are tried. The game goes on under it;
 * a touch beside it closes it and is not the game's. [changed]: a value moved, [LiveSettings] has it.
 */
class HudMenu(private val activity: Activity, private val hud: GameHud, private val live: LiveSettings, private val changed: () -> Unit) {
    private val ui = UiKit(activity, touch = true)
    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    private var layer: FrameLayout? = null
    private var box: LinearLayout? = null
    /** The touch that closed it: the tap on the HUD it ends in must not open it again. */
    private var closedBy = -1L

    /** A tap on the HUD whose touch began at [touch]. */
    fun toggle(touch: Long, over: FrameLayout) {
        if (touch == closedBy) return
        if (!close()) open(over)
    }

    /** False: it was not open. */
    fun close(): Boolean {
        val l = layer ?: return false
        layer = null
        hud.chosen = false
        box?.animate()?.alpha(0f)?.setDuration(Motion.OUT_MS)?.withEndAction { (l.parent as? FrameLayout)?.removeView(l) }?.start()
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun open(over: FrameLayout) {
        val l = object : FrameLayout(activity) {
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked != MotionEvent.ACTION_DOWN || layer !== this) return layer === this
                closedBy = e.eventTime
                close()
                // On the card itself: the same touch goes on to drag it.
                return !hud.holds(e.x, e.y)
            }
        }
        val b = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = RoundDrawable(Ui.SURFACE, Ui.LINE, dp(1).toFloat(), dp(22).toFloat())
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(22).toFloat())
            }
            elevation = dp(12).toFloat()
            isClickable = true
            setPadding(dp(16), dp(2), dp(16), dp(14))
        }
        b.addView(ui.slider(str(R.string.hud_menu_size), HudPlace.SCALE_MIN, HudPlace.SCALE_MAX, live.hudScale, { "$it %" },
            onChange = { live.hudScale = it; changed() }, onDone = { save(); beside(true) }, step = 5).first)
        b.addView(ui.slider(str(R.string.opacity), 20, 100, live.hudOpacity, { "$it %" },
            onChange = { live.hudOpacity = it; changed() }, onDone = { save() }, step = 5).first)
        b.addView(ui.chips(listOf(str(R.string.hud_menu_background), str(R.string.detailed), str(R.string.hud_menu_lock)), 3,
            isOn = { i -> when (i) { 0 -> live.hudBackground; 1 -> live.hudMode >= LiveSettings.HUD_FULL; else -> live.hudLocked } }) { i ->
            when (i) {
                0 -> live.hudBackground = !live.hudBackground
                1 -> live.hudMode = if (live.hudMode >= LiveSettings.HUD_FULL) LiveSettings.HUD_FPS else LiveSettings.HUD_FULL
                else -> {
                    live.hudLocked = true
                    close()
                    Toast.makeText(activity, str(R.string.hud_locked_how_to_unlock), Toast.LENGTH_LONG).show()
                }
            }
            changed()
            save()
            // The card has another size when it is laid out again.
            if (i == 1) hud.root.post { beside(true) }
        }.first, ui.full(b, 10))
        l.addView(b, FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT))
        layer = l
        box = b
        hud.chosen = true
        over.addView(l, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        l.elevation = dp(20).toFloat()
        l.outlineProvider = null
        b.measure(View.MeasureSpec.makeMeasureSpec(dp(300), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        beside(false)
        b.alpha = 0f
        b.scaleX = 0.94f
        b.scaleY = 0.94f
        b.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(170L).setInterpolator(Motion.EASE).start()
    }

    private fun save() = live.save(activity)

    /** To its place next to the card. Not while a slider is held: it would move away from under the finger. */
    private fun beside(smooth: Boolean) {
        val b = box ?: return
        val screen = hud.root.parent as? View ?: return
        if (layer == null) return
        val c = hud.root
        val (x, y) = HudPlace.beside(c.x.toInt(), c.y.toInt(), c.x.toInt() + c.width, c.y.toInt() + c.height, dp(300), b.measuredHeight,
            screen.width, screen.height, dp(10), dp(8))
        if (smooth) b.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(x.toFloat()).translationY(y.toFloat()).setDuration(200L).setInterpolator(Motion.EASE).start()
        else {
            b.translationX = x.toFloat()
            b.translationY = y.toFloat()
        }
    }
}
