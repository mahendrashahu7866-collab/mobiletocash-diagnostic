package `in`.mobiletocash.diagnostic

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class DisplayTestActivity : AppCompatActivity() {

    private val colors = listOf(
        Color.RED to "RED - Check for spots/lines (Tap)",
        Color.GREEN to "GREEN - Check for burn-in (Tap)",
        Color.BLUE to "BLUE - Check pixels (Tap)",
        Color.WHITE to "WHITE - Check tint/shade (Tap)",
        Color.BLACK to "BLACK - Check light bleed (Tap)"
    )
    private var index = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(colors[0].first)
        }
        val label = TextView(this).apply {
            text = colors[0].second
            textSize = 18f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#66000000"))
            setPadding(24, 16, 24, 16)
        }
        layout.addView(label)

        layout.setOnClickListener {
            index++
            if (index < colors.size) {
                layout.setBackgroundColor(colors[index].first)
                label.text = colors[index].second
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Display Check Result")
                    .setMessage("Was the display completely clean (no green/pink lines, black spots, or burn-in)?")
                    .setPositiveButton("Clean (Pass)") { _, _ ->
                        setResult(Activity.RESULT_OK)
                        finish()
                    }
                    .setNegativeButton("Defect Found (Fail)") { _, _ ->
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    }
                    .setCancelable(false)
                    .show()
            }
        }
        setContentView(layout)
    }
}
