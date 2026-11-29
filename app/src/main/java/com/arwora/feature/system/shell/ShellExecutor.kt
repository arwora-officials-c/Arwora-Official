package com.arwora.feature.system.shell

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.arwora.utils.NativeAdbManager
import com.arwora.utils.PrivilegeEngine
import com.arwora.utils.PrivilegedShellExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ShellExecutor {
    private const val TAG = "ShellExecutor"

    /**
     * Checks availability of any active privilege engine (Shizuku first, then Wireless ADB).
     */
    fun checkAdbStatus(context: Context): ShellStatus {
        return try {
            val engine = PrivilegedShellExecutor.refreshEngineStatus(context)
            when {
                engine == PrivilegeEngine.SHIZUKU || engine == PrivilegeEngine.WIRELESS_ADB -> ShellStatus.READY
                !NativeAdbManager.isWifiConnected(context) -> ShellStatus.WIFI_REQUIRED
                else -> ShellStatus.ADB_REQUIRED
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed checking privilege engine status", e)
            ShellStatus.DISCONNECTED
        }
    }

    fun getActiveEngineLabel(context: Context): String {
        return PrivilegedShellExecutor.getEngineStatusBadge(context)
    }

    /**
     * Automatically detects active Wi-Fi and binds to the local ADB daemon.
     */
    suspend fun connectAdb(context: Context): Pair<Boolean, String> {
        val result = NativeAdbManager.connectAutomatically(context)
        PrivilegedShellExecutor.refreshEngineStatus(context)
        return result
    }

    /**
     * Inspects if a command could be potentially destructive or unsafe.
     */
    fun isPotentiallyDangerous(command: String): Boolean {
        val trimmed = command.trim()
        val dangerousKeywords = listOf(
            "rm ", "rm -rf", "reboot", "shutdown", "svc power",
            "pm uninstall", "pm clear", "format ", "dd ",
            "wipe", "recovery", "fastboot", "settings put",
            "setprop", "chmod 777", "chmod -R", "chown",
            "kill -9", "pkill"
        )
        return dangerousKeywords.any { keyword ->
            trimmed.startsWith(keyword, ignoreCase = true) ||
                trimmed.contains(" $keyword", ignoreCase = true) ||
                trimmed.contains(";$keyword", ignoreCase = true) ||
                trimmed.contains("&&$keyword", ignoreCase = true) ||
                trimmed.contains("||$keyword", ignoreCase = true)
        }
    }

    /**
     * Executes a shell command via Shizuku (Priority 1) or Native Wireless ADB (Priority 2) on Dispatchers.IO.
     */
    suspend fun executeCommand(command: String): ShellCommandResult = withContext(Dispatchers.IO) {
        val startTime = SystemClock.elapsedRealtime()
        try {
            if (!PrivilegedShellExecutor.isPrivilegedShellReady()) {
                val elapsed = SystemClock.elapsedRealtime() - startTime
                return@withContext ShellCommandResult(
                    command = command,
                    stdout = "",
                    stderr = "Privilege engine not connected. Authorize Shizuku or connect Wireless ADB first.",
                    exitCode = -1,
                    executionTimeMs = elapsed
                )
            }

            val result = PrivilegedShellExecutor.executeWithEngine(command, timeoutMs = 30_000L)
            val executionTimeMs = SystemClock.elapsedRealtime() - startTime
            ShellCommandResult(
                command = command,
                stdout = if (result.success) result.output else "",
                stderr = if (result.success) "" else result.output,
                exitCode = result.exitCode,
                executionTimeMs = executionTimeMs
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Error executing shell command: $command", e)
            val executionTimeMs = SystemClock.elapsedRealtime() - startTime
            ShellCommandResult(
                command = command,
                stdout = "",
                stderr = e.message ?: "Failed to execute privileged command",
                exitCode = -1,
                executionTimeMs = executionTimeMs
            )
        }
    }

    /**
     * Inspects live logcat output via Shizuku -> Wireless ADB -> Standard Shell fallback.
     */
    suspend fun readLogcat(
        tailLines: Int = 200,
        filterTag: String? = null,
        context: Context? = null
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        val startTime = SystemClock.elapsedRealtime()
        val res = PrivilegedShellExecutor.readLogcat(tailLines = tailLines, filterTag = filterTag, context = context)
        ShellCommandResult(
            command = if (filterTag.isNullOrBlank()) "logcat -d -t $tailLines" else "logcat -d -t $tailLines -s $filterTag",
            stdout = if (res.success) res.output else "",
            stderr = if (res.success) "" else res.output,
            exitCode = res.exitCode,
            executionTimeMs = SystemClock.elapsedRealtime() - startTime
        )
    }
}
