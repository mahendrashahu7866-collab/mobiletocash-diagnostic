package `in`.mobiletocash.diagnostic

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class TouchTestActivity : AppCompatActivity() {

    private lateinit var gridView: TouchGridView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)
        gridView = TouchGridView(this) {
            Toast.makeText(this, "All Touch Zones Passed!", Toast.LENGTH_SHORT).show()
            setResult(Activity.RESULT_OK)
            finish()
        }
        root.addView(gridView)

        val failBtn = Button(this).apply {
            text = "Dead Touch (Fail)"
            setBackgroundColor(Color.parseColor("#DC2626"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                setResult(Activity.RESULT_CANCELED)
                finish()
            }
        }
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = 48
        }
        root.addView(failBtn, params)
        setContentView(root)
    }

    class TouchGridView(context: Context, private val onAllTouched: () -> Unit) : View(context) {
        private val cols = 5
        private val rows = 8
        private val touched = Array(rows) { BooleanArray(cols) }
        private var completed = false

        private val fillPaint = Paint().apply { color = Color.parseColor("#10B981"); style = Paint.Style.FILL }
        private val bgPaint = Paint().apply { color = Color.parseColor("#1E293B"); style = Paint.Style.FILL }
        private val borderPaint = Paint().apply { color = Color.parseColor("#475569"); style = Paint.Style.STROKE; strokeWidth = 3f }
        private val textPaint = Paint().apply { color = Color.WHITE; textSize = 42f; textAlign = Paint.Align.CENTER }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cw = width.toFloat() / cols
            val ch = height.toFloat() / rows
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val left = c * cw
                    val top = r * ch
                    canvas.drawRect(left, top, left + cw, top + ch, if (touched[r][c]) fillPaint else bgPaint)
                    canvas.drawRect(left, top, left + cw, top + ch, borderPaint)
                }
            }
            canvas.drawText("Swipe across all boxes", width / 2f, 100f, textPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                val c = (event.x / (width.toFloat() / cols)).toInt().coerceIn(0, cols - 1)
                val r = (event.y / (height.toFloat() / rows)).toInt().coerceIn(0, rows - 1)
                if (!touched[r][c]) {
                    touched[r][c] = true
                    invalidate()
                    if (!completed && touched.all { row -> row.all { it } }) {
                        completed = true
                        onAllTouched()
                    }
                }
            }
            return true
        }
    }
}
