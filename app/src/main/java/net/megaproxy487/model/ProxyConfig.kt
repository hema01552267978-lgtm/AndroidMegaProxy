package net.megaproxy487.model

import java.net.URI
import androidx.annotation.StringRes
import net.megaproxy487.R

const val DEFAULT_VPN_MTU = 1400
val VPN_MTU_RANGE = 1280..65535

enum class SourceValidationLevel(val udpRecheckMillis: Long, @StringRes val labelResource: Int) {
    STANDARD(1000, R.string.source_level_standard),
    STRICT(0, R.string.source_level_strict),
}

/** OpenSSH stores a length-prefixed cipher name immediately after the openssh-key-v1 NUL. */
internal fun protectedSshKey(pem: String): Boolean {
    if (pem.lineSequence().any { it.startsWith("Proc-Type:") && it.contains("ENCRYPTED") }) return true
    val marker = "-----BEGIN OPENSSH PRIVATE KEY-----"
    if (!pem.contains(marker)) return false
    val prefix = pem.substringAfter(marker).asSequence().filterNot(Char::isWhitespace).take(32).joinToString("")
    val header = runCatching { java.util.Base64.getDecoder().decode(prefix) }.getOrNull() ?: return false
    val magic = "openssh-key-v1\u0000"
    if (header.size < 23 || String(header, 0, magic.length, Charsets.US_ASCII) != magic) return false
    return String(header, magic.length, 8, Charsets.US_ASCII) != "\u0000\u0000\u0000\u0004none"
}

data class KeyPassphrase(val value: String = "", val remember: Boolean = false) {
    override fun toString() = "KeyPassphrase(redacted)"
}

