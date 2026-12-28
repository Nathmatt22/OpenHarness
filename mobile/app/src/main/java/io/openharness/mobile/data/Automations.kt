package io.openharness.mobile.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.openharness.mobile.net.IntegrationTarget
import io.openharness.mobile.net.Integrations
import io.openharness.mobile.net.Providers
import io.openharness.mobile.net.ToolCall
import io.openharness.mobile.net.WireMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * The “24/7” watch. Android does not allow a background process to live
 * forever, so recurring agent work is delegated to WorkManager: the system
 * wakes the app roughly every 15 minutes (Doze may delay it), and each wake
 * runs the automations whose interval has elapsed. Results are stored in the
 * database and shown in the app; a notification is posted when the user allows
 * notifications.
 */
class VeilleWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val db = HarnessDb(applicationContext)
        val secrets = SecretStore()
        val now = System.currentTimeMillis()
        val force = inputData.getBoolean(FORCE_KEY, false)
        db.automations()
            .filter { VeilleRules.shouldRun(it.enabled, it.lastRun, it.intervalMinutes, now, force) }
            .forEach { automation -> runOne(db, secrets, automation) }
        Result.success()
    }

    companion object {
        const val FORCE_KEY = "openharness.veille.FORCE"
    }

    private suspend fun runOne(db: HarnessDb, secrets: SecretStore, automation: Automation) {
        val agent = db.agent(automation.agentId) ?: return
        val connectionId = db.firstConnectionId() ?: return
        val row = db.connection(connectionId) ?: return
        val stored = db.connectionSecret(row.id).orEmpty()
        val apiKey = if (stored.isEmpty()) "" else runCatching { secrets.decrypt(stored) }.getOrDefault("")
        val provider = ProviderInput(row.type, row.baseUrl, apiKey, row.model)

        val targets = db.integrations().filter { it.enabled }.mapNotNull { item ->
            val secret = db.integrationSecret(item.id).orEmpty()
            IntegrationTarget(
                item,
                if (secret.isEmpty()) "" else runCatching { secrets.decrypt(secret) }.getOrDefault("")
            )
        }
        val tools = runCatching { Integrations.catalogue(targets) }.getOrDefault(emptyList())
        val system = listOf(agent.instructions, Integrations.promptSection(tools))
            .filter { it.isNotBlank() }
            .joinToString("\n\n")

        val messages = mutableListOf(
            WireMessage("system", system),
            WireMessage("user", automation.prompt)
        )

        val result = try {
            var reply = Providers.complete(provider, messages)
            var round = 0
            while (round < 2) {
                val call = ToolCall.parse(reply) ?: break
                round += 1
                messages += WireMessage("assistant", reply)
                messages += WireMessage(
                    "user",
                    "MTOOL_RESULT ${call.first} :\n" + Integrations.call(targets, call.first, call.second)
                )
                reply = Providers.complete(provider, messages)
            }
            ToolCall.strip(reply)
        } catch (e: Throwable) {
            "Échec : ${e.message ?: e::class.java.simpleName}"
        }

        db.recordAutomationRun(automation.id, result.take(6000))
        notify(automation.name, result)
    }

    private fun notify(title: String, text: String) {
        try {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel("veille", "Veille 24/7", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return
            val notification = NotificationCompat.Builder(applicationContext, "veille")
                .setContentTitle("OpenHarness · $title")
                .setContentText(text.take(140))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(600)))
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setAutoCancel(true)
                .build()
            manager.notify(title.hashCode(), notification)
        } catch (_: Throwable) {
            // Notifications are best effort: the run is already stored.
        }
    }
}

/** Scheduling rules shared by the periodic pass and “Exécuter maintenant”. */
object VeilleRules {
    fun shouldRun(enabled: Boolean, lastRun: String, intervalMinutes: Int, now: Long, force: Boolean): Boolean {
        if (!enabled) return false
        if (force) return true
        if (lastRun.isBlank()) return true
        return try {
            val last = Instant.parse(lastRun).toEpochMilli()
            now - last >= intervalMinutes * 60_000L
        } catch (_: Throwable) {
            true
        }
    }
}

object VeilleScheduler {

    private const val WORK = "openharness-veille"
    const val WORK_NOW = "openharness-veille-now"

    /** Keeps the periodic worker aligned with “at least one automation enabled”. */
    fun sync(context: Context, enabled: Boolean) {
        val manager = WorkManager.getInstance(context)
        if (!enabled) {
            manager.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<VeilleWorker>(15, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
            .build()
        manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** “Exécuter maintenant”: one immediate pass, outside the 15-minute rhythm. */
    fun runNow(context: Context) {
        val data = Data.Builder().putBoolean(VeilleWorker.FORCE_KEY, true).build()
        val request = OneTimeWorkRequestBuilder<VeilleWorker>().setInputData(data).build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE, request)
    }
}
