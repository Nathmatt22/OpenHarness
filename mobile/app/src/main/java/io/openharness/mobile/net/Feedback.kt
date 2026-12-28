package io.openharness.mobile.net

import io.openharness.mobile.data.SupabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Sends one feedback row to the shared Supabase `feedback` table with the anon key. */
object Feedback {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    data class SendResult(val ok: Boolean, val errorCode: String = "")

    suspend fun send(category: String, message: String, appVersion: String, platform: String): SendResult =
        withContext(Dispatchers.IO) {
            if (category != "bug" && category != "suggestion") return@withContext SendResult(false, "category")
            val text = message.trim()
            if (text.isEmpty()) return@withContext SendResult(false, "message")
            if (text.length > 4000) return@withContext SendResult(false, "too_long")
            if (!SupabaseConfig.isConfigured()) return@withContext SendResult(false, "not_configured")

            val key = SupabaseConfig.ANON_KEY.trim()
            val body = JSONObject()
                .put("category", category)
                .put("message", text)
                .put("app_version", appVersion)
                .put("platform", platform)
                .put("created_at", Instant.now().toString())
                .toString()
            val request = Request.Builder()
                .url(SupabaseConfig.endpoint())
                .header("apikey", key)
                .header("Authorization", "Bearer $key")
                .header("Prefer", "return=minimal")
                .post(body.toRequestBody(jsonType))
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) SendResult(true) else SendResult(false, "http_${response.code}")
                }
            } catch (_: Throwable) {
                SendResult(false, "network")
            }
        }
}