data class ProxyConfig(
    val type: ProxyType = ProxyType.HTTPS,
    val host: String = "",
    val port: Int = 443,
    val username: String = "",
    val password: String = "",
    val allowInvalidProxyCertificate: Boolean = false,
    val preferHttp3: Boolean = false,
    val authProbeHost: String = "",
    val profile: TlsProfile = TlsProfile.DEFAULT,
    val customJa3: String = "",
    val dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE,
    // Legacy portable key also stores explicit tcp:// and udp:// resolver endpoints.
    val customDohUrl: String = "",
    internal val allowInsecureDns: Boolean = false,
    internal val allowInvalidDohCertificate: Boolean = false,
    val selectedPackages: Set<String> = emptySet(),
    val allowIpv6: Boolean = false,
    val routeAllApps: Boolean = true,
    val bypassLocalNetworks: Boolean = true,
    val mtu: Int = DEFAULT_VPN_MTU,
    val strictSourceValidation: Boolean = false,
    val sourceValidationLevel: SourceValidationLevel = SourceValidationLevel.STANDARD,
    val resolvedProxyIp: String = "",
    val privateKey: String = "",
    val privateKeyPassphrase: KeyPassphrase = KeyPassphrase(),
    val sshProfile: SshProfile = SshProfile.DEFAULT,
    val trustedHostKey: String = "",
    val acceptAnyHostKey: Boolean = false,
    val jumpHost: String = "",
    val jumpPort: Int = type.defaultPort,
    val jumpUsername: String = "",
    val jumpPassword: String = "",
    val jumpPrivateKey: String = "",
    val jumpPrivateKeyPassphrase: KeyPassphrase = KeyPassphrase(),
    val jumpTrustedHostKey: String = "",
    val jumpAllowInvalidProxyCertificate: Boolean = false,
    val jumpAcceptAnyHostKey: Boolean = false,
    val sameJumpAuthentication: Boolean = true,
    val resolvedJumpIp: String = "",
    val sshAuthMode: SshAuthMode = SshAuthMode.AUTO,
    val sshPayload: String = "",
    val sshPayloadMode: String = "HTTP",
    val sshPayloadTargetHost: String = "",
    val sshPayloadTargetPort: Int = 0,
    val sshKeepaliveSeconds: Int = 30,
    val sshMaxChannels: Int = 32,
    val sshRotationMinutes: Int = 0,
    val sshRotationMb: Int = 0,
    // Opaque recovery data, never exported or put into Android saved state.
    internal val unreadableSecrets: Map<String, String> = emptyMap(),
    internal val storageUnavailable: Boolean = false,
) {
    internal fun withSshKey(value: String, jump: Boolean): ProxyConfig {
        val field = if (jump) "jumpPrivateKey" else "privateKey"
        if (value == (if (jump) jumpPrivateKey else privateKey) && field !in unreadableSecrets) return this
        val remaining = unreadableSecrets - field - (field + "Passphrase")
        return if (jump) copy(jumpPrivateKey = value, jumpPrivateKeyPassphrase = KeyPassphrase(), unreadableSecrets = remaining)
        else copy(privateKey = value, privateKeyPassphrase = KeyPassphrase(), unreadableSecrets = remaining)
    }

    val dnsTransport: DnsTransport
        get() = if (dnsProvider != DnsProvider.CUSTOM) DnsTransport.DOH else when (customDohUrl.trim().substringBefore(":").lowercase()) {
            "tcp" -> DnsTransport.TCP
            "udp" -> DnsTransport.UDP
            else -> DnsTransport.DOH
        }

    @StringRes
    fun connectionValidationError(): Int? = profileValidationError() ?: when {
        needsSshPassphrase(false) -> R.string.ssh_unlock_destination
        needsSshPassphrase(true) -> R.string.ssh_unlock_jump
        else -> null
    }

    internal fun needsSshPassphrase(jump: Boolean, requireSaved: Boolean = false): Boolean {
        if (!type.isSsh || sshAuthMode == SshAuthMode.PASSWORD_ONLY ||
            (jump && (type != ProxyType.SSH_JUMP || sameJumpAuthentication))) return false
        val phrase = if (jump) jumpPrivateKeyPassphrase else privateKeyPassphrase
        return (phrase.value.isEmpty() || requireSaved && !phrase.remember) &&
            protectedSshKey(if (jump) jumpPrivateKey else privateKey)
    }

    @StringRes
    fun profileValidationError(): Int? = when {
        storageUnavailable -> R.string.error_config_storage
        mtu !in VPN_MTU_RANGE -> R.string.mtu_invalid
        unavailableAuthentication() -> R.string.error_credentials_unavailable
        host.isBlank() -> if (!type.isSsh) R.string.validation_proxy_host else R.string.validation_ssh_host
        !validProxyHost(host) -> R.string.validation_host_format
        port !in 1..65535 -> R.string.validation_port
        type == ProxyType.HTTPS && !validAuthProbeHost(authProbeHost.trim()) -> R.string.validation_auth_probe_host
        type.isHttpProxy && username.isBlank() -> R.string.validation_basic_username
        type.isHttpProxy && ':' in username -> R.string.validation_basic_username_colon
        type.isHttpProxy && password.isBlank() -> R.string.validation_basic_password
        type.isSsh && username.isBlank() -> R.string.validation_ssh_username
        sshPayload.length > 16 * 1024 -> R.string.validation_ssh_payload
        sshPayloadMode !in setOf("HTTP", "DIRECT", "WEBSOCKET") -> R.string.validation_ssh_payload
        sshPayloadTargetHost.isNotBlank() && !validProxyHost(sshPayloadTargetHost.trim()) -> R.string.validation_ssh_payload
        sshPayloadTargetPort !in 0..65535 -> R.string.validation_ssh_payload
        type == ProxyType.SOCKS5 && ((username.isEmpty() != password.isEmpty()) ||
            username.toByteArray(Charsets.UTF_8).size > 255 || password.toByteArray(Charsets.UTF_8).size > 255) -> R.string.validation_socks5_auth
        type.hasJump && jumpHost.isBlank() -> R.string.validation_jump_host
        type.hasJump && !validProxyHost(jumpHost) -> R.string.validation_jump_host_format
        type.hasJump && jumpPort !in 1..65535 -> R.string.validation_jump_port
        type == ProxyType.SSH_JUMP && !sameJumpAuthentication && jumpUsername.isBlank() -> R.string.validation_jump_ssh_username
        type == ProxyType.HTTPS_JUMP && !sameJumpAuthentication && jumpUsername.isBlank() -> R.string.validation_jump_basic_username
        type == ProxyType.HTTPS_JUMP && !sameJumpAuthentication && ':' in jumpUsername -> R.string.validation_basic_username_colon
        type == ProxyType.HTTPS_JUMP && !sameJumpAuthentication && jumpPassword.isBlank() -> R.string.validation_jump_basic_password
        type.isHttpProxy && profile == TlsProfile.CUSTOM && Ja3Spec.parse(customJa3) == null ->
            R.string.validation_ja3
        type == ProxyType.MASQUE && profile == TlsProfile.CUSTOM && !validQuicJa3(customJa3) -> R.string.validation_quic_ja3
        dnsTransport != DnsTransport.DOH && !allowInsecureDns -> R.string.validation_insecure_dns_disabled
        dnsTransport != DnsTransport.DOH && !validPlainDnsUrl(customDohUrl.trim()) -> R.string.validation_dns_server
        dnsProvider == DnsProvider.CUSTOM && dnsTransport == DnsTransport.DOH && !customDohUrl.trim().startsWith("https://", ignoreCase = true) ->
            R.string.validation_doh_https_required
        dnsProvider == DnsProvider.CUSTOM && dnsTransport == DnsTransport.DOH && !validDohUrl(customDohUrl.trim()) ->
            R.string.validation_doh_url
        else -> null
    }

    @StringRes
    fun validationError(): Int? = connectionValidationError()

    private fun unavailableAuthentication(): Boolean {
        val fields = if (!type.isSsh) listOf("password") else when (sshAuthMode) {
            SshAuthMode.PASSWORD_ONLY -> listOf("password")
            SshAuthMode.KEY_ONLY -> listOf("privateKey", "privateKeyPassphrase")
            else -> listOf("password", "privateKey", "privateKeyPassphrase")
        }
        return fields.any { it in unreadableSecrets } ||
            (type.hasJump && !sameJumpAuthentication && fields.any {
                "jump${it.replaceFirstChar(Char::uppercaseChar)}" in unreadableSecrets
            })
    }
}

