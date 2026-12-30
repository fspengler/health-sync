package app.healthsync

import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var status: TextView

    private val requestPermissions =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            if (HealthData.READ_EXERCISE in granted) {
                SyncWorker.schedule(this)
                syncNow()
            } else {
                status.text = "Workout access wasn't granted. Tap the button again to retry."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val url = EditText(this).apply {
            hint = "Supabase project URL (https://xxxx.supabase.co)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.supabaseUrl)
        }
        val key = EditText(this).apply {
            hint = "Supabase publishable (anon) key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.supabaseKey)
        }
        status = TextView(this).apply { textSize = 15f; text = prefs.lastStatus; setPadding(0, 32, 0, 0) }

        val save = Button(this).apply {
            text = "1. Save settings"
            setOnClickListener {
                prefs.supabaseUrl = url.text.toString()
                prefs.supabaseKey = key.text.toString()
                status.text = if (prefs.isConfigured) "Saved" else "The URL must start with https:// and the key can't be empty"
            }
        }
        val grant = Button(this).apply {
            text = "2. Allow Health Connect access"
            setOnClickListener { askForAccess() }
        }
        val sync = Button(this).apply {
            text = "3. Sync now"
            setOnClickListener { syncNow() }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(TextView(this@MainActivity).apply {
                textSize = 20f
                text = "Health Sync"
            })
            addView(url); addView(key); addView(save); addView(grant); addView(sync); addView(status)
        }
        setInsetContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        // Opening the app also syncs, which covers phones without background reads.
        if (prefs.isConfigured && HealthData.sdkStatus(this) == HealthConnectClient.SDK_AVAILABLE) {
            lifecycleScope.launch {
                val granted = HealthData.client(this@MainActivity).permissionController.getGrantedPermissions()
                if (HealthData.READ_EXERCISE in granted) { SyncWorker.schedule(this@MainActivity); syncNow() }
            }
        }
    }

    private fun askForAccess() {
        when (HealthData.sdkStatus(this)) {
            HealthConnectClient.SDK_AVAILABLE -> {
                val client = HealthData.client(this)
                requestPermissions.launch(HealthData.permissionsToRequest(client))
            }
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                status.text = "Please update Health Connect from the Play Store, then try again."
            else -> status.text = "Health Connect isn't available on this phone."
        }
    }

    private fun syncNow() {
        status.text = "Syncing…"
        lifecycleScope.launch {
            status.text = try {
                Syncer.run(this@MainActivity)
            } catch (e: Exception) {
                "Sync failed: ${e.message}".also { prefs.lastStatus = it }
            }
        }
    }
}
