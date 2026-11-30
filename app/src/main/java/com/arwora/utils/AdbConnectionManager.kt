package com.arwora.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPair
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent Wireless ADB Connection & Toggle State Auto-Reconnect Engine.
 *
 * Responsibilities:
 * 1. Observes `Settings.Global` (`adb_wifi_enabled`, `adb_wifi_server_port`, `adb_enabled`) via
 *    a [ContentObserver] plus local state broadcasts to detect Wireless Debugging OFF -> ON toggles.
 * 2. Retrieves cached RSA-2048 keys, host (`127.0.0.1` loopback preferred), and last known port
 *    from [AdbSecureVault].
 * 3. Performs sub-second parallel smart port handshaking across `[sysPort, cachedPort, port ± 5]`
 *    plus local `/proc/net/tcp*` listening ports and `PrivilegedShellExecutor` `adb connect` bridge,
 *    re-establishing the persistent ADB connection automatically without a 6-digit pairing code.
 */
object AdbConnectionManager {

    private const val TAG = "AdbConnectionManager"

    const val STATUS_SECURELY_PAIRED_CONNECTED = "Securely Paired & Connected"
    const val STATUS_TOGGLED_OFF = "Toggled Off - Turn ON Debugging to Auto-Connect"
    const val STATUS_AUTO_CONNECTING = "Paired - Auto-Connecting..."
    const val STATUS_PAIRED_READY = "Paired - Ready to Auto-Connect"
    const val STATUS_NOT_PAIRED = "Not Paired"

    const val ACTION_ADB_STATE_CHANGED = "com.arwora.action.ADB_STATE_CHANGED"
    const val EXTRA_REASON = "reason"

    private const val FAST_PROBE_TIMEOUT_MS = 220
    private const val SMART_SCAN_BUDGET_MS = 1_000L
    private const val ADJACENT_PORT_DELTA = 5

    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reconnectMutex = Mutex()
    private val isObserving = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var settingsObserver: ContentObserver? = null

    @Volatile
    private var localStateReceiver: BroadcastReceiver? = null

    @Volatile
    private var lastObservedWirelessSetting: Boolean? = null

    @Volatile
    private var lastObservedSystemPort: Int? = null

    @Volatile
    private var activeReconnectJob: Job? = null

    // Deterministic test hooks for Robolectric JVM verification
    internal var tcpPortProbeOverride: ((String, Int) -> Boolean)? = null
    internal var verifiedHandshakeOverride: ((String, Int, KeyPair) -> Pair<Boolean, String>)? = null
    internal var systemPortOverride: ((Context) -> Int?)? = null
    internal var procListeningPortsOverride: (() -> List<Int>)? = null
    internal var mDnsFallbackOverride: (suspend (Context, Int?) -> Pair<Boolean, String>)? = null

    private val _isSecurelyPaired = MutableStateFlow(false)
    val isSecurelyPaired: StateFlow<Boolean> = _isSecurelyPaired.asStateFlow()

    private val _isWirelessDebuggingEnabled = MutableStateFlow(false)
    val isWirelessDebuggingEnabled: StateFlow<Boolean> = _isWirelessDebuggingEnabled.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isAutoReconnecting = MutableStateFlow(false)
    val isAutoReconnecting: StateFlow<Boolean> = _isAutoReconnecting.asStateFlow()

    private val _statusBadgeText = MutableStateFlow(STATUS_NOT_PAIRED)
    val statusBadgeText: StateFlow<String> = _statusBadgeText.asStateFlow()

    private val _activeEndpointLabel = MutableStateFlow<String?>(null)
    val activeEndpointLabel: StateFlow<String?> = _activeEndpointLabel.asStateFlow()

    internal fun resetTestOverrides() {
        tcpPortProbeOverride = null
        verifiedHandshakeOverride = null
        systemPortOverride = null
        procListeningPortsOverride = null
        mDnsFallbackOverride = null
        lastObservedWirelessSetting = null
        lastObservedSystemPort = null
        activeReconnectJob?.cancel()
        activeReconnectJob = null
        _isAutoReconnecting.value = false
    }