enum class ProxyType(val title: String, val defaultPort: Int) {
    HTTPS("HTTPS", 443),
    SOCKS5("SOCKS5", 1080),
    MASQUE("MASQUE (HTTP/3)", 443),
    HTTPS_JUMP("HTTPS with Jump", 443),
    SSH("SSH", 22),
    SSH_JUMP("SSH with Jump", 22);

    val isHttps: Boolean get() = this == HTTPS || this == HTTPS_JUMP
    val isSsh: Boolean get() = this == SSH || this == SSH_JUMP
    val isHttpProxy: Boolean get() = isHttps || this == MASQUE
    val hasJump: Boolean get() = this == HTTPS_JUMP || this == SSH_JUMP
}

enum class SshProfile(val title: String) {
    DEFAULT("Default (currently OpenSSH/Termux)"),
    OPENSSH_TERMUX("OpenSSH / Termux"),
    CONNECTBOT("ConnectBot"),
    JUICESSH("JuiceSSH"),
    TERMIUS_ANDROID("Termius Android"),
}

enum class SshAuthMode(val title: String) {
    AUTO("Auto: key, then password"),
    PASSWORD_ONLY("Password only"),
    KEY_ONLY("Private key only"),
}

enum class FailoverMode(val title: String) {
    DISABLED("Disabled"),
    SELECTED("Selected profiles"),
    ALL("All profiles"),
}

