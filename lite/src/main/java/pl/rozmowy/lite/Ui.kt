package pl.rozmowy.lite

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

// Kolory takie jak w pełnych Rozmowach
const val INK = 0xFF10130F.toInt()
const val PANEL = 0xFF191D18.toInt()
const val PANEL2 = 0xFF242A22.toInt()
const val LIME = 0xFFB7EE9D.toInt()
const val BLUE = 0xFF8FC8FF.toInt()
const val SOFT = 0xFFE7EAE3.toInt()
const val MUTED = 0xFF92998D.toInt()
const val ERROR = 0xFFFF9E91.toInt()

fun Activity.dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

fun Activity.rounded(color: Int, radius: Int = 12, stroke: Int? = null) = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(radius).toFloat()
    if (stroke != null) setStroke(dp(1), stroke)
}

fun Activity.column(padding: Int = 20): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    setBackgroundColor(INK)
    // Ekrany bez marginesu wypełniają okno – one same omijają pasek stanu.
    fitsSystemWindows = padding == 0
}

fun Activity.text(value: String, size: Float = 15f, color: Int = SOFT, bold: Boolean = false): TextView = TextView(this).apply {
    text = value; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    if (bold) setTypeface(typeface, Typeface.BOLD)
}

fun Activity.field(hint: String, password: Boolean = false, email: Boolean = false): EditText = EditText(this).apply {
    this.hint = hint; setHintTextColor(MUTED); setTextColor(SOFT); setSingleLine(true)
    background = rounded(INK, 12, PANEL2)
    setPadding(dp(14), dp(12), dp(14), dp(12))
    inputType = when {
        password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        email -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
    typeface = Typeface.DEFAULT
}

fun Activity.button(label: String, primary: Boolean = true, onClick: () -> Unit): Button = Button(this).apply {
    text = label; isAllCaps = false; setTextColor(if (primary) INK else LIME)
    setTypeface(typeface, Typeface.BOLD)
    background = rounded(if (primary) LIME else PANEL2, 12)
    setOnClickListener { onClick() }
}

fun Activity.link(label: String, color: Int = LIME, onClick: () -> Unit): TextView = text(label, 14f, color, true).apply {
    gravity = Gravity.CENTER; setPadding(dp(8), dp(12), dp(8), dp(12)); setOnClickListener { onClick() }
}

fun Activity.brand(size: Int = 48): TextView = TextView(this).apply {
    text = "r."; gravity = Gravity.CENTER; setTextColor(INK); setTypeface(typeface, Typeface.BOLD)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size / 2f)
    background = rounded(BLUE, size / 3)
    layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    minHeight = dp(size); minimumHeight = dp(size)
}

fun LinearLayout.add(view: View, topMargin: Int = 0, weight: Float = 0f, width: Int = ViewGroup.LayoutParams.MATCH_PARENT): View {
    val lp = LinearLayout.LayoutParams(width, if (weight > 0f && orientation == LinearLayout.VERTICAL) 0 else ViewGroup.LayoutParams.WRAP_CONTENT, weight)
    if (weight > 0f && orientation == LinearLayout.HORIZONTAL) lp.width = 0
    lp.topMargin = (topMargin * view.resources.displayMetrics.density).toInt()
    addView(view, lp)
    return view
}

fun Activity.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

fun initials(name: String): String = name.trim().split(Regex("\\s+")).take(2).mapNotNull { it.firstOrNull()?.uppercaseChar() }.joinToString("").ifBlank { "?" }

fun Activity.avatar(label: String, color: Int = PANEL2, size: Int = 42): TextView = TextView(this).apply {
    text = label; gravity = Gravity.CENTER; setTextColor(if (color == PANEL2) LIME else INK); setTypeface(typeface, Typeface.BOLD)
    background = rounded(color, size / 3)
    layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    minHeight = dp(size); minimumHeight = dp(size)
}

@Suppress("unused") private val transparent = Color.TRANSPARENT