    fun startObserving(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        refreshStatus(appCtx)

        if (!isObserving.compareAndSet(false, true)) {
            return
        }

        val handler = Handler(Looper.getMainLooper())
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                handleSettingsChange(appCtx, uri?.lastPathSegment ?: "settings_change")
            }
        }
        settingsObserver = observer

        runCatching {
            val resolver = appCtx.contentResolver
            Settings.Global.getUriFor("adb_wifi_enabled")?.let {
                resolver.registerContentObserver(it, false, observer)
            }
            Settings.Global.getUriFor("adb_wifi_server_port")?.let {
                resolver.registerContentObserver(it, false, observer)
            }
            Settings.Global.getUriFor(Settings.Global.ADB_ENABLED)?.let {
                resolver.registerContentObserver(it, false, observer)
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to register Settings.Global ContentObserver: ${err.message}")
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == ACTION_ADB_STATE_CHANGED) {
                    val reason = intent.getStringExtra(EXTRA_REASON) ?: "local_broadcast"
                    handleSettingsChange(appCtx, reason)
                }
            }
        }
        localStateReceiver = receiver

        runCatching {
            val filter = IntentFilter(ACTION_ADB_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to register local ADB state receiver: ${err.message}")
        }

        lastObservedWirelessSetting = isWirelessToggleOn(appCtx)
        lastObservedSystemPort = readSystemPort(appCtx)
        Log.i(TAG, "AdbConnectionManager ContentObserver active (wirelessOn=$lastObservedWirelessSetting)")
    }

    fun stopObserving(context: Context? = null) {
        val ctx = context?.applicationContext ?: appContext
        if (!isObserving.compareAndSet(true, false)) {
            return
        }
        settingsObserver?.let { obs ->
            runCatching { ctx?.contentResolver?.unregisterContentObserver(obs) }
        }
        settingsObserver = null
        localStateReceiver?.let { rx ->
            runCatching { ctx?.unregisterReceiver(rx) }
        }
        localStateReceiver = null
        activeReconnectJob?.cancel()
        activeReconnectJob = null
    }

    fun notifyLocalStateChanged(context: Context, reason: String = "manual_signal") {
        val appCtx = context.applicationContext
        val intent = Intent(ACTION_ADB_STATE_CHANGED).apply {
            setPackage(appCtx.packageName)
            putExtra(EXTRA_REASON, reason)
        }
        runCatching { appCtx.sendBroadcast(intent) }
        handleSettingsChange(appCtx, reason)
    }

    /**
     * Suppresses redundant 6-digit pairing dialogs whenever valid RSA keys and `is_paired = true`
     * are sealed inside [AdbSecureVault] (and the session was not revoked by Android).
     */
    fun shouldSuppressPairingPrompt(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (NativeAdbManager.isSessionForgotten.value) return false
        return AdbSecureVault.hasValidPairedCredentials(appCtx) ||
            EncryptedAdbCredentialStore.loadState(appCtx).isPaired
    }

    fun computeStatusBadgeText(
        isPaired: Boolean,
        isConnected: Boolean,
        isWirelessDebuggingEnabled: Boolean,
        isReconnecting: Boolean = false
    ): String {
        return when {
            isPaired && isConnected -> STATUS_SECURELY_PAIRED_CONNECTED
            isPaired && !isWirelessDebuggingEnabled -> STATUS_TOGGLED_OFF
            isPaired && isReconnecting -> STATUS_AUTO_CONNECTING
            isPaired -> STATUS_PAIRED_READY
            else -> STATUS_NOT_PAIRED
        }
    }

    fun refreshStatus(context: Context): String {
        val appCtx = context.applicationContext
        appContext = appCtx
        val paired = AdbSecureVault.hasValidPairedCredentials(appCtx) ||
            (EncryptedAdbCredentialStore.loadState(appCtx).isPaired && !NativeAdbManager.isSessionForgotten.value)
        val connected = NativeAdbManager.isAdbReady()
        val wirelessOn = isWirelessToggleOn(appCtx) || connected

        _isSecurelyPaired.value = paired
        _isConnected.value = connected
        _isWirelessDebuggingEnabled.value = wirelessOn

        val endpointHost = NativeAdbManager.connectedHost.value
        val endpointPort = NativeAdbManager.connectedPort.value
        _activeEndpointLabel.value = if (connected && !endpointHost.isNullOrBlank() && endpointPort != null && endpointPort in 1024..65535) {
            "$endpointHost:$endpointPort"
        } else {
            null
        }

        val badge = computeStatusBadgeText(
            isPaired = paired,
            isConnected = connected,
            isWirelessDebuggingEnabled = wirelessOn,
            isReconnecting = _isAutoReconnecting.value
        )
        _statusBadgeText.value = badge
        return badge
    }

    internal fun handleSettingsChange(context: Context, reason: String) {
        val appCtx = context.applicationContext
        val wasEnabled = lastObservedWirelessSetting
        val isNowEnabled = isWirelessToggleOn(appCtx)
        val prevPort = lastObservedSystemPort
        val currentPort = readSystemPort(appCtx)

        lastObservedWirelessSetting = isNowEnabled
        lastObservedSystemPort = currentPort

        NativeAdbManager.checkWirelessDebuggingState(appCtx)

        if (!isNowEnabled) {
            if (NativeAdbManager.isAdbReady()) {
                NativeAdbManager.disconnect(userInitiated = false)
            }
            refreshStatus(appCtx)
            return
        }

        val vault = AdbSecureVault.loadSnapshot(appCtx)
        val hasValidCreds = AdbSecureVault.hasValidPairedCredentials(appCtx) ||
            EncryptedAdbCredentialStore.loadState(appCtx).isPaired
        if (!hasValidCreds || vault.userStopped || NativeAdbManager.isSessionForgotten.value) {
            refreshStatus(appCtx)
            return
        }

        val toggledBackOn = (wasEnabled == false && isNowEnabled)
        val portRotated = (currentPort != null && currentPort != prevPort)
        val disconnectedWhileOn = !NativeAdbManager.isAdbReady()

        if (toggledBackOn || portRotated || disconnectedWhileOn) {
            Log.i(
                TAG,
                "Triggering instant silent ADB reconnect (reason=$reason, toggledBackOn=$toggledBackOn, portRotated=$portRotated)"
            )
            triggerAsyncAutoReconnect(appCtx, reason)
        } else {
            refreshStatus(appCtx)
        }
    }

    fun triggerAsyncAutoReconnect(context: Context, reason: String = "toggle_on") {
        val appCtx = context.applicationContext
        activeReconnectJob?.cancel()
        activeReconnectJob = managerScope.launch {
            reconnectImmediately(appCtx, force = false, reason = reason)
        }
    }

    /**
     * Generates a prioritized deduplicated port scan sequence:
     * 1. Current `Settings.Global` `adb_wifi_server_port` (if valid)
     * 2. Last known cached port from [AdbSecureVault]
     * 3. Adjacent ports `[port - delta .. port + delta]` ordered closest-first (`+1, -1, +2, -2, ...`)
     * 4. Active `/proc/net/tcp*` listening ports (and standard fallback 5555)
     */
    internal fun buildSmartPortCandidates(
        cachedPort: Int,
        systemPort: Int? = null,
        procListeningPorts: List<Int> = emptyList(),
        delta: Int = ADJACENT_PORT_DELTA
    ): List<Int> {
        val ordered = LinkedHashSet<Int>()
        if (systemPort != null && systemPort in 1024..65535) {
            ordered.add(systemPort)
        }
        if (cachedPort in 1024..65535) {
            ordered.add(cachedPort)
            for (offset in 1..delta) {
                val up = cachedPort + offset
                if (up in 1024..65535) ordered.add(up)
                val down = cachedPort - offset
                if (down in 1024..65535) ordered.add(down)
            }
        }
        procListeningPorts.filter { it == 5555 || it in 30000..65535 }.forEach { ordered.add(it) }
        return ordered.toList()
    }

    /**
     * Performs end-to-end encrypted smart reconnect without showing any pairing dialog:
     * - Retrieves loopback/cached host (`127.0.0.1` prioritized) + cached port + RSA keypair from [AdbSecureVault]
     * - Probes cached port and adjacent `[port ± 5]` / listening ports in parallel within 1 second
     * - Executes optional `adb connect <host>:<port>` via [PrivilegedShellExecutor] (if Shizuku active)
     * - Authenticates directly over socket with [NativeAdbManager] using the sealed RSA-2048 keypair
     */
    suspend fun reconnectImmediately(
        context: Context,
        force: Boolean = true,
        reason: String = "auto_reconnect"
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        appContext = appCtx

        reconnectMutex.withLock {
            val vault = AdbSecureVault.loadSnapshot(appCtx)
            val fallbackCreds = EncryptedAdbCredentialStore.loadState(appCtx)
            val isPaired = vault.isPaired || fallbackCreds.isPaired
            val userStopped = vault.userStopped || fallbackCreds.userStopped
            val keyPair = AdbSecureVault.loadKeyPair(appCtx) ?: runCatching {
                AdbSecureVault.loadOrCreateKeyPair(appCtx)
            }.getOrNull()

            if (!isPaired || keyPair == null || NativeAdbManager.isSessionForgotten.value) {
                refreshStatus(appCtx)
                return@withLock Pair(false, "Device not paired yet. Pair once to enable instant auto-reconnect.")
            }
            if (!force && userStopped) {
                refreshStatus(appCtx)
                return@withLock Pair(false, "Wireless ADB paused by user.")
            }
            if (!isWirelessToggleOn(appCtx) && !force) {
                refreshStatus(appCtx)
                return@withLock Pair(false, STATUS_TOGGLED_OFF)
            }

            _isAutoReconnecting.value = true
            refreshStatus(appCtx)

            try {
                val cachedPort = vault.port.takeIf { it in 1024..65535 }
                    ?: fallbackCreds.connectPort.takeIf { it in 1024..65535 }
                    ?: -1
                val systemPort = readSystemPort(appCtx)
                val procPorts = readProcListeningPortsSafe()

                val portCandidates = buildSmartPortCandidates(
                    cachedPort = cachedPort,
                    systemPort = systemPort,
                    procListeningPorts = procPorts
                )

                // Always prioritize loopback 127.0.0.1 first for end-to-end local socket security
                val hostCandidates = buildList {
                    add(AdbSecureVault.LOOPBACK_HOST)
                    val savedHost = vault.host.takeIf { it.isNotBlank() && it != AdbSecureVault.LOOPBACK_HOST }
                        ?: fallbackCreds.host.takeIf { it.isNotBlank() && it != AdbSecureVault.LOOPBACK_HOST }
                    if (savedHost != null) add(savedHost)
                    NativeAdbManager.getLocalWifiIpAddress(appCtx)
                        ?.takeIf { it.isNotBlank() && it != AdbSecureVault.LOOPBACK_HOST }
                        ?.let { add(it) }
                }.distinct()

                val discoveredEndpoints = withTimeoutOrNull(SMART_SCAN_BUDGET_MS) {
                    probeReachableEndpointsInParallel(hostCandidates, portCandidates)
                }.orEmpty()

                var rejectedError: String? = null
                val triedEndpoints = LinkedHashSet<Pair<String, Int>>()

                suspend fun attemptEndpoint(host: String, port: Int): Pair<Boolean, String>? {
                    if (!triedEndpoints.add(host to port)) return null
                    // If an elevated engine like Shizuku is also active, issue `adb connect <ip>:<port>` cleanly
                    if (PrivilegedShellExecutor.hasShizukuPermission()) {
                        runCatching {
                            PrivilegedShellExecutor.execute(
                                command = "adb connect $host:$port",
                                timeoutMs = 900L,
                                context = appCtx
                            )
                        }
                    }
                    val (ok, detail) = performHandshake(host, port, keyPair)
                    if (ok) {
                        AdbSecureVault.saveConnectionSnapshot(
                            context = appCtx,
                            host = host,
                            port = port,
                            isPaired = true,
                            keyPair = keyPair
                        )
                        NativeAdbManager.onVaultConnected(appCtx, host, port)
                        refreshStatus(appCtx)
                        Log.i(TAG, "Silent ADB auto-reconnect succeeded on $host:$port (reason=$reason)")
                        return Pair(true, "Securely Paired & Connected ($host:$port)")
                    }
                    if (NativeAdbManager.isAuthRejectionError(detail)) {
                        rejectedError = detail
                    }
                    return null
                }

                // 1. Prioritize endpoints confirmed reachable by parallel sub-second scan
                for ((host, port) in discoveredEndpoints) {
                    val connected = attemptEndpoint(host, port)
                    if (connected != null) return@withLock connected
                    if (rejectedError != null) break
                }

                // 2. If scan timed out or returned empty on mocked loopback, try exact cached/system port directly
                if (rejectedError == null) {
                    val priorityPorts = listOfNotNull(systemPort, cachedPort.takeIf { it in 1024..65535 }).distinct()
                    for (port in priorityPorts) {
                        for (host in hostCandidates) {
                            val connected = attemptEndpoint(host, port)
                            if (connected != null) return@withLock connected
                            if (rejectedError != null) break
                        }
                        if (rejectedError != null) break
                    }
                }

                if (rejectedError != null) {
                    NativeAdbManager.forgetPairedDeviceAndReset(appCtx)
                    refreshStatus(appCtx)
                    return@withLock Pair(false, "Saved ADB authorization rejected by device ($rejectedError). Please pair again.")
                }

                // 3. Final mDNS fallback (_adb-tls-connect._tcp) if port rotated outside ±5 window
                val pairingPort = vault.pairingPort.takeIf { it in 1024..65535 }
                val fallbackRes = mDnsFallbackOverride?.invoke(appCtx, pairingPort)
                    ?: NativeAdbManager.connectWirelessAdb(appCtx, excludePairingPort = pairingPort)
                refreshStatus(appCtx)
                fallbackRes
            } finally {
                _isAutoReconnecting.value = false
                refreshStatus(appCtx)
            }
        }
    }

    private suspend fun probeReachableEndpointsInParallel(
        hosts: List<String>,
        ports: List<Int>
    ): List<Pair<String, Int>> = coroutineScope {
        if (hosts.isEmpty() || ports.isEmpty()) return@coroutineScope emptyList()
        val tasks = ports.flatMap { port ->
            hosts.map { host ->
                async {
                    if (isTcpReachable(host, port)) (host to port) else null
                }
            }
        }
        tasks.awaitAll().filterNotNull()
    }

    private fun isTcpReachable(host: String, port: Int): Boolean {
        tcpPortProbeOverride?.let { override ->
            return runCatching { override(host, port) }.getOrDefault(false)
        }
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), FAST_PROBE_TIMEOUT_MS)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun performHandshake(host: String, port: Int, keyPair: KeyPair): Pair<Boolean, String> {
        verifiedHandshakeOverride?.let { override ->
            return runCatching { override(host, port, keyPair) }
                .getOrElse { Pair(false, it.message ?: "Handshake error") }
        }
        return NativeAdbManager.performVerifiedHandshake(host, port, keyPair)
    }

    private fun readSystemPort(context: Context): Int? {
        systemPortOverride?.let { return it(context) }
        return NativeAdbManager.getSystemWirelessDebugPort(context)
    }

    private fun isWirelessToggleOn(context: Context): Boolean {
        val wirelessOnly = runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)
        val systemPortActive = readSystemPort(context) != null
        return wirelessOnly || systemPortActive
    }

    private fun readProcListeningPortsSafe(): List<Int> {
        procListeningPortsOverride?.let { return it() }
        val result = LinkedHashSet<Int>()
        listOf("/proc/net/tcp", "/proc/net/tcp6").forEach { path ->
            runCatching {
                val file = File(path)
                if (file.exists() && file.canRead()) {
                    WirelessPairingManager.parseProcNetTcpListeningPorts(file.readText(), minPort = 1024)
                        .forEach { result.add(it) }
                }
            }
        }
        return result.toList()
    }
}
