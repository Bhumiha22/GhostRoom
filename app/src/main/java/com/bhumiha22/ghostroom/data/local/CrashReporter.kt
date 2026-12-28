package com.bhumiha22.ghostroom.data.local

import android.content.Context
import android.os.Build
import com.bhumiha22.ghostroom.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Privacy-safe, local-only diagnostic recorder for unexpected errors and uncaught crashes.
 * Stores strictly metadata (timestamp, SDK level, exception class, sanitized message, and
 * top stack frame locations) with zero messages, keys, peer identifiers, or network payloads.
 * Always cleared by `KeyWipe.wipeAll(context)`.
 */
object CrashReporter {

    internal const val PREFS_NAME = "ghostroom_diag_prefs"
    private const val KEY_LAST_REPORT = "last_error_report"
    private const val MAX_MESSAGE_LEN = 240
    private const val MAX_FRAMES = 8

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                saveReport(appContext, "FATAL:${thread.name}", throwable)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun recordHandledError(context: Context, tag: String, throwable: Throwable) {
        runCatching {
            saveReport(context.applicationContext, tag, throwable)
        }
    }

    fun getLastReport(context: Context): String? = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_REPORT, null)
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun clear(context: Context) {
        runCatching {
            val appContext = context.applicationContext
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            appContext.deleteSharedPreferences(PREFS_NAME)
        }
    }

    private fun saveReport(appContext: Context, tag: String, throwable: Throwable) {
        val report = formatReport(
            tag = tag,
            throwable = throwable,
            versionName = BuildConfig.VERSION_NAME,
            sdkInt = Build.VERSION.SDK_INT
        )
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_REPORT, report)
            .commit()
    }

    internal fun formatReport(
        tag: String,
        throwable: Throwable,
        versionName: String,
        sdkInt: Int,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(nowMs))
        val msg = sanitizeMessage(throwable.message)
        val frames = throwable.stackTrace
            .take(MAX_FRAMES)
            .joinToString("\n") { frame ->
                "  at ${frame.className}.${frame.methodName}(${frame.fileName ?: "?"}:${frame.lineNumber})"
            }
        val causeLine = throwable.cause?.let { cause ->
            val causeMsg = sanitizeMessage(cause.message)
            "\nCaused by: ${cause.javaClass.name}${if (causeMsg.isNotEmpty()) ": $causeMsg" else ""}"
        }.orEmpty()
        return buildString {
            append("[$ts] v$versionName (API $sdkInt) [$tag]\n")
            append(throwable.javaClass.name)
            if (msg.isNotEmpty()) append(": $msg")
            if (causeLine.isNotEmpty()) append(causeLine)
            if (frames.isNotEmpty()) append("\n$frames")
        }
    }

    private fun sanitizeMessage(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(Regex("wss://\\S+"), "wss://<redacted>")
            .replace(Regex("https://\\S+"), "https://<redacted>")
            .replace(Regex("ghostroom://\\S+"), "ghostroom://<redacted>")
            .take(MAX_MESSAGE_LEN)
            .trim()
    }
}
