package com.kakario.homecctv

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** 화면 공통 색과 부품. 설명 글과 이모지는 쓰지 않고, 아이콘은 직접 그린 PNG만 쓴다. */
object C {
    val ink = Color.parseColor("#1A212E")
    val sub = Color.parseColor("#6B7480")
    val line = Color.parseColor("#E3E6EA")
    val accent = Color.parseColor("#1F6FEB")
    val on = Color.parseColor("#1FA971")
    val off = Color.parseColor("#A6ADB7")
    val red = Color.parseColor("#D93A3A")
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()

fun Context.round(color: Int, radius: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (stroke != null) setStroke(maxOf(1, dp(1)), stroke)
}

private fun Context.pressable(normal: Int, pressed: Int, radius: Int, stroke: Int? = null): Drawable = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_pressed), round(pressed, radius, stroke))
    addState(intArrayOf(), round(normal, radius, stroke))
}

fun Context.text(s: String, size: Float, color: Int = C.ink, bold: Boolean = false): TextView = TextView(this).apply {
    text = s
    textSize = size
    setTextColor(color)
    if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
}

fun TextView.oneLine() = apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }

fun Context.icon(res: Int, tint: Int = C.ink, desc: String? = null, onClick: ((View) -> Unit)? = null): ImageView = ImageView(this).apply {
    setImageResource(res)
    setColorFilter(tint, PorterDuff.Mode.SRC_IN)
    scaleType = ImageView.ScaleType.FIT_CENTER
    setPadding(dp(12), dp(12), dp(12), dp(12))
    contentDescription = desc
    if (onClick != null) {
        background = pressable(Color.TRANSPARENT, Color.parseColor("#22808080"), 24)
        setOnClickListener(onClick)
    }
}

fun Context.button(s: String, primary: Boolean = true, onClick: () -> Unit): TextView =
    text(s, 16f, if (primary) Color.WHITE else C.ink, true).apply {
        gravity = Gravity.CENTER
        background = if (primary) pressable(C.accent, Color.parseColor("#1759BF"), 12)
        else pressable(Color.WHITE, C.line, 12, C.line)
        isClickable = true
        setOnClickListener { onClick() }
    }

fun Context.field(hint: String, value: String, type: Int): EditText = EditText(this).apply {
    this.hint = hint
    inputType = type
    typeface = Typeface.DEFAULT
    setText(value)
    textSize = 16f
    setTextColor(C.ink)
    setHintTextColor(ColorStateList.valueOf(C.off))
    background = round(Color.WHITE, 12, C.line)
    setPadding(dp(14), dp(13), dp(14), dp(13))
    setSingleLine()
}

fun row(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
fun col(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

fun lp(w: Int, h: Int, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
    LinearLayout.LayoutParams(w, h, weight).apply { setMargins(l, t, r, b) }

/** 위쪽 제목 줄: 뒤로 + 제목 + 오른쪽 아이콘들 */
fun Activity.header(title: String, back: Boolean, vararg actions: View): LinearLayout = row(this).apply {
    setPadding(dp(if (back) 4 else 20), dp(8), dp(8), dp(8))
    if (back) addView(icon(R.drawable.ic_back, desc = "뒤로") { finish() }, lp(dp(48), dp(48)))
    addView(text(title, 21f, bold = true).oneLine(), lp(0, WRAP, 1f))
    actions.forEach { addView(it, lp(dp(48), dp(48))) }
}
