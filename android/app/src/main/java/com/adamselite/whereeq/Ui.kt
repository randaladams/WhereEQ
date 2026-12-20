package com.adamselite.whereeq

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Small helpers for building the screens in code (no layout files, no extra libraries). */
class Ui(private val a: Activity) {
    fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), a.resources.displayMetrics).toInt()
    fun color(id: Int): Int = a.getColor(id)

    val text get() = color(R.color.text)
    val dim get() = color(R.color.text_dim)
    val accent get() = color(R.color.accent)

    fun column(padding: Int = 0) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    fun row() = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun label(s: CharSequence, size: Float = 15f, color: Int = text, bold: Boolean = false) = TextView(a).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    fun heading(s: String) = label(s, 13f, accent, bold = true).apply {
        isAllCaps = true
        letterSpacing = 0.05f
        setPadding(dp(4), dp(18), dp(4), dp(6))
    }

    fun button(s: String, onClick: () -> Unit) = Button(a).apply {
        text = s
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    fun card() = column(14).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(this@Ui.color(R.color.card))
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(10) }
    }

    fun search(hint: String, onChange: (String) -> Unit) = EditText(a).apply {
        this.hint = hint
        isSingleLine = true
        textSize = 15f
        setTextColor(this@Ui.text)
        setHintTextColor(this@Ui.dim)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = onChange(s?.toString().orEmpty())
        })
    }

    fun gap(h: Int) = View(a).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    /** A scrolling page that keeps clear of the status and navigation bars (Android 15 draws behind them). */
    fun page(content: View): ScrollView {
        val scroll = ScrollView(a).apply {
            isFillViewport = true
            setBackgroundColor(this@Ui.color(R.color.background))
            addView(content)
        }
        val base = dp(16)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val (l, t, r, b) = if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                listOf(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            v.setPadding(base + l, base + t, base + r, base + b)
            insets
        }
        scroll.clipToPadding = false
        return scroll
    }
}

fun Long.withCommas(): String = "%,d".format(this)
