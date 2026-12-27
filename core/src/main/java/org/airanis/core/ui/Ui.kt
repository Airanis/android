package org.airanis.core.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import org.airanis.core.R

/**
 * One way to make a top bar, a group of rows, a button, a chip or a field, so that every screen and mini-app
 * looks alike. Colors are resources (res/values/colors.xml: airanis_*), which an app overrides to restyle
 * everything; titles use Source Serif 4, text Inter.
 */
object Ui {
    private fun color(c: Context, dark: Int, light: Int) = ContextCompat.getColor(c, if (Look.light(c)) light else dark)
    fun bg(c: Context) = color(c, R.color.airanis_background, R.color.airanis_light_background)
    fun surface(c: Context) = color(c, R.color.airanis_surface, R.color.airanis_light_surface)
    fun surface2(c: Context) = color(c, R.color.airanis_surface2, R.color.airanis_light_surface2)
    fun line(c: Context) = color(c, R.color.airanis_line, R.color.airanis_light_line)
    fun fg(c: Context) = color(c, R.color.airanis_on_background, R.color.airanis_light_on_background)
    fun muted(c: Context) = color(c, R.color.airanis_muted, R.color.airanis_light_muted)
    fun accent(c: Context) = color(c, R.color.airanis_accent, R.color.airanis_light_accent)
    fun danger(c: Context) = color(c, R.color.airanis_danger, R.color.airanis_light_danger)
    fun ok(c: Context) = color(c, R.color.airanis_ok, R.color.airanis_light_ok)
    fun busy(c: Context) = color(c, R.color.airanis_busy, R.color.airanis_light_busy)

    // ---- coloured icons (Settings › Appearance): each entry of the menus keeps its own colour --------------------

    private fun look(c: Context) = c.applicationContext.getSharedPreferences("airanis_look", Context.MODE_PRIVATE)
    fun colouredIcons(c: Context): Boolean = look(c).getBoolean("coloured_icons", org.airanis.core.Airanis.config.colouredIcons)
    fun setColouredIcons(c: Context, on: Boolean) = look(c).edit().putBoolean("coloured_icons", on).apply()

    /** Strokes readable on the light and the dark background alike. */
    private val ICON_COLOURS = intArrayOf(0xFF5B8DEF.toInt(), 0xFFE0675A.toInt(), 0xFF3FAE8C.toInt(), 0xFFE5A03A.toInt(),
        0xFFA46FD8.toInt(), 0xFF3AA7C9.toInt(), 0xFFD96AA0.toInt(), 0xFF8A9A3B.toInt(), 0xFFCC7A45.toInt(), 0xFF6F7FD8.toInt())
    /** The usual entries get colours that differ from their neighbours; others one from their name. */
    private val ICON_ORDER = listOf("new_chat", "projects", "library", "memory", "email", "tasks", "calendar", "notes",
        "reminders", "scheduled", "actions", "jobs", "pinned_messages", "archives", "settings", "help", "account",
        "messages", "assistant", "temporary", "search", "vault", "artifacts")

    /** The colour of the icon of [key] (a menu action, "miniapp:<id>"…) when coloured icons are on, else [plain]. */
    fun iconColor(c: Context, key: String, plain: Int): Int {
        if (!colouredIcons(c)) return plain
        val i = ICON_ORDER.indexOf(key).takeIf { it >= 0 } ?: Math.floorMod(key.hashCode(), ICON_COLOURS.size)
        return ICON_COLOURS[i % ICON_COLOURS.size]
    }
    fun userBubble(c: Context) = color(c, R.color.airanis_user_bubble, R.color.airanis_light_user_bubble)
    fun primary(c: Context) = color(c, R.color.airanis_primary, R.color.airanis_light_primary)
    fun onPrimary(c: Context) = color(c, R.color.airanis_on_primary, R.color.airanis_light_on_primary)

    const val GUTTER = 16
    /** Touch feedback seen on the light and the dark background alike. */
    private const val TOUCH = 0x33888890

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()
    fun dpf(c: Context, v: Float) = v * c.resources.displayMetrics.density

    private val fonts = HashMap<Int, Typeface>()
    private fun font(c: Context, res: Int, fallback: Typeface) =
        fonts.getOrPut(res) { runCatching { ResourcesCompat.getFont(c, res) }.getOrNull() ?: fallback }

