package com.santiovox.quilproduction.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView

/**
 * Peças das janelas que não usam Compose (roteiro de toques, câmera e realidade aumentada), com as cores do tema escuro do Quil:
 * ficam por cima de outros apps ou da imagem da câmera, por isso não seguem o tema claro.
 */
object PanelViews {
    const val SURFACE = 0xF21E1D28.toInt()
    const val OUTLINE = 0xFF383649.toInt()
    const val TEXT = 0xFFEDEBF6.toInt()
    const val TEXT_SOFT = 0xFFB7B3CB.toInt()
    private const val PRIMARY = 0xFFA99BFF.toInt()
    private const val ON_PRIMARY = 0xFF1B1145.toInt()
    private const val TONAL = 0xE6383551.toInt()
    private const val ON_TONAL = 0xFFECE9FB.toInt()

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Fundo arredondado que responde ao toque e mostra um contorno claro quando o foco do teclado ou do controle está nele. */
    private fun background(c: Context, color: Int, ripple: Int): Drawable {
        fun shape(focused: Boolean) = GradientDrawable().apply { setColor(color); cornerRadius = c.dp(28).toFloat(); if (focused) setStroke(c.dp(3), 0xFFFFFFFF.toInt()) }
        val states = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), shape(true)); addState(intArrayOf(), shape(false)) }
        return RippleDrawable(ColorStateList.valueOf(ripple), states, shape(false))
    }

    fun button(c: Context, label: String, icon: Int, primary: Boolean = false, onClick: () -> Unit) = Button(c).apply {
        val ink = if (primary) ON_PRIMARY else ON_TONAL
        background = background(c, if (primary) PRIMARY else TONAL, (ink and 0x00FFFFFF) or 0x33000000)
        stateListAnimator = null; isAllCaps = false; textSize = 15f; letterSpacing = 0f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf((ink and 0x00FFFFFF) or 0x61000000, ink)))
        compoundDrawableTintList = ColorStateList.valueOf(ink)
        minHeight = c.dp(52); minimumHeight = c.dp(52); minWidth = 0; minimumWidth = c.dp(88)
        setPaddingRelative(c.dp(18), c.dp(8), c.dp(22), c.dp(8))
        this.label(label, icon)
        setOnClickListener { onClick() }
    }

    fun Button.label(label: String, icon: Int) { text = label; compoundDrawablePadding = context.dp(8); setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0) }

    fun iconButton(c: Context, description: String, icon: Int, onClick: () -> Unit) = ImageButton(c).apply {
        background = background(c, TONAL, 0x33FFFFFF); setImageResource(icon); imageTintList = ColorStateList.valueOf(ON_TONAL); scaleType = ImageView.ScaleType.CENTER
        contentDescription = description; minimumHeight = c.dp(52); minimumWidth = c.dp(52); setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    /** Aviso sobre a imagem da câmera: fundo próprio, para o texto continuar legível em qualquer cena. */
    fun caption(c: Context, value: String) = TextView(c).apply {
        text = value; textSize = 15f; setTextColor(TEXT); gravity = Gravity.CENTER
        setPadding(c.dp(16), c.dp(10), c.dp(16), c.dp(10))
        background = GradientDrawable().apply { setColor(0xCC1E1D28.toInt()); cornerRadius = c.dp(20).toFloat() }
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
}

/** Fila centralizada que passa para a linha de baixo quando os botões não cabem (tela estreita, letra grande, janela pequena). */
class WrapRow(context: Context, private val gap: Int = (10 * context.resources.displayMetrics.density).toInt()) : ViewGroup(context) {
    private fun lines(width: Int): List<List<View>> {
        val out = mutableListOf<MutableList<View>>(); var used = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i); if (v.visibility == GONE) continue
            if (out.isEmpty() || used + gap + v.measuredWidth > width) { out += mutableListOf(v); used = v.measuredWidth } else { out.last() += v; used += gap + v.measuredWidth }
        }
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE / 2 else MeasureSpec.getSize(widthMeasureSpec)
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val lines = lines(inner)
        val wanted = lines.maxOfOrNull { l -> l.sumOf { it.measuredWidth } + gap * (l.size - 1) } ?: 0
        val tall = lines.sumOf { l -> l.maxOf { it.measuredHeight } } + gap * (lines.size - 1).coerceAtLeast(0)
        setMeasuredDimension(resolveSize(wanted + paddingLeft + paddingRight, widthMeasureSpec), resolveSize(tall + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val inner = r - l - paddingLeft - paddingRight; val rtl = layoutDirection == LAYOUT_DIRECTION_RTL; var y = paddingTop
        for (line in lines(inner)) {
            val tall = line.maxOf { it.measuredHeight }; var x = paddingLeft + (inner - line.sumOf { it.measuredWidth } - gap * (line.size - 1)) / 2
            for (v in if (rtl) line.reversed() else line) { val top = y + (tall - v.measuredHeight) / 2; v.layout(x, top, x + v.measuredWidth, top + v.measuredHeight); x += v.measuredWidth + gap }
            y += tall + gap
        }
    }
}
