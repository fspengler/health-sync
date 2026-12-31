package app.healthsync

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Home screen widget: calories left, macros and today's foods, with a + button to log food. */
class FoodWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WidgetRenderer.renderAll(context)
        refreshInBackground(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        WidgetRenderer.renderAll(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) refreshInBackground(context)
    }

    private fun refreshInBackground(context: Context) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WidgetRenderer.refresh(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "app.healthsync.action.REFRESH_WIDGET"

        fun hasWidgets(context: Context): Boolean =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, FoodWidget::class.java)).isNotEmpty()

        /** Asks the widget to fetch fresh numbers. Safe to call when no widget is placed. */
        fun requestRefresh(context: Context) {
            if (!hasWidgets(context)) return
            context.sendBroadcast(Intent(context, FoodWidget::class.java).setAction(ACTION_REFRESH))
        }
    }
}