    fun sans(c: Context) = font(c, R.font.inter, Typeface.DEFAULT)
    fun sansMedium(c: Context) = font(c, R.font.inter_medium, Typeface.DEFAULT)
    fun sansSemi(c: Context) = font(c, R.font.inter_semibold, Typeface.DEFAULT_BOLD)
    fun serif(c: Context) = font(c, R.font.source_serif, Typeface.SERIF)

    enum class T(val sp: Float, val kind: Int) {
        DISPLAY(28f, 3), TITLE(20f, 3), HEADLINE(18f, 2), BODY(16f, 0), BODY_M(16f, 1),
        SMALL(14f, 0), LABEL(14f, 1), SECTION(13.5f, 2), CAPTION(12f, 0),
    }

    fun face(c: Context, t: T): Typeface = when (t.kind) { 3 -> serif(c); 2 -> sansSemi(c); 1 -> sansMedium(c); else -> sans(c) }

    fun text(c: Context, s: CharSequence, t: T = T.BODY, color: Int = fg(c), lines: Int = 0): TextView = TextView(c).apply {
        text = s; textSize = t.sp; typeface = face(c, t); setTextColor(color)
        if (t == T.BODY || t == T.SMALL) setLineSpacing(0f, 1.18f)
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

    fun round(fill: Int, radiusDp: Float, c: Context, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dpf(c, radiusDp); stroke?.let { setStroke(dp(c, 1), it) }
    }

    fun oval(fill: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }

    fun pressable(c: Context, shape: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf(TOUCH), shape, shape.constantState?.newDrawable()?.mutate() ?: shape)

    /** Touch feedback only, drawn inside whatever holds the row (so a group keeps its rounded corners). */
    fun ripple(): Drawable = RippleDrawable(ColorStateList.valueOf(TOUCH), null, android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()))

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun bounce(v: View, scale: Float = 0.96f) = v.setOnTouchListener { view, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> view.animate().scaleX(scale).scaleY(scale).setDuration(80).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        false
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) = LinearLayout.LayoutParams(w, h)
    fun column(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    fun row(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun window(a: Activity) {
        a.window.decorView.setBackgroundColor(bg(a))
        @Suppress("DEPRECATION") run { a.window.statusBarColor = bg(a); a.window.navigationBarColor = bg(a) }
        androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView).apply {
            isAppearanceLightStatusBars = Look.light(a); isAppearanceLightNavigationBars = Look.light(a)
        }
    }

    /** Standard screen: top bar and scrolling content. Returns the content column. */
    fun scrollScreen(a: Activity, bar: View): LinearLayout {
        window(a)
        val content = column(a).apply { setPadding(dp(a, GUTTER), dp(a, 4), dp(a, GUTTER), dp(a, 32)) }
        a.setContentView(column(a).apply {
            setBackgroundColor(bg(a))
            addView(bar, lp())
            addView(ScrollView(a).apply { isFillViewport = true; addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        return content
    }

    // ---- Accessibility: what TalkBack says a view is, and room for the finger ----

    /** Said as a button (or a switch…), not as a text one can touch. */
    fun role(v: View, name: String, more: (androidx.core.view.accessibility.AccessibilityNodeInfoCompat) -> Unit = {}) =
        androidx.core.view.ViewCompat.setAccessibilityDelegate(v, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = name
                more(info)
            }
        })
    const val BUTTON = "android.widget.Button"

    /** A title: TalkBack goes from one to the next. */
    fun <V : View> heading(v: V): V = v.apply { androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }

    const val FINGER = 48
    /** A small button answers to touches around it, up to [FINGER] dp, half-way to its neighbour at most. */
    fun reach(v: View) = v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            val p = v.parent as? ViewGroup ?: return
            (p.touchDelegate as? Reach ?: Reach(p).also { p.touchDelegate = it }).views += v
        }
        override fun onViewDetachedFromWindow(v: View) { ((v.parent as? ViewGroup)?.touchDelegate as? Reach)?.views?.remove(v) }
    })

