package app.frame.ui

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.frame.R

/** Slides up over the controls with everything that is not needed all the time, so that the pages show only what is. The picture stays in sight. */
@SuppressLint("ViewConstructor")
class Tray(private val a: MainActivity) : FrameLayout(a) {
    /** What stands in a tray. [on] is null for something that is done, and says whether it is on for something that is switched. */
    class Item(val label: String, val on: Boolean? = null, val able: Boolean = true, val name: String = label, val then: () -> Unit)
    class Group(val label: String, val items: List<Item>)

    private val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(10), 0, a.dp(10), a.dp(12)) }
    private val title = a.words("", 15f).apply { typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
    private val box = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; background = a.shape(Ui.PANEL, 16); isClickable = true; elevation = a.dp(12).toFloat()
        addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(16), 0, a.dp(6), 0)
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(a.icon(R.drawable.ic_close, "Close") { close() }) }, MATCH_PARENT, a.dp(50))
        addView(ScrollView(a).apply { addView(list) }, MATCH_PARENT, WRAP_CONTENT)
    }
    val open get() = visibility == View.VISIBLE
    private val back = OnBackInvokedCallback { close() }

    init {
        visibility = View.GONE; setBackgroundColor(0x73000000)
        setOnClickListener { close() }
        addView(box, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    /** At most two thirds of the height, and no wider than a hand reaches. */
    override fun onMeasure(w: Int, h: Int) {
        val wide = View.MeasureSpec.getSize(w); val high = View.MeasureSpec.getSize(h)
        (box.layoutParams as LayoutParams).let { it.width = minOf(wide, a.dp(480)); it.gravity = Gravity.BOTTOM or if (wide > high) Gravity.END else Gravity.CENTER_HORIZONTAL; it.topMargin = if (wide > high) a.dp(8) else high / 3 }
        super.onMeasure(w, h)
    }

    fun show(name: String, vararg groups: Group) = show(name, groups.toList())
    fun show(name: String, groups: List<Group>) {
        title.text = name; list.removeAllViews()
        for (g in groups.filter { it.items.isNotEmpty() }) {
            if (g.label.isNotEmpty()) a.section(g.label, list)
            // Two beside each other, unless words would be cut off.
            val across = if (g.items.all { it.label.length <= 21 }) 2 else 1
            for (l in g.items.chunked(across)) list.addView(LinearLayout(a).apply { for (k in 0 until across) addView(l.getOrNull(k)?.let(::view) ?: View(a), LinearLayout.LayoutParams(0, a.dp(46), 1f).apply { setMargins(a.dp(3), a.dp(3), a.dp(3), a.dp(3)) }) })
        }
        if (!open) a.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, back)
        visibility = View.VISIBLE; (list.parent as ScrollView).scrollTo(0, 0)
    }

    private fun view(i: Item) = a.button(i.label) { close(); i.then() }.apply {
        gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; contentDescription = i.name; isEnabled = i.able; alpha = if (i.able) 1f else .35f
        if (i.on != null) { a.mark(this, i.on); stateDescription = if (i.on) "on" else "off" }
    }

    fun close() { if (!open) return; a.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back); visibility = View.GONE }
}
