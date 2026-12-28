package com.bhumiha22.ghostroom.data.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.bhumiha22.ghostroom.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val versionName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256Hex: String?
)

sealed interface UpdateCheckResult {
    data class Available(val info: AppUpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

@Serializable
private data class GitHubReleaseResponse(
    @SerialName("tag_name") val tagName: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubReleaseAsset> = emptyList()
)

@Serializable
private data class GitHubReleaseAsset(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val digest: String? = null
)

/**
 * Privacy-preserving in-app updater backed strictly by HTTPS GitHub Releases API:
 * - Sends zero user, contact, or message data.
 * - Verifies download URL belongs to `github.com` / `githubusercontent.com` over HTTPS.
 * - Verifies APK SHA-256 digest when provided by GitHub, plus ZIP magic bytes.
 * - Installs safely through Android's system Package Installer via `FileProvider`.
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/Bhumiha22/GhostRoom/releases/latest"
    private const val UPDATES_DIR = "updates"

    private val json = Json { ignoreUnknownKeys = true }

    private val httpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS, ConnectionSpec.MODERN_TLS))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    fun cleanupOldDownloads(context: Context) {
        runCatching {
            File(context.applicationContext.cacheDir, UPDATES_DIR).deleteRecursively()
        }
    }

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("Update server HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val release = json.decodeFromString(GitHubReleaseResponse.serializer(), body)
                if (release.draft || release.prerelease || release.tagName.isBlank()) {
                    return@withContext UpdateCheckResult.UpToDate
                }
                val latestVersion = release.tagName.removePrefix("v").trim()
                if (!isNewerVersion(latestVersion, BuildConfig.VERSION_NAME)) {
                    return@withContext UpdateCheckResult.UpToDate
                }
                val apkAsset = release.assets.firstOrNull { asset ->
                    asset.name.endsWith(".apk", ignoreCase = true) &&
                        isTrustedGitHubHttpsUrl(asset.browserDownloadUrl)
                } ?: return@withContext UpdateCheckResult.Error("No valid APK asset found in $latestVersion")

                val sha256Hex = apkAsset.digest
                    ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
                    ?.substringAfter(":")
                    ?.lowercase()

                UpdateCheckResult.Available(
                    AppUpdateInfo(
                        versionName = latestVersion,
                        releaseNotes = release.body.trim(),
                        apkDownloadUrl = apkAsset.browserDownloadUrl,
                        apkSizeBytes = apkAsset.size,
                        expectedSha256Hex = sha256Hex
                    )
                )
            }
        }.getOrElse { err ->
            UpdateCheckResult.Error(err.message ?: "Unable to check for updates.")
        }
    }

    suspend fun downloadUpdateApk(
        context: Context,
        info: AppUpdateInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(isTrustedGitHubHttpsUrl(info.apkDownloadUrl)) {
                "Refusing untrusted update URL."
            }
            val updatesDir = File(context.applicationContext.cacheDir, UPDATES_DIR).apply {
                if (exists()) deleteRecursively()
                mkdirs()
            }
            val targetFile = File(updatesDir, "GhostRoom-v${info.versionName}.apk")

            val request = Request.Builder().url(info.apkDownloadUrl).build()
            val digest = MessageDigest.getInstance("SHA-256")

            httpClient.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Download failed (HTTP ${response.code})." }
                val body = response.body ?: error("Empty download response.")
                val totalBytes = if (body.contentLength() > 0L) body.contentLength() else info.apkSizeBytes

                body.byteStream().use { input ->
                    targetFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                        output.flush()
                    }
                }
            }

            // Basic integrity checks: non-trivial APK size + ZIP/APK magic bytes ("PK")
            check(targetFile.length() > 1_000_000L) { "Downloaded APK appears incomplete." }
            val magic = targetFile.inputStream().use { stream ->
                ByteArray(2).also { stream.read(it) }
            }
            check(magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte()) {
                "Downloaded file is not a valid APK archive."
            }

            if (!info.expectedSha256Hex.isNullOrBlank()) {
                val actualHex = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                check(actualHex == info.expectedSha256Hex) {
                    "APK checksum verification failed."
                }
            }

            onProgress(1f)
            targetFile
        }
    }

    /**
     * Launches Android's system package installer via FileProvider, or opens the
     * unknown-app-sources settings screen if install permission hasn't been granted yet.
     */
    fun launchInstall(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return false
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }

    internal fun isNewerVersion(candidate: String, current: String): Boolean {
        val cParts = candidate.removePrefix("v").split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val curParts = current.removePrefix("v").split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val len = maxOf(cParts.size, curParts.size)
        for (i in 0 until len) {
            val a = cParts.getOrElse(i) { 0 }
            val b = curParts.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun isTrustedGitHubHttpsUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return scheme == "https" && (
            host == "github.com" ||
                host.endsWith(".github.com") ||
                host.endsWith(".githubusercontent.com")
            )
    }
}
