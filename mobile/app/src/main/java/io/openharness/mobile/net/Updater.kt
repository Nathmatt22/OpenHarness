package io.openharness.mobile.net

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** A published build newer than the one running. */
data class UpdateInfo(
    val version: String,
    val notes: String,
    val url: String,
    val size: Long = 0L
)

/**
 * Updates come from this repository's own releases, not from a store: the
 * updater asks GitHub for the latest tag, compares it with the running
 * version, downloads `OpenHarness-release.apk` and hands it to the system
 * installer. The APK is signed with the key committed in `mobile/keystore`,
 * so it installs over the previous one and keeps every setting.
 */
object Updater {

    const val REPO = "lucas76-max/OpenHarness"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val ASSET = "OpenHarness-release.apk"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Null when the running build is the newest one. Throws on network errors. */
    fun latest(current: String): UpdateInfo? {
        val request = Request.Builder()
            .url(API)
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ProviderError("GitHub a répondu ${response.code}.")
            }
            val body = response.body?.string().orEmpty()
            val json = JSONObject(body)
            val tag = json.optString("tag_name").removePrefix("v").removePrefix("V")
            if (tag.isEmpty() || compare(tag, current) <= 0) return null
            val assets = json.optJSONArray("assets")
            var url = ""
            var size = 0L
            if (assets != null) {
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: continue
                    if (asset.optString("name") == ASSET) {
                        url = asset.optString("browser_download_url")
                        size = asset.optLong("size")
                        break
                    }
                }
            }
            if (url.isEmpty()) throw ProviderError("La version $tag n’a pas d’APK Android.")
            return UpdateInfo(tag, json.optString("body").trim(), url, size)
        }
    }

    /** Downloads the APK into the app cache, reporting whole percent steps. */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "OpenHarness-${info.version}.apk")
        if (target.exists() && target.length() > 0 && (info.size == 0L || target.length() == info.size)) {
            onProgress(100)
            return@withContext target
        }
        val request = Request.Builder().url(info.url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ProviderError("Téléchargement refusé (${response.code}).")
            val body = response.body ?: throw ProviderError("Réponse vide.")
            val total = if (info.size > 0) info.size else body.contentLength()
            val temporary = File(dir, "${target.name}.part")
            temporary.outputStream().use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    var lastPercent = -1
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = ((written * 100) / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (temporary.length() == 0L) throw ProviderError("APK vide.")
            if (target.exists()) target.delete()
            if (!temporary.renameTo(target)) throw ProviderError("APK non enregistré.")
        }
        onProgress(100)
        target
    }

    /** True when Android lets this app start an APK installation. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Opens the per-app "install unknown apps" toggle for the current app. */
    fun openInstallSettings(context: Context) {
        val direct = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(direct) }
            .recoverCatching { context.startActivity(fallback) }
    }

    /** Package name written inside an APK, or null when it cannot be read. */
    fun apkPackage(context: Context, apk: File): String? = runCatching {
        val manager = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getPackageArchiveInfo(apk.absolutePath, PackageManager.PackageInfoFlags.of(0))?.packageName
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageArchiveInfo(apk.absolutePath, 0)?.packageName
        }
    }.getOrNull()

    /** Hands the downloaded APK to the system installer. */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Numeric dotted comparison: "0.8.0" > "0.7.10" > "0.7.4". */
    fun compare(left: String, right: String): Int {
        fun parts(value: String) = value
            .split('.', '-', '+')
            .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(left)
        val b = parts(right)
        for (index in 0 until maxOf(a.size, b.size)) {
            val diff = (a.getOrNull(index) ?: 0) - (b.getOrNull(index) ?: 0)
            if (diff != 0) return if (diff > 0) 1 else -1
        }
        return 0
    }
}
