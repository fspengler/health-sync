package app.healthsync

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class PrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            setPadding(48, 48, 48, 48)
            textSize = 16f
            text = "Health Sync reads your workouts, heart rate, steps, calories and distance from " +
                "Health Connect and sends them only to your own Supabase project, so you can track " +
                "your training. Nothing is shared with anyone else. You can remove access at any " +
                "time in Health Connect."
        })
    }
}