    /** Several small buttons in one holder (Android's own delegate knows one). */
    private class Reach(private val holder: ViewGroup) : android.view.TouchDelegate(android.graphics.Rect(), holder) {
        val views = LinkedHashSet<View>()
        private var held: View? = null
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) held = views.filter { it.isShown && it.isEnabled && it.parent === holder }.map { v ->
                val dx = maxOf(v.left - e.x, e.x - v.right, 0f); val dy = maxOf(v.top - e.y, e.y - v.bottom, 0f)
                Triple(v, dx <= (dp(v.context, FINGER) - v.width).coerceAtLeast(0) / 2f && dy <= (dp(v.context, FINGER) - v.height).coerceAtLeast(0) / 2f, dx + dy)
            }.filter { it.second }.minByOrNull { it.third }?.first
            val v = held ?: return false
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) held = null
            val inside = MotionEvent.obtain(e).apply { setLocation(v.width / 2f, v.height / 2f) }
            return v.dispatchTouchEvent(inside).also { inside.recycle() }
        }
    }

    /** Round grey button with an icon. */
    fun iconButton(c: Context, iconRes: Int, description: CharSequence, sizeDp: Int = 42, onClick: () -> Unit): View =
        FrameLayout(c).apply {
            background = pressable(c, oval(surface2(c)))
            contentDescription = description
            addView(ImageView(c).apply { setImageResource(iconRes); setColorFilter(fg(c)) },
                FrameLayout.LayoutParams(dp(c, 22), dp(c, 22), Gravity.CENTER))
            setOnClickListener { onClick() }
            role(this, BUTTON); reach(this)
            bounce(this, 0.92f)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
        }

    /** The same with a drawing of its own (a mini-app's action); its name shows on a long press. */
    fun iconButton(c: Context, icon: Drawable, description: CharSequence, sizeDp: Int = 44, onClick: () -> Unit): View =
        iconButton(c, R.drawable.airanis_ic_apps, description, sizeDp, onClick).apply {
            ((this as FrameLayout).getChildAt(0) as ImageView).apply { clearColorFilter(); setImageDrawable(icon.apply { setTint(fg(c)) }) }
            minimumWidth = dp(c, sizeDp); minimumHeight = dp(c, sizeDp)     // a line that wraps does not read the layout size
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, description)
        }

    class Action(val iconRes: Int, val description: CharSequence, val onClick: () -> Unit)

    /** Top bar: round button on the left (back by default), centred serif title, up to three actions on the right. */
    fun topBar(a: Activity, title: CharSequence, leftIcon: Int = R.drawable.airanis_ic_back,
               onLeft: () -> Unit = { a.finish() }, actions: List<Action> = emptyList()): View = FrameLayout(a).apply {
        setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10))
        addView(iconButton(a, leftIcon, a.getString(R.string.airanis_back), onClick = onLeft),
            FrameLayout.LayoutParams(dp(a, 42), dp(a, 42), Gravity.START or Gravity.CENTER_VERTICAL))
        // The title takes the room between the left button and the actions (centred in it: on the screen's centre when
        // there is one action or none); never under a button. Three actions or more: smaller ones.
        val many = actions.size > 2
        val size = if (many) 38 else 42
        val gap = if (many) 4 else 8
        val end = dp(a, 12 + maxOf(1, actions.size) * (size + gap))
        // Placed from the start (not CENTER: FrameLayout shifts a centred child by unequal margins, and the title then ran
        // under the menu button when there were three actions or more); the text itself is centred in its room.
        // A touch on the title: back to the home page (the chat screen sets its own, see ChatActivity).
        val titleView = text(a, title, T.TITLE, lines = 1).apply {
            gravity = Gravity.CENTER; tag = "title"
            contentDescription = null
            heading(this)
            setOnClickListener { ChatActivity.home(a) }
        }
        val start = dp(a, if (many) 58 else 62)
        addView(titleView, FrameLayout.LayoutParams(-1, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = start; marginEnd = end })
        addView(row(a).apply {
            actions.forEachIndexed { i, act ->
                addView(iconButton(a, act.iconRes, act.description, sizeDp = size, onClick = act.onClick).apply { tag = "action_$i" },
                    LinearLayout.LayoutParams(dp(a, size), dp(a, size)).apply { if (i > 0) marginStart = dp(a, gap) })
            }
            // The room of the buttons shown (a hidden one, such as "erase" on the home page, takes none).
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val want = maxOf(v.width + dp(a, gap), start)
                val lp = titleView.layoutParams as FrameLayout.LayoutParams
                if (lp.marginEnd != want) titleView.post { lp.marginEnd = want; titleView.layoutParams = lp }
            }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
    }

    fun section(c: Context, title: CharSequence) = heading(text(c, title, T.SECTION, muted(c))).apply {
        setPadding(dp(c, 6), dp(c, 20), 0, dp(c, 8))
    }

    /** Rounded card holding rows separated by thin lines. */
    fun group(c: Context, vararg rows: View): LinearLayout = column(c).apply {
        background = round(surface(c), 22f, c)
        clipToOutline = true
        rows.forEachIndexed { i, r ->
            if (i > 0) addView(View(c).apply { setBackgroundColor(line(c)) },
                LinearLayout.LayoutParams(-1, dp(c, 1)).apply { marginStart = dp(c, 16) })
            addView(r, lp())
        }
    }

    fun listRow(c: Context, title: CharSequence, subtitle: CharSequence = "", color: Int = fg(c), onClick: (() -> Unit)? = null): View =
        column(c).apply {
            setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14))
            addView(text(c, title, T.BODY, color, 2))
            if (subtitle.isNotEmpty()) addView(text(c, subtitle, T.SMALL, muted(c), 3).apply { setPadding(0, dp(c, 2), 0, 0) })
            if (onClick != null) { background = ripple(); setOnClickListener { onClick() }; role(this, BUTTON) }
        }

    /** A row with a switch; a touch on the row toggles it, or calls [onRowClick] when given (the switch still toggles). */
    fun switchRow(c: Context, title: CharSequence, subtitle: CharSequence, checked: Boolean, onRowClick: (() -> Unit)? = null,
                  onChange: (Boolean) -> Unit): View =
        row(c).apply {
            setPadding(dp(c, 16), dp(c, 12), dp(c, 12), dp(c, 12))
            addView(column(c).apply {
                addView(text(c, title, T.BODY))
                if (subtitle.isNotEmpty()) addView(text(c, subtitle, T.SMALL, muted(c)).apply { setPadding(0, dp(c, 2), 0, 0) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val sw = SwitchCompat(c).apply {
                isChecked = checked
                thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(0xFFF4F4F5.toInt(), muted(c)))
                trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent(c), surface2(c)))
                setOnCheckedChangeListener { _, v -> onChange(v) }
            }
            addView(sw)
            // One thing for TalkBack, "title, on": the row itself; when it opens something else, the switch has its own name.
            if (onRowClick == null) {
                sw.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; sw.isFocusable = false
                role(this, "android.widget.Switch") { it.isCheckable = true; it.isChecked = sw.isChecked }
            } else { sw.contentDescription = title; role(this, BUTTON) }
            if (onRowClick != null) background = ripple()
            setOnClickListener { if (onRowClick != null) onRowClick() else sw.toggle() }
        }

    fun button(c: Context, label: CharSequence, primaryStyle: Boolean = true, onClick: () -> Unit): TextView =
        text(c, label, T.LABEL, if (primaryStyle) onPrimary(c) else fg(c)).apply {
            gravity = Gravity.CENTER
            setPadding(dp(c, 20), dp(c, 13), dp(c, 20), dp(c, 13))
            background = pressable(c, round(if (primaryStyle) primary(c) else surface2(c), 50f, c))
            setOnClickListener { onClick() }
            role(this, BUTTON); reach(this)
            bounce(this)
        }

    fun chip(c: Context, label: CharSequence, selected: Boolean, onClick: () -> Unit): TextView =
        text(c, label, T.LABEL, if (selected) fg(c) else muted(c)).apply {
            setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
            isSelected = selected
            background = pressable(c, round(if (selected) surface2(c) else surface(c), 50f, c, if (selected) accent(c) else line(c)))
            setOnClickListener { onClick() }
            role(this, BUTTON); reach(this)
        }

    fun field(c: Context, hint: CharSequence, value: String = ""): EditText = EditText(c).apply {
        setText(value); this.hint = hint; textSize = 16f; typeface = sans(c)
        setTextColor(fg(c)); setHintTextColor(muted(c))
        background = round(surface2(c), 16f, c)
        setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12))
    }
}
