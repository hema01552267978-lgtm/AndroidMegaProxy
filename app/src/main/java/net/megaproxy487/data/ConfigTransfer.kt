package net.megaproxy487.data

import net.megaproxy487.R
import net.megaproxy487.UiException
import net.megaproxy487.requireUi

import net.megaproxy487.model.DnsProvider
import net.megaproxy487.model.validAuthProbeHost
import net.megaproxy487.model.ProxyConfig
import net.megaproxy487.model.ProxyProfile
import net.megaproxy487.model.ProxyType
import net.megaproxy487.model.SshProfile
import net.megaproxy487.model.SshAuthMode
import net.megaproxy487.model.FailoverMode
import net.megaproxy487.model.TlsProfile
import net.megaproxy487.model.GlobalConnectionSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

enum class ConfigExportFormat(val extension: String, val mimeType: String) {
    PROXY_LIST("txt", "text/plain"),
    JSON("json", "application/json"),
}

data class PortableConfiguration(
    val profiles: List<ProxyProfile>,
    val activeProfileId: String?,
    val alwaysOnProfileId: String?,
    val diagnosticLogLimitMb: Int = 3,
    val globalConnectionSettings: GlobalConnectionSettings? = null,
    val skippedProfiles: Int = 0,
    val secretPresence: Map<String, ProfileSecretPresence> = emptyMap(),
    val notice: ConfigImportNotice = ConfigImportNotice(),
    val subscriptionPresent: Boolean = false,
    val subscription: ConfigSubscription? = null,
    val globalSettingFields: Set<String>? = null,
    val diagnosticLogLimitPresent: Boolean = true,
    val knockHostPresent: Set<String>? = null,
) {
    internal fun mergeGlobalSettings(current: GlobalConnectionSettings): GlobalConnectionSettings {
        val incoming = globalConnectionSettings ?: return current
        val fields = globalSettingFields ?: return incoming.copy(mtu = current.mtu, sourceValidationOverride = current.sourceValidationOverride, sourceValidationLevel = current.sourceValidationLevel)
        return current.copy(
            tlsProfile = if ("tls.fingerprint" in fields) incoming.tlsProfile else current.tlsProfile,
            customJa3 = if ("tls.customJa3" in fields) incoming.customJa3 else current.customJa3,
            sshProfile = if ("ssh.fingerprint" in fields) incoming.sshProfile else current.sshProfile,
            sshAuthMode = if ("ssh.authMode" in fields) incoming.sshAuthMode else current.sshAuthMode,
            sshKeepaliveSeconds = if ("ssh.keepaliveSeconds" in fields) incoming.sshKeepaliveSeconds else current.sshKeepaliveSeconds,
            sshMaxChannels = if ("ssh.maxChannels" in fields) incoming.sshMaxChannels else current.sshMaxChannels,
            sshRotationMinutes = if ("ssh.rotationMinutes" in fields) incoming.sshRotationMinutes else current.sshRotationMinutes,
            sshRotationMb = if ("ssh.rotationMb" in fields) incoming.sshRotationMb else current.sshRotationMb,
            failoverMode = if ("failover.mode" in fields) incoming.failoverMode else current.failoverMode,
            failoverProfileIds = if ("failover.profileIds" in fields) incoming.failoverProfileIds else current.failoverProfileIds,
            selectedPackages = if ("routing.selectedPackages" in fields) incoming.selectedPackages else current.selectedPackages,
            routeAllApps = if ("routing.routeAllApps" in fields) incoming.routeAllApps else current.routeAllApps,
            bypassLocalNetworks = if ("routing.bypassLocalNetworks" in fields) incoming.bypassLocalNetworks else current.bypassLocalNetworks,
        )
    }
}

data class ProfileSecretPresence(
    val password: Boolean = false,
    val privateKey: Boolean = false,
    val jumpPassword: Boolean = false,
    val jumpPrivateKey: Boolean = false,
)

object ConfigTransfer {
    const val SCHEMA_ID = "net.megaproxy487.config"
    const val LEGACY_SCHEMA_ID = "dev.megaproxy.config"
    const val SCHEMA_VERSION = 9

