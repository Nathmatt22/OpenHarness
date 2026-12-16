package io.openharness.mobile

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import io.openharness.mobile.widget.HarnessWidgetProvider

/**
 * Refreshes home-screen widgets as soon as the screen turns on or is unlocked.
 * Android 8+ does not deliver USER_PRESENT / SCREEN_ON to manifest receivers,
 * so this receiver is registered at runtime. The process is kept near the
 * minute alarms; if it was killed, the pending exact alarm refreshes the
 * widget when the device wakes up.
 */
class OpenHarnessApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    HarnessWidgetProvider.refreshAll(this@OpenHarnessApplication)
                }
            },
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }
}