data class ProxyProfile(
    val id: String,
    val name: String = "",
    val colorIndex: Int,
    val countryCode: String = "",
    val config: ProxyConfig = ProxyConfig(),
) {
    val displayName: String
        get() = name.trim().ifEmpty { config.host.trim().ifEmpty { "New profile" } }

    val flagEmoji: String
        get() {
            val code = countryCode.uppercase()
            if (!code.matches(Regex("[A-Z]{2}"))) return ""
            return code.map { character ->
                String(Character.toChars(0x1F1E6 + character.code - 'A'.code))
            }.joinToString("")
        }

    val displayNameWithFlag: String
        get() = listOf(flagEmoji, displayName).filter(String::isNotEmpty).joinToString(" ")
}

object ProfileColors {
    // Material Design 500 palette, excluding colors with poor contrast in light themes.
    val argb = listOf(
        0xFFF44336, 0xFFE91E63, 0xFF9C27B0, 0xFF673AB7,
        0xFF3F51B5, 0xFF2196F3, 0xFF009688, 0xFF4CAF50,
        0xFF8BC34A, 0xFFFF9800, 0xFFFF5722, 0xFF795548,
    )
}

enum class DnsTransport(@StringRes val titleRes: Int, val scheme: String) {
    DOH(R.string.dns_transport_doh, "https"),
    TCP(R.string.dns_transport_tcp, "tcp"),
    UDP(R.string.dns_transport_udp, "udp"),
}

enum class DnsProvider(val title: String, val url: String) {
    CLOUDFLARE("Cloudflare", "https://cloudflare-dns.com/dns-query"),
    GOOGLE("Google", "https://dns.google/dns-query"),
    QUAD9("Quad9", "https://dns.quad9.net/dns-query"),
    YANDEX("Yandex Basic", "https://common.dot.dns.yandex.net/dns-query"),
    YANDEX_SAFE("Yandex Safe", "https://safe.dot.dns.yandex.net/dns-query"),
    YANDEX_FAMILY("Yandex Family", "https://family.dot.dns.yandex.net/dns-query"),
    CUSTOM("Custom DoH URL", ""),

    ;

    fun fallbackUrls(): List<String> {
        // Never bypass an explicitly selected content-filtering policy.
        if (this == CUSTOM || this == YANDEX_SAFE || this == YANDEX_FAMILY) return emptyList()
        return entries.asSequence()
            .filter { it != this && it != CUSTOM && it != YANDEX_SAFE && it != YANDEX_FAMILY }
            .map(DnsProvider::url)
            .filter(String::isNotEmpty)
            .toList()
    }
}

enum class TlsProfile(val title: String, val available: Boolean = true) {
    DEFAULT("Default (currently Firefox Android)"),
    CHROME_ANDROID("Chrome Android 133 (uTLS)"),
    FIREFOX_ANDROID("Firefox Android 120 (uTLS)"),
    EDGE_ANDROID("Edge Android (awaiting a verified profile)", false),
    RANDOMIZED("Randomized compatible"),
    SAMSUNG_INTERNET("Samsung Internet (awaiting a verified profile)", false),
    YANDEX_BROWSER("Yandex Browser (awaiting a verified profile)", false),
    CUSTOM("Manual JA3"),
}