    fun isSupportedSchema(value: String): Boolean = value == SCHEMA_ID || value == LEGACY_SCHEMA_ID

    fun exportProxyList(profiles: List<ProxyProfile>, includePasswords: Boolean): String =
        profiles.filter { it.config.type == ProxyType.HTTPS || it.config.type == ProxyType.MASQUE || it.config.type == ProxyType.SOCKS5 }.joinToString("\n", postfix = "\n") { profile ->
            val config = profile.config
            requireExportableSecrets(config, includePasswords, false)
            val password = if (includePasswords) config.password else ""
            val userInfo = "${encode(config.username)}:${encode(password)}"
            val query = buildList {
                if (profile.name.isNotBlank()) add("title=${encode(profile.name.trim())}")
                if (profile.countryCode.isNotBlank()) add("cc=${encode(profile.countryCode.uppercase())}")
            }.joinToString("&")
            buildString {
                append(when (config.type) {
                    ProxyType.SOCKS5 -> "socks5://"
                    ProxyType.MASQUE -> "masque://"
                    else -> "https://"
                })
                if (config.type != ProxyType.SOCKS5 || config.username.isNotEmpty() || password.isNotEmpty()) append(userInfo).append('@')
                val host = config.host.trim().removeSurrounding("[", "]")
                append(if (':' in host) "[$host]" else host)
                if (config.port != config.type.defaultPort) append(':').append(config.port)
                if (query.isNotEmpty()) append('?').append(query)
            }
        }

    fun exportJson(store: ConfigStore, includePasswords: Boolean, includePrivateKeys: Boolean = false): String = JSONObject().apply {
        put("schema", SCHEMA_ID)
        put("version", SCHEMA_VERSION)
        put("passwordsIncluded", includePasswords)
        put("privateKeysIncluded", includePrivateKeys)
        put("activeProfileId", store.activeProfileId())
        put("diagnosticLogLimitMb", store.diagnosticLogLimitMb())
        val global = store.globalConnectionSettings()
        put("android", JSONObject().apply {
            put("version", 1)
            put("alwaysOnProfileId", store.alwaysOnProfileId())
            put("tls", JSONObject().apply {
                put("fingerprint", if (global.tlsProfile == TlsProfile.DEFAULT) "default" else global.tlsProfile.name)
                put("customJa3", global.customJa3.trim())
            })
            put("ssh", JSONObject().apply {
                put("fingerprint", global.sshProfile.name)
                put("keepaliveSeconds", global.sshKeepaliveSeconds)
                put("maxChannels", global.sshMaxChannels)
                put("rotationMinutes", global.sshRotationMinutes)
                put("rotationMb", global.sshRotationMb)
            })
            put("routing", androidRouting(global.routeAllApps, global.selectedPackages))
        })
        put("ssh", JSONObject().put("authMode", global.sshAuthMode.name))
        put("failover", JSONObject().apply {
            put("mode", global.failoverMode.name)
            put("profileIds", JSONArray(global.failoverProfileIds))
        })
        put("routing", JSONObject().apply {
            put("bypassLocalNetworks", global.bypassLocalNetworks)
        })
        store.subscriptionState()?.settings?.let { put("subscription", it.toJson(includePasswords)) }
        put("profiles", JSONArray().apply {
            store.profiles().forEach { profile -> put(encodeProfile(profile, includePasswords, includePrivateKeys)) }
        })
    }.toString(2)

