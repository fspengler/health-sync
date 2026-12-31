package app.healthsync

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/** Small dialog opened from the widget's + button. Saves free text to the food queue. */
class QuickAddActivity : ComponentActivity() {
    private val meals = listOf("breakfast", "lunch", "dinner", "snack")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val input = EditText(this).apply {
            hint = "e.g. 2 eggs, toast with butter, black coffee"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 5
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val mealGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val ids = meals.map { meal ->
            RadioButton(this).apply {
                id = android.view.View.generateViewId()
                text = meal.replaceFirstChar { it.uppercase() }
                textSize = 13f
                mealGroup.addView(this)
            }.id
        }
        mealGroup.check(ids[meals.indexOf(mealForNow())])

        val status = TextView(this).apply { textSize = 13f; setPadding(0, px(6), 0, 0) }
        val cancel = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Cancel"
            setOnClickListener { finish() }
        }
        val add = Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = "Add" }

        add.setOnClickListener {
            val text = input.text.toString().trim()
            if (text.isEmpty()) { status.text = "Type what you ate first."; return@setOnClickListener }
            if (!prefs.isConfigured) { status.text = "Open Health Sync and save your Supabase settings first."; return@setOnClickListener }
            val meal = meals[ids.indexOf(mealGroup.checkedRadioButtonId).coerceAtLeast(0)]
            add.isEnabled = false
            status.text = "Saving…"
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        Supabase.queueFood(prefs, LocalDate.now().toString(), text, Instant.now().toString(), meal)
                        WidgetRenderer.refresh(applicationContext)
                    }
                    Toast.makeText(this@QuickAddActivity, "Added. Claude will fill in the numbers.", Toast.LENGTH_SHORT).show()
                    finish()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status.text = "Couldn't save: ${e.message}"
                    add.isEnabled = true
                }
            }
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { add.performClick(); true } else false
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(cancel); addView(add)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22), px(20), px(22), px(8))
            addView(TextView(this@QuickAddActivity).apply {
                text = "Log food"
                textSize = 20f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@QuickAddActivity).apply {
                text = "Type it or use your keyboard's mic. Claude works out the calories later."
                textSize = 13f
                setPadding(0, px(4), 0, px(10))
            })
            addView(input)
            addView(mealGroup)
            addView(status)
            addView(buttons)
        }
        setContentView(root)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        input.requestFocus()
    }

    private fun mealForNow(): String {
        val h = LocalTime.now().hour
        return when (h) {
            in 4..10 -> "breakfast"
            in 11..15 -> "lunch"
            in 18..22 -> "dinner"
            else -> "snack"
        }
    }
}
