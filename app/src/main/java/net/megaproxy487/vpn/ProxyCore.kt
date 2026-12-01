package net.megaproxy487.vpn

import android.net.VpnService
import android.os.ParcelFileDescriptor
import net.megaproxy487.model.ProxyConfig
import org.json.JSONObject
import org.json.JSONArray
import mobile.Mobile
import mobile.Protector
import mobile.Reporter
import net.megaproxy487.data.operationResult
import java.util.concurrent.atomic.AtomicBoolean

interface ProxyCore {
    fun resolveProxy(host: String, status: (String) -> Unit): String?
    fun start(tunFd: Int, mtu: Int, config: ProxyConfig, status: (String) -> Unit): Boolean
    fun test(config: ProxyConfig, status: (String) -> Unit): ConnectionTestResult?
    fun stop()
}

data class Http3ProbeResult(val provider: String, val confirmed: Boolean)

data class ConnectionTestResult(val exitIp: String, val countryCode: String?, val http3: List<Http3ProbeResult> = emptyList(), val http3Fallback: Boolean = false)

internal fun parseConnectionTestResult(raw: String): ConnectionTestResult {
    val result = JSONObject(raw)
    return ConnectionTestResult(
        exitIp = result.getString("exitIp"),
        http3Fallback = result.optBoolean("http3Fallback", false),
        countryCode = result.optString("countryCode").takeIf(String::isNotBlank),
        http3 = result.optJSONArray("http3")?.let { probes ->
            (0 until probes.length()).mapNotNull { index ->
                val probe = probes.optJSONObject(index) ?: return@mapNotNull null
                val provider = when (probe.optString("provider")) {
                    "www.cloudflare.com" -> "Cloudflare"
                    "quic.browserleaks.com" -> "BrowserLeaks"
                    else -> return@mapNotNull null
                }
                Http3ProbeResult(provider, probe.optString("status") == "confirmed")
            }
        } ?: emptyList(),
    )
}

data class NativeConnectionStats(
    val downloadBytes: Long,
    val uploadBytes: Long,
    val tcpRttMillis: Double?,
    val tcpRetransmits: Long?,
    val quicRttMillis: Double? = null,
    val quicPacketsLost: Long? = null,
)

internal fun parseNativeConnectionStats(raw: String): NativeConnectionStats {
    val json = JSONObject(raw)
    return NativeConnectionStats(
        downloadBytes = json.getLong("downloadBytes"),
        uploadBytes = json.getLong("uploadBytes"),
        tcpRttMillis = if (json.isNull("tcpRttMillis")) null else json.getDouble("tcpRttMillis"),
        tcpRetransmits = if (json.isNull("tcpRetransmits")) null else json.getLong("tcpRetransmits"),
        quicRttMillis = if (json.isNull("quicRttMillis")) null else json.getDouble("quicRttMillis"),
        quicPacketsLost = if (json.isNull("quicPacketsLost")) null else json.getLong("quicPacketsLost"),
    )
}

object ConnectionStatsReader {
    fun snapshot(): NativeConnectionStats? = operationResult {
        parseNativeConnectionStats(Mobile.getStats())
    }.getOrNull()
}

