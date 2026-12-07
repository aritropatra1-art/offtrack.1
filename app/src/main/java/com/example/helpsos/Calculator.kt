package com.example.helpsos

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*

/**
 * A real, working calculator that offtrack wears as a disguise (help-hideapp).
 * The way back into the real app: type your command code and press "=".
 * It looks and behaves like an ordinary calculator otherwise, so a thief sees nothing unusual.
 */
class CalculatorActivity : Activity() {
    private lateinit var display: TextView
    private var expr = StringBuilder()
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        title = "Calculator"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E0E10"))
            setPadding(dp(14), dp(40), dp(14), dp(20))
        }
        display = TextView(this).apply {
            text = "0"; setTextColor(Color.WHITE); gravity = Gravity.END or Gravity.BOTTOM
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 46f)
            setPadding(dp(12), dp(40), dp(12), dp(24))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            maxLines = 2
        }
        root.addView(display)

        val rows = listOf(
            listOf("C", "⌫", "%", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "−"),
            listOf("1", "2", "3", "+"),
            listOf("±", "0", ".", "=")
        )
        for (r in rows) {
            val rl = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            }
            for (k in r) rl.addView(Button(this).apply {
                text = k; isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                val op = k in listOf("÷", "×", "−", "+", "=")
                val top = k in listOf("C", "⌫", "%")
                setTextColor(if (op) Color.WHITE else if (top) Color.parseColor("#FF9F0A") else Color.WHITE)
                setBackgroundColor(when {
                    k == "=" -> Color.parseColor("#FF9F0A")
                    op -> Color.parseColor("#2C2C2E")
                    top -> Color.parseColor("#3A3A3C")
                    else -> Color.parseColor("#1C1C1E")
                })
                layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
                setOnClickListener { press(k) }
            })
            root.addView(rl)
        }
        setContentView(root)
    }

    private fun press(k: String) {
        when (k) {
            "C" -> expr.clear()
            "⌫" -> if (expr.isNotEmpty()) expr.deleteCharAt(expr.length - 1)
            "=" -> {
                // Secret: the command code opens the real app.
                if (expr.toString() == Secrets.pin(this)) {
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
