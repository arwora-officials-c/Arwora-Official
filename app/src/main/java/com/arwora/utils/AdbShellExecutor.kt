package com.arwora.utils

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

/**
 * Backward-compatible facade delegating all privileged shell routing and state management
 * to [PrivilegedShellExecutor].
 */
object AdbShellExecutor {

    const val SHIZUKU_PACKAGE_NAME = PrivilegedShellExecutor.SHIZUKU_PACKAGE_NAME
    const val SHIZUKU_PERMISSION_REQUEST_CODE = PrivilegedShellExecutor.SHIZUKU_PERMISSION_REQUEST_CODE

    internal var shizukuBinderProbeOverride: (() -> Boolean)?
        get() = PrivilegedShellExecutor.shizukuBinderProbeOverride
        set(value) {
            PrivilegedShellExecutor.shizukuBinderProbeOverride = value
        }

    internal var shizukuPermissionProbeOverride: (() -> Boolean)?
        get() = PrivilegedShellExecutor.shizukuPermissionProbeOverride
        set(value) {
            PrivilegedShellExecutor.shizukuPermissionProbeOverride = value
        }

    internal var shizukuCommandRunnerOverride: ((String, Long) -> NativeShellResult)?
        get() = PrivilegedShellExecutor.shizukuCommandRunnerOverride
        set(value) {
            PrivilegedShellExecutor.shizukuCommandRunnerOverride = value
        }

    internal var adbReadyProbeOverride: (() -> Boolean)?
        get() = PrivilegedShellExecutor.adbReadyProbeOverride
        set(value) {
            PrivilegedShellExecutor.adbReadyProbeOverride = value
        }

    internal var adbCommandRunnerOverride: (suspend (String, Long) -> NativeShellResult)?
        get() = PrivilegedShellExecutor.adbCommandRunnerOverride
        set(value) {
            PrivilegedShellExecutor.adbCommandRunnerOverride = value
        }

    val activeEngine: StateFlow<PrivilegeEngine>
        get() = PrivilegedShellExecutor.activeEngine

    val isShizukuBinderAlive: StateFlow<Boolean>
        get() = PrivilegedShellExecutor.isShizukuBinderAlive

    val isShizukuPermissionGranted: StateFlow<Boolean>
        get() = PrivilegedShellExecutor.isShizukuPermissionGranted

    val isAnyEngineReady: StateFlow<Boolean>
        get() = PrivilegedShellExecutor.isAnyEngineReady

    fun init(context: Context? = null) = PrivilegedShellExecutor.init(context)

    fun resetTestOverrides() = PrivilegedShellExecutor.resetTestOverrides()

    fun isShizukuRunning(): Boolean = PrivilegedShellExecutor.isShizukuRunning()

    fun hasShizukuPermission(): Boolean = PrivilegedShellExecutor.hasShizukuPermission()

    fun isWirelessAdbActive(context: Context? = null): Boolean =
        PrivilegedShellExecutor.isWirelessAdbActive(context)

    internal fun syncFromShizukuState(binderAlive: Boolean, granted: Boolean, context: Context? = null) =
        PrivilegedShellExecutor.syncFromShizukuState(binderAlive, granted, context)

    internal fun onShizukuPermissionResolved(granted: Boolean, context: Context? = null) =
        PrivilegedShellExecutor.onShizukuPermissionResolved(granted, context)

    fun resolveActiveEngine(context: Context? = null): PrivilegeEngine =
        PrivilegedShellExecutor.resolveActiveEngine(context)

    fun refreshEngineStatus(context: Context? = null): PrivilegeEngine =
        PrivilegedShellExecutor.refreshEngineStatus(context)

    fun isPrivilegedShellReady(context: Context? = null): Boolean =
        PrivilegedShellExecutor.isPrivilegedShellReady(context)

    fun getEngineStatusBadge(context: Context? = null): String =
        PrivilegedShellExecutor.getEngineStatusBadge(context)

    fun isShizukuInstalled(context: Context): Boolean =
        PrivilegedShellExecutor.isShizukuInstalled(context)

    fun requestShizukuPermission(requestCode: Int = ShizukuBridge.REQUEST_CODE): Boolean =
        PrivilegedShellExecutor.requestShizukuPermission(requestCode)

    fun openOrInstallShizuku(context: Context): Boolean =
        PrivilegedShellExecutor.openOrInstallShizuku(context)

    suspend fun execute(
        command: String,
        timeoutMs: Long = 10_000L,
        context: Context? = null
    ): NativeShellResult = PrivilegedShellExecutor.execute(
        command = command,
        timeoutMs = timeoutMs,
        context = context,
        allowStandardShellFallback = false
    )

    fun executeBlocking(
        command: String,
        timeoutMs: Long = 10_000L,
        context: Context? = null
    ): NativeShellResult = PrivilegedShellExecutor.executeBlocking(
        command = command,
        timeoutMs = timeoutMs,
        context = context,
        allowStandardShellFallback = false
    )

    suspend fun grantPermission(
        packageName: String,
        permission: String,
        timeoutMs: Long = 10_000L
    ): NativeShellResult = PrivilegedShellExecutor.grantPermission(
        packageName = packageName,
        permission = permission,
        timeoutMs = timeoutMs
    )

    suspend fun executeWithEngine(
        command: String,
        timeoutMs: Long = 10_000L,
        context: Context? = null
    ): DualEngineShellResult = PrivilegedShellExecutor.executeWithEngine(
        command = command,
        timeoutMs = timeoutMs,
        context = context,
        allowStandardShellFallback = false
    )
}
