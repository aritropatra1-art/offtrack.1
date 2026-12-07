package com.example.helpsos

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.*

/**
 * A real, modern calculator that offtrack wears as a disguise (help-hideapp). It scales to any
 * screen (weighted rows/columns), looks like a normal dark calculator, and works.
 * Secret way back into offtrack: type your command code and press "=".
 */
class CalculatorActivity : Activity() {
    private lateinit var display: TextView
    private var expr = StringBuilder()
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    // iOS-style palette
    private val BG = Color.parseColor("#000000")
    private val DIGIT = Color.parseColor("#333333")
    private val FUNC = Color.parseColor("#A5A5A5")
    private val OP = Color.parseColor("#FF9F0A")

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        title = "Calculator"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(14), dp(24), dp(14), dp(22))
        }

        display = TextView(this).apply {
            text = "0"; setTextColor(Color.WHITE)
            gravity = Gravity.END or Gravity.BOTTOM
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f)
            setSingleLine(true); setHorizontallyScrolling(true)
            setPadding(dp(14), dp(20), dp(14), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1.1f)
        }
        root.addView(display)

        val rows = listOf(
            listOf("C", "±", "%", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "−"),
            listOf("1", "2", "3", "+"),
            listOf("⌫", "0", ".", "=")
        )
        for (r in rows) {
            val rl = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            }
            for (k in r) rl.addView(makeKey(k))
            root.addView(rl)
        }
        setContentView(root)
    }

    private fun makeKey(k: String): Button {
        val isOp = k in listOf("÷", "×", "−", "+", "=")
        val isFunc = k in listOf("C", "±", "%")
        val bg = when { isOp -> OP; isFunc -> FUNC; else -> DIGIT }
        val fg = if (isFunc) Color.BLACK else Color.WHITE
        return Button(this).apply {
            text = k; isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            setTextColor(fg)
            setTypeface(Typeface.create("sans-serif", Typeface.NORMAL))
            stateListAnimator = null
            background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(100).toFloat() }
            layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
            setOnClickListener { press(k) }
        }
    }

    private fun press(k: String) {
        when (k) {
            "C" -> expr.clear()
            "⌫" -> if (expr.isNotEmpty()) expr.deleteCharAt(expr.length - 1)
            "=" -> {
                if (expr.toString() == Secrets.pin(this)) {   // secret: command code opens offtrack
                    expr.clear(); show()
                    startActivity(Intent(this, MainActivity::class.java).putExtra("unlocked", true))
                    return
                }
                expr = StringBuilder(evaluate(expr.toString()))
            }
            "±" -> if (expr.isNotEmpty() && expr[0] == '-') expr.deleteCharAt(0) else expr.insert(0, '-')
            else -> expr.append(k)
        }
        show()
    }

    private fun show() { display.text = if (expr.isEmpty()) "0" else expr.toString() }

    /** Left-to-right evaluation with %, enough for a believable calculator. */
    private fun evaluate(input: String): String {
        return try {
            val s = input.replace("×", "*").replace("÷", "/").replace("−", "-")
            val tokens = ArrayList<String>(); val num = StringBuilder()
            for ((i, ch) in s.withIndex()) {
                if (ch in "+-*/%" && !(ch == '-' && (i == 0 || s[i - 1] in "+-*/%"))) {
                    tokens.add(num.toString()); tokens.add(ch.toString()); num.clear()
                } else num.append(ch)
            }
            tokens.add(num.toString())
            var acc = tokens[0].toDouble()
            var i = 1
            while (i < tokens.size - 1) {
                val op = tokens[i]; val b = tokens[i + 1].toDouble()
                acc = when (op) {
                    "+" -> acc + b; "-" -> acc - b; "*" -> acc * b
                    "/" -> if (b == 0.0) return "Error" else acc / b
                    "%" -> acc % b; else -> acc
                }
                i += 2
            }
            if (acc == acc.toLong().toDouble()) acc.toLong().toString() else acc.toString()
        } catch (_: Exception) { "Error" }
    }
}