data class GlobalConnectionSettings(
    val tlsProfile: TlsProfile = TlsProfile.DEFAULT,
    val sshProfile: SshProfile = SshProfile.DEFAULT,
    val sshAuthMode: SshAuthMode = SshAuthMode.AUTO,
    val sshKeepaliveSeconds: Int = 30,
    val sshMaxChannels: Int = 32,
    val sshRotationMinutes: Int = 0,
    val sshRotationMb: Int = 0,
    val failoverMode: FailoverMode = FailoverMode.DISABLED,
    val failoverProfileIds: List<String> = emptyList(),
    val customJa3: String = "",
    val selectedPackages: Set<String> = emptySet(),
    val routeAllApps: Boolean = true,
    val bypassLocalNetworks: Boolean = true,
    val mtu: Int = DEFAULT_VPN_MTU,
    val sourceValidationOverride: Boolean? = null,
    val sourceValidationLevel: SourceValidationLevel = SourceValidationLevel.STANDARD,
) {
    val strictSourceValidation: Boolean
        get() = sourceValidationOverride ?: (!routeAllApps && android.os.Build.VERSION.SDK_INT >= 29)

    fun applyTo(config: ProxyConfig): ProxyConfig = config.copy(
        profile = if (tlsProfile == TlsProfile.DEFAULT) TlsProfile.FIREFOX_ANDROID else tlsProfile,
        customJa3 = if (config.type == ProxyType.MASQUE) config.customJa3 else customJa3,
        sshProfile = sshProfile,
        sshAuthMode = sshAuthMode,
        sshKeepaliveSeconds = sshKeepaliveSeconds,
        sshMaxChannels = sshMaxChannels,
        sshRotationMinutes = sshRotationMinutes,
        sshRotationMb = sshRotationMb,
        selectedPackages = selectedPackages,
        routeAllApps = routeAllApps,
        bypassLocalNetworks = bypassLocalNetworks,
        mtu = mtu,
        strictSourceValidation = strictSourceValidation,
        sourceValidationLevel = sourceValidationLevel,
    )
}

data class Ja3Spec(
    val tlsVersion: Int,
    val cipherSuites: List<Int>,
    val extensions: List<Int>,
    val supportedGroups: List<Int>,
    val ecPointFormats: List<Int>,
) {
    companion object {
        fun parse(value: String): Ja3Spec? = runCatching {
            require(value.length <= 8192)
            val fields = value.trim().split(',')
            require(fields.size == 5)
            fun numbers(field: String): List<Int> = if (field.isEmpty()) emptyList() else
                field.split('-').also { require(it.size <= 256) }.map {
                    require(it.matches(Regex("[0-9]+")))
                    it.toInt().also { number -> require(number in 0..65535) }
                }
            val version = numbers(fields[0]).single()
            require(version == 771 || version == 772)
            val ciphers = numbers(fields[1])
            require(ciphers.isNotEmpty())
            val points = numbers(fields[4])
            require(points.all { it <= 255 })
            Ja3Spec(version, ciphers, numbers(fields[2]), numbers(fields[3]), points)
        }.getOrNull()
    }
}

fun validProxyHost(host: String): Boolean = host.isNotEmpty() && if (':' in host) {
    validAuthProbeHost(host)
} else !host.contains(Regex("[/\\s\\[\\]@?#%]"))

internal fun validDohUrl(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
        uri.rawUserInfo == null && uri.rawFragment == null &&
        (uri.port == -1 || uri.port in 1..65535)
}.getOrDefault(false)

internal fun validQuicJa3(value: String): Boolean {
    val spec = Ja3Spec.parse(value) ?: return false
    return spec.cipherSuites.all { it in 4865..4867 } && spec.extensions.containsAll(listOf(16, 43, 51, 57))
}

internal fun validPlainDnsUrl(value: String): Boolean = runCatching {
    val uri = URI(value)
    val host = uri.host.orEmpty()
    val ipv4 = host.split('.').let { parts -> parts.size == 4 && parts.all { part ->
        part.toIntOrNull()?.let { it in 0..255 && it.toString() == part } == true
    } }
    uri.scheme.lowercase() in setOf("tcp", "udp") && (ipv4 || host.startsWith("[")) &&
        (uri.port == -1 || uri.port in 1..65535) && uri.rawPath.isNullOrEmpty() &&
        uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null
}.getOrDefault(false)

/** Hostname or IP literal: no URL, credentials, path or port. */
fun validAuthProbeHost(host: String): Boolean = host.isEmpty() ||
    (host.length <= 253 && host.contains(':') && !host.contains('%') && runCatching {
        val literal = host.removeSurrounding("[", "]")
        java.net.URI("https://[$literal]/").host != null
    }.getOrDefault(false)) ||
    (host.length <= 253 && host.split('.').all { label ->
        label.length in 1..63 && label.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"))
    })
