package com.K1rAQu.Machlator

import android.app.Activity
import android.content.Context
import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * A list of things to do, slid in from the lower edge over the screen. Like [DropDown] a view on top of the window, not a
 * window of its own (the screen stays full). One at a time; [close] is what Back does.
 */
object Sheet {
    class Item(val icon: Icon, val title: String, val desc: String = "", val danger: Boolean = false, val run: () -> Unit)

    private var closer: (() -> Unit)? = null
    /** What lies over the screen while the sheet is open, null = none is. */
    var layer: View? = null
        private set

    /** Closes the open sheet. False when there is none. */
    fun close(): Boolean {
        val c = closer ?: return false
        closer = null
        c()
        return true
    }

    private fun wide(ctx: Context): Boolean = ctx.resources.configuration.run { screenWidthDp >= 600 }

    fun show(activity: Activity, title: String, items: List<Item>) =
        open(activity) { bottom -> card(activity, title, items, bottom) { item -> close(); item.run() } }

    /** Slides in what [build] makes ([frame]); it is given the height of the system's bar it has to stay clear of. */
    fun open(activity: Activity, build: (Int) -> View) {
        close()
        val decor = activity.window.decorView as FrameLayout
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val floating = wide(activity)
        val bottom = decor.rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())?.bottom ?: 0
        val layer = FrameLayout(activity)
        val scrim = View(activity).apply { setBackgroundColor(0x99000000.toInt()); alpha = 0f }
        val card = build(if (floating) 0 else bottom)
        layer.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        layer.addView(card, lp(activity, bottom))
        layer.setOnClickListener { close() }
        layer.elevation = dp(24).toFloat()
        layer.outlineProvider = null
        decor.addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        this.layer = layer
        val shut = {
            this.layer = null
            layer.setOnClickListener(null)
            layer.isClickable = false
            scrim.animate().alpha(0f).setDuration(180L).start()
            card.animate().translationY(card.height * 0.4f).alpha(0f).setDuration(180L).withEndAction { decor.removeView(layer) }.start()
        }
        closer = shut
        layer.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { if (closer === shut) { closer = null; this@Sheet.layer = null } }
        })
        card.visibility = View.INVISIBLE  // until its height is known
        card.post {
            card.visibility = View.VISIBLE
            card.translationY = card.height.toFloat()
            card.animate().translationY(0f).setDuration(Motion.PAGE_MS).setInterpolator(Motion.EASE).start()
            scrim.animate().alpha(1f).setDuration(Motion.PAGE_MS).start()
        }
    }

    /** Where the card lies: the whole lower edge of a phone held upright, a card of its own on a wider screen. */
    fun lp(ctx: Context, bottom: Int): FrameLayout.LayoutParams {
        val m = ctx.resources.displayMetrics
        fun dp(v: Int) = (v * m.density).toInt()
        val floating = wide(ctx)
        val w = if (floating) minOf(dp(480), m.widthPixels - dp(32)) else FrameLayout.LayoutParams.MATCH_PARENT
        return FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(16)
            if (floating) bottomMargin = bottom + dp(16)
        }
    }

    fun card(ctx: Context, title: String, items: List<Item>, bottom: Int, onPick: (Item) -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val ui = UiKit(ctx)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(20), dp(12), dp(12))
            addView(TextView(ctx).apply {
                text = title
                setTextColor(Ui.TEXT)
                textSize = 21f
                typeface = Ui.BOLD
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(10), 0, dp(10), dp(8))
            })
        }
        for (item in items) col.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(item.icon, if (item.danger) Ui.DANGER else Ui.TEXT))
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = RoundDrawable(if (item.danger) Ui.DANGER_SOFT else Ui.SURFACE_HI, 0, 0f, dp(13).toFloat())
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, 0, 0)
                addView(TextView(ctx).apply {
                    text = item.title
                    setTextColor(if (item.danger) Ui.DANGER else Ui.TEXT)
                    textSize = 16f
                    typeface = Ui.MEDIUM
                })
                if (item.desc.isNotEmpty()) addView(TextView(ctx).apply {
                    text = item.desc
                    setTextColor(Ui.MUTED)
                    textSize = 13f
                    setPadding(0, dp(1), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            ui.tappable(this, 18f)
            setOnClickListener { onPick(item) }
        })
        return frame(ctx, col, bottom)
    }

    /** The sheet itself around [col]. */
    fun frame(ctx: Context, col: View, bottom: Int): View {
        val floating = wide(ctx)
        val radius = (28 * ctx.resources.displayMetrics.density).toInt()
        return ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            isClickable = true  // a touch between two rows does not close it
            background = RoundDrawable(Ui.SURFACE, 0, 0f, radius.toFloat())
            // On the lower edge only the upper corners are round: the lower ones lie below the edge of the clip.
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height + if (floating) 0 else radius, radius.toFloat())
            }
            clipToOutline = true
            if (!floating) background = android.graphics.drawable.ColorDrawable(Ui.SURFACE)
            setPadding(0, 0, 0, bottom)
            addView(col)
        }
    }
}