/** JNI boundary for the Go/uTLS userspace TCP/IP stack. */
class NativeProxyCore(
    private val vpnService: VpnService,
    private val diagnostics: (String) -> Unit = DiagnosticLog::add,
    private val isCurrent: () -> Boolean = { true },
) : ProxyCore {
    private val bootstrap by lazy { Mobile.newBootstrapLookup() }
    private val callbacksEnabled = AtomicBoolean(true)
    private fun callbackFailure(error: Throwable) {
        android.util.Log.w("MegaProxy", "Native callback failed: ${error.javaClass.simpleName}")
    }
    private fun protector(): Protector = BridgeProtector(
        { callbacksEnabled.get() && isCurrent() }, vpnService::protect, ::callbackFailure,
    )
    private fun reporter(deliver: (String) -> Unit): Reporter = BridgeReporter(
        { callbacksEnabled.get() && isCurrent() }, deliver, ::callbackFailure,
    )

    internal fun configJson(config: ProxyConfig) = JSONObject()
        .put("type", config.type.name)
        .put("host", config.host.trim())
        .put("dialHost", config.resolvedProxyIp)
        .put("port", config.port)
        .put("username", config.username)
        .put("password", config.password)
        .put("privateKey", config.privateKey)
        .put("privateKeyPassphrase", config.privateKeyPassphrase.value)
        .put("sshProfile", config.sshProfile.name)
        .put("trustedHostKey", config.trustedHostKey)
        .put("acceptAnyHostKey", config.acceptAnyHostKey)
        .put("jumpHost", config.jumpHost.trim())
        .put("jumpDialHost", config.resolvedJumpIp)
        .put("jumpPort", config.jumpPort)
        .put("jumpUsername", config.jumpUsername)
        .put("jumpPassword", config.jumpPassword)
        .put("jumpPrivateKey", config.jumpPrivateKey)
        .put("jumpPrivateKeyPassphrase", config.jumpPrivateKeyPassphrase.value)
        .put("jumpTrustedHostKey", config.jumpTrustedHostKey)
        .put("jumpAllowInvalidProxyCertificate", config.jumpAllowInvalidProxyCertificate)
        .put("jumpAcceptAnyHostKey", config.jumpAcceptAnyHostKey)
        .put("sameJumpAuthentication", config.sameJumpAuthentication)
        .put("sshAuthMode", config.sshAuthMode.name)
        .put("sshPayload", config.sshPayload)
        .put("sshPayloadMode", config.sshPayloadMode)
        .put("sshPayloadTargetHost", config.sshPayloadTargetHost.trim())
        .put("sshPayloadTargetPort", config.sshPayloadTargetPort)
        .put("sshKeepaliveSeconds", config.sshKeepaliveSeconds)
        .put("sshMaxChannels", config.sshMaxChannels)
        .put("sshRotationMinutes", config.sshRotationMinutes)
        .put("sshRotationMb", config.sshRotationMb)
        .put("allowInvalidProxyCertificate", config.allowInvalidProxyCertificate)
        .put("preferHttp3", config.preferHttp3)
        .put("authProbeHost", if (config.type == net.megaproxy487.model.ProxyType.HTTPS) config.authProbeHost.trim() else "")
        .put("profile", config.profile.name)
        .put("customJa3", config.customJa3.trim())
        .put("dohUrl", if (config.dnsProvider.url.isNotEmpty()) config.dnsProvider.url else config.customDohUrl.trim())
        .put("allowInsecureDns", config.allowInsecureDns)
        .put("allowInvalidDohCertificate", config.allowInvalidDohCertificate)
        .put("dohFallbackUrls", JSONArray(config.dnsProvider.fallbackUrls()))
        .put("allowIpv6", config.allowIpv6)
        .put("bypassLocalNetworks", config.bypassLocalNetworks)
        .toString()

    override fun resolveProxy(host: String, status: (String) -> Unit): String? = operationResult {
        bootstrap.resolveProxy(host, protector(), reporter(diagnostics))
    }.onFailure {
        val message = it.cause?.message ?: it.message ?: "Unknown native error"
        diagnostics("event=bootstrap_dns result=failed reason=${nativeFailureReason(message)}")
        status("Proxy DNS failed: $message")
    }.getOrNull()

    override fun start(tunFd: Int, mtu: Int, config: ProxyConfig, status: (String) -> Unit): Boolean {
        var nativeStarted = false
        return operationResult {
            val reporter = reporter { message ->
                diagnostics(message)
                VpnRuntimeState.observeDiagnostic(message) { callbacksEnabled.get() && isCurrent() }
                if ("SSH_HOST_KEY_" in message || "dpi_hint=possible" in message || isProxyTunnelEstablished(message) || isBootstrapConnectionFailure(message)) status(message)
            }
            val json = configJson(config)
            // Java keeps its duplicate alive for the call; Go duplicates it on entry.
            // Even a linkage failure before Go is entered cannot leak a detached FD.
            ParcelFileDescriptor.fromFd(tunFd).use { borrowed ->
                if (config.strictSourceValidation) {
                    if (android.os.Build.VERSION.SDK_INT < 29) throw IllegalStateException(vpnService.getString(net.megaproxy487.R.string.strict_source_unsupported))
                    val uids = if (config.routeAllApps) null else config.selectedPackages.mapNotNullTo(mutableSetOf()) { name ->
                        operationResult { vpnService.packageManager.getApplicationInfo(name, 0).uid }.getOrNull()
                    }.ifEmpty { setOf(vpnService.applicationInfo.uid) }
                    val connectivity = vpnService.getSystemService(android.net.ConnectivityManager::class.java)
                    val validator = BridgeSourceValidator(
                        { callbacksEnabled.get() && isCurrent() },
                        uids,
                        { protocol, source, sourcePort, destination, destinationPort ->
                            connectivity.getConnectionOwnerUid(protocol,
                                java.net.InetSocketAddress(source, sourcePort),
                                java.net.InetSocketAddress(destination, destinationPort))
                        },
                    )
                    Mobile.startStrict(borrowed.fd.toLong(), mtu.toLong(), json, protector(), reporter, validator, config.sourceValidationLevel.udpRecheckMillis)
                } else {
                    Mobile.start(borrowed.fd.toLong(), mtu.toLong(), json, protector(), reporter)
                }
                nativeStarted = true
            }
            status("TCP is protected by ${config.type.title}")
            true
        }.getOrElse {
            if (nativeStarted) stop()
            status("Native core error: ${it.message}")
            false
        }
    }

    override fun test(config: ProxyConfig, status: (String) -> Unit): ConnectionTestResult? = operationResult {
        val reporter = reporter { message ->
            diagnostics(message)
            if ("SSH_HOST_KEY_" in message) status(message)
        }
        val raw = Mobile.testConnection(configJson(config), protector(), reporter)
        parseConnectionTestResult(raw)
    }.onSuccess {
        status("Test passed: exit IP ${it.exitIp}")
    }.onFailure {
        val message = it.cause?.message ?: it.message ?: "Unknown native error"
        diagnostics("event=connection_test result=failed reason=${nativeFailureReason(message)}")
        status("Test failed: $message")
    }.getOrNull()

    override fun stop() {
        callbacksEnabled.set(false)
        bootstrap.cancel()
        operationResult { Mobile.stop() }.onFailure(::callbackFailure)
    }
}
