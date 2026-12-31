package app.healthsync

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private var historyJob: Job? = null
    private var syncJob: Job? = null
    private lateinit var battery: Button

    private val requestPermissions =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            if (HealthData.READ_EXERCISE in granted) {
                SyncWorker.schedule(this)
                syncNow()
            } else {
                status.text = "Workout access wasn't granted. Tap the button again to retry."
            }
        }

    private val requestHistory =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { importHistory(askIfMissing = false) }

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
        val history = Button(this).apply {
            text = "4. Import full history"
            setOnClickListener { importHistory(askIfMissing = true) }
        }

        battery = Button(this).apply {
            text = "5. Keep syncing in the background"
            setOnClickListener { askToIgnoreBatteryLimits() }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(TextView(this@MainActivity).apply {
                textSize = 20f
                text = "Health Sync"
            })
            addView(url); addView(key); addView(save); addView(grant); addView(sync); addView(history); addView(battery); addView(status)
        }
        setInsetContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        battery.text = if (batteryUnrestricted()) "5. Background sync allowed ✓" else "5. Keep syncing in the background"
        FoodWidget.requestRefresh(this)
        // Opening the app also syncs, which covers phones without background reads.
        if (prefs.isConfigured && HealthData.sdkStatus(this) == HealthConnectClient.SDK_AVAILABLE) {
            lifecycleScope.launch {
                val granted = HealthData.client(this@MainActivity).permissionController.getGrantedPermissions()
                if (HealthData.READ_EXERCISE in granted) { SyncWorker.schedule(this@MainActivity); syncNow() }
            }
        }
    }

    private fun batteryUnrestricted(): Boolean =
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    /** Samsung phones often stop background work; this asks Android to let the hourly sync run. */
    private fun askToIgnoreBatteryLimits() {
        val intent = if (!batteryUnrestricted()) {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        }
        runCatching { startActivity(intent) }.onFailure {
            status.text = "Open Settings > Apps > Health Sync > Battery and choose Unrestricted."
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

    private fun importHistory(askIfMissing: Boolean) {
        if (historyJob?.isActive == true) return
        if (!prefs.isConfigured) { status.text = "Add your Supabase URL and key first"; return }
        if (HealthData.sdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) { askForAccess(); return }
        val client = HealthData.client(this)
        if (!HealthData.historySupported(client)) {
            status.text = "This phone's Health Connect can't share data older than 30 days. Update it and try again."
            return
        }
        syncJob?.cancel()
        historyJob = lifecycleScope.launch {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            try {
                val granted = client.permissionController.getGrantedPermissions()
                val wanted = HealthData.permissionsToRequest(client)
                if (askIfMissing && !granted.containsAll(wanted)) {
                    requestHistory.launch(wanted)
                    return@launch
                }
                if (HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY !in granted) {
                    status.text = "Access to past data is off. In Health Connect, open App permissions > " +
                        "Health Sync > Additional access and turn on Access past data, then tap 4 again."
                    return@launch
                }
                status.text = "Looking for your oldest data…"
                status.text = Syncer.importHistory(this@MainActivity) { status.text = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "Import stopped: ${e.message}\nTap 4 again to carry on where it stopped."
                    .also { prefs.lastStatus = it }
            } finally {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun syncNow() {
        if (historyJob?.isActive == true || syncJob?.isActive == true) return
        status.text = "Syncing…"
        syncJob = lifecycleScope.launch {
            status.text = try {
                Syncer.run(this@MainActivity).also { FoodWidget.requestRefresh(this@MainActivity) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Sync failed: ${e.message}".also { prefs.lastStatus = it }
            }
        }
    }
}
