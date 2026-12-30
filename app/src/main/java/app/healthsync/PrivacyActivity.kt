package app.healthsync

import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val message = TextView(this).apply {
            setPadding(48, 48, 48, 48)
            textSize = 16f
            text = "Health Sync reads the health data you allow (such as workouts, heart rate, sleep and weight) from " +
                "Health Connect and sends them only to your own Supabase project, so you can track " +
                "your training. Nothing is shared with anyone else. You can remove access at any " +
                "time in Health Connect."
        }
        setInsetContentView(ScrollView(this).apply { addView(message) })
    }
}