    fun importJson(text: String, acceptSubscription: Boolean = true): PortableConfiguration {
        val root = boundedJsonObject(text)
        requireUi(isSupportedSchema(root.optString("schema"))) { UiException(R.string.error_config_invalid) }
        val version = root.optInt("version", 0)
        requireUi(version in 1..SCHEMA_VERSION) { UiException(R.string.error_config_version, version) }
        val array = root.optJSONArray("profiles") ?: throw UiException(R.string.error_config_no_profiles)
        requireUi(array.length() <= MAX_IMPORTED_PROFILES) { UiException(R.string.error_config_too_many, MAX_IMPORTED_PROFILES) }
        if (version >= 7) requireUi((0 until array.length()).all { index ->
            array.optJSONObject(index)?.optString("id")?.let { it.isNotBlank() && it.length <= 256 } == true
        }) { UiException(R.string.error_config_stable_ids) }
        // Omitted legacy types retain HTTPS; an explicit unsupported transport
        // must never be silently converted or lost among otherwise valid profiles.
        requireUi((0 until array.length()).all { index ->
            val type = array.optJSONObject(index)?.optJSONObject("proxy")?.optString("type").orEmpty()
            type.isBlank() || ProxyType.entries.any { it.name == type }
        }) { UiException(R.string.error_config_proxy_type) }
        val decoded = (0 until array.length()).map { index ->
            operationResult { decodeProfile(array.getJSONObject(index), index) }
        }
        val decodedProfiles = decoded.mapNotNull(Result<ProxyProfile>::getOrNull)
        requireUi(decodedProfiles.isNotEmpty()) { UiException(R.string.error_config_no_usable) }
        requireUi(decodedProfiles.map(ProxyProfile::id).distinct().size == decodedProfiles.size) {
            UiException(R.string.error_config_duplicate_ids)
        }
        val legacyIpv6 = root.optJSONObject("routing")?.optBoolean("allowIpv6", false) ?: false
        val profiles = if (version in 2..5) decodedProfiles.map {
            it.copy(config = it.config.copy(allowIpv6 = legacyIpv6))
        } else decodedProfiles
        val android = root.androidSection()
        val tls = effectiveGroup(root, android, "tls", androidTlsFields)
        val ssh = effectiveGroup(root, android, "ssh", androidSshFields)
        val routing = effectiveGroup(root, android, "routing", androidRoutingFields)
        val failover = root.optJSONObject("failover") ?: JSONObject()
        val globalFields = listOf("tls" to tls, "ssh" to ssh, "routing" to routing, "failover" to failover)
            .flatMap { (group, values) -> values.keys().asSequence().map { "$group.$it" }.toList() }.toSet()
        return PortableConfiguration(
            globalSettingFields = globalFields + if (version in 2..3) setOf("ssh.fingerprint") else emptySet(),
            diagnosticLogLimitPresent = root.has("diagnosticLogLimitMb"),
            notice = ConfigImportNotices.inspect(root),
            subscriptionPresent = acceptSubscription && root.has("subscription"),
            subscription = if (!acceptSubscription || !root.has("subscription") || root.isNull("subscription")) null
                else operationResult { ConfigSubscription.fromJson(root.getJSONObject("subscription")) }
                    .getOrElse { throw UiException(R.string.subscription_invalid) },
            profiles = profiles,
            activeProfileId = root.optString("activeProfileId").ifBlank { null },
            alwaysOnProfileId = (android?.takeIf { it.has("alwaysOnProfileId") } ?: root).optString("alwaysOnProfileId").ifBlank { null },
            diagnosticLogLimitMb = root.optInt("diagnosticLogLimitMb", 3).coerceIn(1, 100),
            globalConnectionSettings = if (version >= 2 && (globalFields.isNotEmpty() || version < 4)) {
                decodeGlobalSettings(tls, ssh, routing, failover).let { global ->
                    if (version < 4) global.copy(sshProfile = profiles.first().config.sshProfile) else global
                }
            } else null,
            skippedProfiles = decoded.count(Result<ProxyProfile>::isFailure),
            knockHostPresent = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                if (item.optJSONObject("proxy")?.has("knockHost") == true || item.optJSONObject("browser")?.has("knockHost") == true)
                    item.optString("id").ifBlank { "import-$index" } else null
            }.toSet(),
            secretPresence = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").ifBlank { "import-$index" }
                val proxy = item.optJSONObject("proxy") ?: JSONObject()
                val jump = proxy.optJSONObject("jump")
                id to ProfileSecretPresence(
                    password = proxy.has("password"),
                    privateKey = proxy.has("privateKey"),
                    jumpPassword = jump?.has("password") == true,
                    jumpPrivateKey = jump?.has("privateKey") == true,
                )
            }.toMap(),
        )
    }

    private fun androidRouting(routeAllApps: Boolean, selectedPackages: Set<String>) = JSONObject()
        .put("routeAllApps", routeAllApps).put("selectedPackages", JSONArray(selectedPackages.sorted()))

    private fun effectiveGroup(legacy: JSONObject, android: JSONObject?, group: String, fields: Set<String>): JSONObject {
        val shared = legacy.optJSONObject(group) ?: JSONObject()
        val overrides = android?.optJSONObject(group) ?: return shared
        val result = JSONObject()
        shared.keys().forEach { result.put(it, shared.get(it)) }
        fields.filter(overrides::has).forEach { result.put(it, overrides.get(it)) }
        return result
    }

    private fun decodeGlobalSettings(tls: JSONObject, ssh: JSONObject, routing: JSONObject, failover: JSONObject): GlobalConnectionSettings {
        val fingerprint = tls.optString("fingerprint")
        val parsedTls = if (fingerprint == "default") TlsProfile.DEFAULT else enumValue(fingerprint, TlsProfile.DEFAULT)
        val packages = routing.optJSONArray("selectedPackages")?.let { array ->
            requireUi(array.length() <= MAX_IMPORTED_PACKAGES) { UiException(R.string.error_config_packages) }
            (0 until array.length()).mapNotNull { index ->
                array.optString(index).takeIf { it.length <= 256 }?.trim()
                    ?.takeIf { it.matches(Regex("[A-Za-z0-9_.]+")) }
            }.toSet()
        }.orEmpty()
        return GlobalConnectionSettings(
            tlsProfile = parsedTls.takeIf { it.available } ?: TlsProfile.DEFAULT,
            sshProfile = enumValue(ssh.optString("fingerprint"), SshProfile.DEFAULT),
            sshAuthMode = enumValue(ssh.optString("authMode"), SshAuthMode.AUTO),
            sshKeepaliveSeconds = ssh.optInt("keepaliveSeconds", 30).coerceIn(0, 3600),
            sshMaxChannels = ssh.optInt("maxChannels", 32).coerceIn(1, 256),
            sshRotationMinutes = ssh.optInt("rotationMinutes", 0).coerceIn(0, 1440),
            sshRotationMb = ssh.optInt("rotationMb", 0).coerceIn(0, 10240),
            failoverMode = enumValue(failover.optString("mode"), FailoverMode.DISABLED),
            failoverProfileIds = failover.optJSONArray("profileIds")?.let { array ->
                requireUi(array.length() <= MAX_IMPORTED_PROFILES) { UiException(R.string.error_config_failover_ids) }
                (0 until array.length()).mapNotNull {
                    array.optString(it).takeIf { id -> id.isNotBlank() && id.length <= 256 }
                }
            }.orEmpty(),
            customJa3 = tls.limitedString("customJa3", MAX_CUSTOM_JA3_LENGTH),
            selectedPackages = packages,
            routeAllApps = routing.optBoolean("routeAllApps", true),
            bypassLocalNetworks = routing.optBoolean("bypassLocalNetworks", true),
        )
    }

    internal fun encodeProfile(profile: ProxyProfile, includePasswords: Boolean, includePrivateKeys: Boolean) = JSONObject().apply {
        requireExportableSecrets(profile.config, includePasswords, includePrivateKeys)
        put("id", profile.id)
        put("name", profile.name.trim())
        put("color", profile.colorIndex)
        put("countryCode", profile.countryCode.uppercase())
        put("proxy", JSONObject().apply {
            put("type", profile.config.type.name)
            put("host", profile.config.host.trim())
            put("port", profile.config.port)
            put("username", profile.config.username)
            if (includePasswords) put("password", profile.config.password)
            if (includePrivateKeys) put("privateKey", profile.config.privateKey)
            put("allowInvalidProxyCertificate", profile.config.allowInvalidProxyCertificate)
            put("preferHttp3", profile.config.preferHttp3)
            if (profile.config.type == ProxyType.HTTPS) put("knockHost", profile.config.authProbeHost.trim())
            put("sshProfile", profile.config.sshProfile.name)
            if (profile.config.sshPayload.isNotEmpty()) put("sshPayload", profile.config.sshPayload)
            put("sshPayloadMode", profile.config.sshPayloadMode)
            if (profile.config.sshPayloadTargetHost.isNotBlank()) put("sshPayloadTargetHost", profile.config.sshPayloadTargetHost.trim())
            if (profile.config.sshPayloadTargetPort != 0) put("sshPayloadTargetPort", profile.config.sshPayloadTargetPort)
            put("trustedHostKey", profile.config.trustedHostKey)
            put("acceptAnyHostKey", profile.config.acceptAnyHostKey)
            if (profile.config.type.hasJump) put("jump", JSONObject().apply {
                put("host", profile.config.jumpHost)
                put("port", profile.config.jumpPort)
                put("sameAuthentication", profile.config.sameJumpAuthentication)
                if (!profile.config.sameJumpAuthentication) {
                    put("username", profile.config.jumpUsername)
                    if (includePasswords) put("password", profile.config.jumpPassword)
                    if (includePrivateKeys) put("privateKey", profile.config.jumpPrivateKey)
                }
                put("trustedHostKey", profile.config.jumpTrustedHostKey)
                put("acceptAnyHostKey", profile.config.jumpAcceptAnyHostKey)
                put("allowInvalidProxyCertificate", profile.config.jumpAllowInvalidProxyCertificate)
            })
        })
        put("tls", JSONObject().apply {
            put("fingerprint", profile.config.profile.name)
            put("customJa3", profile.config.customJa3.trim())
        })
        put("dns", JSONObject().apply {
            put("provider", profile.config.dnsProvider.name)
            put("customDohUrl", profile.config.customDohUrl.trim())
        })
        put("android", JSONObject().put("version", 1)
            .put("routing", androidRouting(profile.config.routeAllApps, profile.config.selectedPackages)))
        put("routing", JSONObject().apply {
            put("allowIpv6", profile.config.allowIpv6)
            put("bypassLocalNetworks", profile.config.bypassLocalNetworks)
        })
    }

    private fun decodeProfile(item: JSONObject, index: Int): ProxyProfile {
        val proxy = item.optJSONObject("proxy") ?: JSONObject()
        val tls = item.optJSONObject("tls") ?: JSONObject()
        val dns = item.optJSONObject("dns") ?: JSONObject()
        val routing = effectiveGroup(item, item.androidSection(), "routing", androidRoutingFields)
        val host = proxy.limitedString("host", 253).trim()
        requireUi(net.megaproxy487.model.validProxyHost(host))
        val type = enumValue(proxy.optString("type"), ProxyType.HTTPS)
        val browser = item.optJSONObject("browser")
        val probeOptions = if (proxy.has("knockHost")) proxy else browser
        val authProbeHost = if (type == ProxyType.HTTPS && probeOptions?.has("knockHost") == true) {
            requireUi(probeOptions.opt("knockHost") is String) { UiException(R.string.validation_auth_probe_host) }
            probeOptions.limitedString("knockHost", 253).trim().also {
                requireUi(validAuthProbeHost(it)) { UiException(R.string.validation_auth_probe_host) }
            }
        } else ""
        val jump = proxy.optJSONObject("jump")
        val packages = routing.optJSONArray("selectedPackages")?.let { array ->
            requireUi(array.length() <= MAX_IMPORTED_PACKAGES) { UiException(R.string.error_profile_packages) }
            (0 until array.length()).mapNotNull { packageIndex ->
                array.optString(packageIndex).takeIf { it.length <= 256 }?.trim()
                    ?.takeIf { it.matches(Regex("[A-Za-z0-9_.]+")) }
            }.toSet()
        }.orEmpty()
        return ProxyProfile(
            id = item.limitedString("id", 256).ifBlank { "import-$index" },
            name = item.limitedString("name", 256).trim(),
            colorIndex = item.optInt("color", index),
            countryCode = item.limitedString("countryCode", 2).uppercase()
                .takeIf { it.matches(Regex("[A-Z]{2}")) }.orEmpty(),
            config = ProxyConfig(
                type = type,
                host = host,
                port = proxy.optInt("port", type.defaultPort).takeIf { it in 1..65535 } ?: type.defaultPort,
                username = proxy.limitedString("username", 4_096),
                password = proxy.limitedString("password", 16_384),
                privateKey = proxy.limitedString("privateKey", 64 * 1024),
                sshProfile = enumValue(proxy.optString("sshProfile"), SshProfile.DEFAULT),
                sshPayload = proxy.limitedString("sshPayload", 16 * 1024),
                sshPayloadMode = proxy.optString("sshPayloadMode", "HTTP").takeIf { it == "HTTP" || it == "DIRECT" || it == "WEBSOCKET" } ?: "HTTP",
                sshPayloadTargetHost = proxy.limitedString("sshPayloadTargetHost", 253),
                sshPayloadTargetPort = proxy.optInt("sshPayloadTargetPort", 0).takeIf { it in 0..65535 } ?: 0,
                trustedHostKey = proxy.limitedString("trustedHostKey", 256),
                acceptAnyHostKey = proxy.optBoolean("acceptAnyHostKey", false),
                jumpHost = jump?.limitedString("host", 253).orEmpty(),
                jumpPort = jump?.optInt("port", type.defaultPort) ?: type.defaultPort,
                sameJumpAuthentication = jump?.optBoolean("sameAuthentication", true) ?: true,
                jumpUsername = jump?.limitedString("username", 4_096).orEmpty(),
                jumpPassword = jump?.limitedString("password", 16_384).orEmpty(),
                jumpPrivateKey = jump?.limitedString("privateKey", 64 * 1024).orEmpty(),
                jumpTrustedHostKey = jump?.limitedString("trustedHostKey", 256).orEmpty(),
                jumpAllowInvalidProxyCertificate = jump?.optBoolean("allowInvalidProxyCertificate", false) ?: false,
                jumpAcceptAnyHostKey = jump?.optBoolean("acceptAnyHostKey", false) ?: false,
                allowInvalidProxyCertificate = proxy.optBoolean("allowInvalidProxyCertificate", false),
                preferHttp3 = proxy.optBoolean("preferHttp3", false),
                authProbeHost = authProbeHost,
                profile = enumValue(tls.optString("fingerprint"), TlsProfile.DEFAULT),
                customJa3 = tls.limitedString("customJa3", MAX_CUSTOM_JA3_LENGTH),
                dnsProvider = enumValue(dns.optString("provider"), DnsProvider.CLOUDFLARE),
                customDohUrl = dns.limitedString("customDohUrl", 2_048),
                selectedPackages = packages,
                allowIpv6 = routing.optBoolean("allowIpv6", false),
                routeAllApps = routing.optBoolean("routeAllApps", false),
                bypassLocalNetworks = routing.optBoolean("bypassLocalNetworks", true),
            ),
        )
    }

    private fun JSONObject.limitedString(name: String, maxLength: Int): String = optString(name).also {
        requireUi(it.length <= maxLength) { UiException(R.string.error_field_long, name) }
    }

    private inline fun <reified T : Enum<T>> enumValue(value: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == value } ?: default

    private const val MAX_CUSTOM_JA3_LENGTH = 8 * 1024

    private fun requireExportableSecrets(config: ProxyConfig, passwords: Boolean, privateKeys: Boolean) {
        requireUi(!config.storageUnavailable) { UiException(R.string.error_config_storage) }
        requireUi(config.unreadableSecrets.keys.none {
            (passwords && it in setOf("password", "jumpPassword")) ||
                (privateKeys && it in setOf("privateKey", "jumpPrivateKey"))
        }) { UiException(R.string.error_credentials_unavailable) }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
        .replace("+", "%20")
}
