package com.tablostream.player

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Central diagnostic logger for Tablo Signal Toolbox.
 *
 * Writes to Android logcat and a private, rotating log file.
 * Sensitive credentials, tokens, headers and URLs are redacted.
 */
object DiagnosticLogger {

    private const val LOG_DIRECTORY = "diagnostics"
    private const val LOG_FILENAME = "diagnostics.log"
    private const val MAX_LOG_BYTES = 2L * 1024L * 1024L
    private const val ROTATED_LOG_COUNT = 3

    private val lock = Any()

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var initialized = false

    @Volatile
    private var crashHandlerInstalled = false

    fun initialize(context: Context) {
        synchronized(lock) {
            if (initialized) return

            try {
                val directory = File(context.applicationContext.filesDir, LOG_DIRECTORY)
                if (!directory.exists() && !directory.mkdirs()) {
                    throw IllegalStateException("Could not create diagnostics directory")
                }

                logFile = File(directory, LOG_FILENAME)
                initialized = true
            } catch (e: Exception) {
                Log.e("TabloSignalToolbox", "Could not initialize persistent diagnostics", e)
                return
            }
        }

        log(
            "LOGGER",
            "INITIALIZED",
            "Persistent diagnostic logging started. File=${LOG_DIRECTORY}/$LOG_FILENAME"
        )
    }

    fun installCrashHandler() {
        synchronized(lock) {
            if (crashHandlerInstalled) return

            val previous = Thread.getDefaultUncaughtExceptionHandler()

            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                DiagnosticLogger.error(
                    "CRASH",
                    "Uncaught exception on thread ${thread.name}",
                    error
                )

                previous?.uncaughtException(thread, error)
            }

            crashHandlerInstalled = true
        }

        log("CRASH", "HANDLER_INSTALLED", "Uncaught exception logging enabled.")
    }

    fun log(component: String, event: String, detail: String = "") {
        write("I", component, event, detail, null)
    }

    fun warn(component: String, event: String, detail: String = "", throwable: Throwable? = null) {
        write("W", component, event, detail, throwable)
    }

    fun error(component: String, event: String, throwable: Throwable? = null) {
        write("E", component, event, "", throwable)
    }

    private fun write(
        level: String,
        component: String,
        event: String,
        detail: String,
        throwable: Throwable?
    ) {
        val timestamp = SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss.SSS",
            Locale.US
        ).format(Date())

        val message = buildString {
            append(event)

            if (detail.isNotBlank()) {
                append(" | ")
                append(detail)
            }

            if (throwable != null) {
                append(" | ")
                append(throwable.javaClass.name)
                append(": ")
                append(throwable.message.orEmpty())
                append("\n")
                append(throwable.stackTraceToString())
            }
        }

        val safeMessage = redact(message)
        val tag = "TSB_${component.uppercase(Locale.US).take(15)}"
        val consoleMessage = "$timestamp $component: $safeMessage"

        when (level) {
            "E" -> Log.e(tag, consoleMessage)
            "W" -> Log.w(tag, consoleMessage)
            else -> Log.i(tag, consoleMessage)
        }

        appendToFile("$consoleMessage\n")
    }

    private fun appendToFile(line: String) {
        synchronized(lock) {
            val target = logFile ?: return

            try {
                rotateIfNecessary(target)

                FileOutputStream(target, true).use { output ->
                    output.write(line.toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            } catch (e: Exception) {
                Log.e("TabloSignalToolbox", "Failed to write diagnostic log", e)
            }
        }
    }

    private fun rotateIfNecessary(file: File) {
        if (!file.exists() || file.length() < MAX_LOG_BYTES) return

        val oldest = File(file.parentFile, "$LOG_FILENAME.$ROTATED_LOG_COUNT")
        oldest.delete()

        for (index in ROTATED_LOG_COUNT - 1 downTo 1) {
            val source = File(file.parentFile, "$LOG_FILENAME.$index")
            val destination = File(file.parentFile, "$LOG_FILENAME.${index + 1}")

            if (source.exists() && !source.renameTo(destination)) {
                Log.w("TabloSignalToolbox", "Could not rotate ${source.name}")
            }
        }

        val firstBackup = File(file.parentFile, "$LOG_FILENAME.1")
        if (!file.renameTo(firstBackup)) {
            Log.w("TabloSignalToolbox", "Could not rotate current diagnostic log")
        }
    }

    /**
     * Describes an endpoint without exposing query strings or sensitive path tokens.
     */
    fun safeEndpoint(address: String): String {
        return try {
            val url = URL(address)
            var path = url.path

            path = Regex("(?i)(/player/sessions/)[^/]+")
                .replace(path) { "${it.groupValues[1]}[REDACTED]" }

            path = Regex("(?i)(/api/v2/account/)[^/]+(/guide/)")
                .replace(path) { "${it.groupValues[1]}[REDACTED]${it.groupValues[2]}" }

            val port = if (url.port >= 0) ":${url.port}" else ""
            val query = if (url.query.isNullOrEmpty()) "" else "?[REDACTED]"

            "host=${url.host}$port path=$path$query"
        } catch (_: Exception) {
            "[ENDPOINT REDACTED]"
        }
    }

    /**
     * Redacts URLs and common credential/token fields from arbitrary log messages.
     */
    private fun redact(input: String): String {
        var result = input

        result = Regex(
            """https?://[^\s"'<>]+""",
            RegexOption.IGNORE_CASE
        ).replace(result, "[URL REDACTED]")

        result = Regex(
            """(?i)\b(authorization|lighthouse|access_token|refresh_token|password|passwd|client_secret|session_token|token)\b(\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;]+)"""
        ).replace(result) {
            "${it.groupValues[1]}${it.groupValues[2]}[REDACTED]"
        }

        result = Regex(
            """(?i)\bBearer\s+[^\s,;]+"""
        ).replace(result, "Bearer [REDACTED]")

        return result
    }
}
