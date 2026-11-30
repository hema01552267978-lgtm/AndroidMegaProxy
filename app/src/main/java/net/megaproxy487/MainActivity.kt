package net.megaproxy487

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import net.megaproxy487.vpn.ConnectionSession
import net.megaproxy487.vpn.connectionDuration
import androidx.lifecycle.lifecycleScope
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import net.megaproxy487.data.ConfigWrites
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import net.megaproxy487.uiStringResource as stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import net.megaproxy487.vpn.ConnectionStatsReader
import net.megaproxy487.vpn.NativeConnectionStats
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.megaproxy487.data.operationResult
import net.megaproxy487.data.ConfigStore
import net.megaproxy487.data.ConfigIoDispatcher
import net.megaproxy487.vpn.ProxyVpnService
import net.megaproxy487.vpn.SshHostKeyPromptState
import net.megaproxy487.vpn.VpnConnectionState
import net.megaproxy487.vpn.VpnRuntimeState
import net.megaproxy487.vpn.VpnTransportProtocol
import net.megaproxy487.vpn.readAlwaysOnVpnStatus
import net.megaproxy487.vpn.AlwaysOnVpnStatus
import net.megaproxy487.vpn.hasOtherProvider
import net.megaproxy487.vpn.openAndroidVpnSettings
import net.megaproxy487.model.ProfileColors
import net.megaproxy487.model.ProxyType
import net.megaproxy487.model.ProxyProfile
import net.megaproxy487.ui.theme.MegaProxyTheme

class MainActivity : LocalizedActivity() {
    private var updateRequest by mutableStateOf(0)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        BatteryOptimizationReminder.maybeRequest(this)
        if (intent?.action == OPEN_UPDATES_ACTION) updateRequest++
        setContent {
            KeyboardAwareLayout {
                MegaProxyTheme {
                    MegaProxyNavHost(this, updateRequest = updateRequest)
                    UpdateAvailableDialog(this, updateRequest) { updateRequest++ }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == OPEN_UPDATES_ACTION) updateRequest++
    }

    override fun onResume() {
        super.onResume()
        ProxyVpnService.refreshStatus(this)
        lifecycleScope.launch {
            val status = withContext(net.megaproxy487.data.ConfigIoDispatcher) { readAlwaysOnVpnStatus(this@MainActivity) }
            val profileId = withContext(ConfigIoDispatcher) {
                val store = ConfigStore(this@MainActivity)
                if (status.enabled && !ProxyVpnService.isRunning && !store.isFailoverActive()) store.alwaysOnProfileId() else store.connectionProfileId()
            }
            VpnRuntimeState.updateSystem(status.enabled, status.lockdown, profileId)
        }
    }

    companion object {
        const val ACTION_REVIEW_SSH_HOST_KEY = "net.megaproxy487.REVIEW_SSH_HOST_KEY"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_HOP = "hop"
        const val EXTRA_ALGORITHM = "algorithm"
        const val EXTRA_FINGERPRINT = "fingerprint"
        const val EXTRA_CHANGED = "changed"
        const val EXTRA_TEST_ONLY = "test_only"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_PREVIOUS_FINGERPRINT = "previous_fingerprint"
    }
}

@Composable
internal fun ProfileTypeBadge(type: ProxyType, foreground: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = Color.Transparent,
        contentColor = foreground,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, foreground.copy(alpha = 0.5f)),
    ) {
        Text(
            stringResource(type.titleRes),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}

/** Keep the type readable while a long name fades beneath its trailing badge. */
@Composable
private fun ProfileSelectorLabel(
    name: String,
    type: ProxyType,
    foreground: Color,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    var badgeWidth by remember { mutableStateOf(0) }
    var availableWidth by remember { mutableStateOf(Int.MAX_VALUE) }
    val density = LocalDensity.current
    Box(modifier.onSizeChanged { availableWidth = it.width }) {
        val stacked = availableWidth < with(density) { (220.dp * fontScale).toPx() }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, color = foreground, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProfileTypeBadge(type, foreground)
            }
        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                Text(
                    name,
                    color = foreground,
                    style = style,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.fillMaxWidth()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            // Mask only the name layer: the badge and its border stay crisp.
                            val end = (size.width - badgeWidth - 6.dp.toPx()).coerceAtLeast(0f)
                            val start = (end - 24.dp.toPx()).coerceAtLeast(0f)
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(Color.Black, Color.Transparent),
                                    startX = start,
                                    endX = end.coerceAtLeast(start + 1f),
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                )
                ProfileTypeBadge(
                    type,
                    foreground,
                    Modifier.align(Alignment.CenterEnd).onSizeChanged { badgeWidth = it.width },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainScreen(
    activity: Activity,
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onEditProfile: (String) -> Unit,
    onOpenSplitTunnel: () -> Unit,
    readConnectionStats: () -> NativeConnectionStats? = ConnectionStatsReader::snapshot,
    onOpenVisibility: () -> Unit = {},
) {
    val connection by VpnRuntimeState.connection
    val runtimeAlwaysOn by VpnRuntimeState.alwaysOn
    val runtimeLockdown by VpnRuntimeState.lockdown
    val runtimeProfileId by VpnRuntimeState.connectionProfileId
    val networkWarning by VpnRuntimeState.networkWarning
    val http3Fallback by VpnRuntimeState.http3Fallback
    val transportProtocol by VpnRuntimeState.transportProtocol
    val store = remember { ConfigStore(activity) }
    val writeStatus by ConfigWrites.status.collectAsState()
    val subscriptionRevision by ConfigSubscriptions.revision.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    var actionsMenuExpanded by remember { mutableStateOf(false) }
    var profileMenuExpanded by remember { mutableStateOf(false) }
    var profiles by remember { mutableStateOf(emptyList<net.megaproxy487.model.ProxyProfile>()) }
    var activeProfileId by remember { mutableStateOf("") }
    var connectionProfileId by remember { mutableStateOf("") }
    var connectionStats by remember { mutableStateOf<DisplayedConnectionStats?>(null) }
    var systemVpnStatus by remember { mutableStateOf(net.megaproxy487.vpn.AlwaysOnVpnStatus(ProxyVpnService.isAlwaysOnMode, ProxyVpnService.isLockdownMode, null)) }
    var showCrashReport by remember { mutableStateOf(CrashHandler.hasPendingReport()) }
    var showAlwaysOnConflict by remember { mutableStateOf(false) }
    var pendingReconnect by remember { mutableStateOf(false) }
    var globalSettings by remember { mutableStateOf(net.megaproxy487.model.GlobalConnectionSettings()) }
    val alwaysOn = runtimeAlwaysOn || systemVpnStatus.enabled
    val lockdown = runtimeLockdown || systemVpnStatus.lockdown
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    val refreshed = withContext(ConfigIoDispatcher) { operationResult {
                        val status = readAlwaysOnVpnStatus(activity)
                        RefreshedMainConfig(                            status = status,                            profiles = store.sortedProfiles(),                            activeProfileId = store.activeProfileId(),
                            connectionProfileId = if (status.enabled && !ProxyVpnService.isRunning && !store.isFailoverActive()) store.alwaysOnProfileId() else store.connectionProfileId(),
                            pendingReconnect = store.hasPendingReconnect(),
                            globalSettings = store.globalConnectionSettings(),
                        )
                    } }.getOrElse {
                        error = activity.uiText(R.string.error_config_storage)
                        return@launch
                    }
                    systemVpnStatus = refreshed.status
                    profiles = refreshed.profiles
                    activeProfileId = refreshed.activeProfileId
                    connectionProfileId = refreshed.connectionProfileId
                    pendingReconnect = refreshed.pendingReconnect
                    globalSettings = refreshed.globalSettings
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(connection, writeStatus, subscriptionRevision) {
        // Render persisted configuration even while an ordered write is pending.
        // The write-status key triggers another refresh when that queue advances.
        val saved = withContext(ConfigIoDispatcher) { operationResult {
            RefreshedMainConfig(systemVpnStatus, store.sortedProfiles(), store.activeProfileId(),
                store.connectionProfileId(), store.hasPendingReconnect(), store.globalConnectionSettings())
        } }.getOrElse {
            error = activity.uiText(R.string.error_config_storage)
            return@LaunchedEffect
        }
        profiles = saved.profiles
        activeProfileId = saved.activeProfileId
        connectionProfileId = saved.connectionProfileId
        globalSettings = saved.globalSettings
        pendingReconnect = saved.pendingReconnect
    }
    LaunchedEffect(lifecycleOwner, connection) {
        if (connection != VpnConnectionState.CONNECTED) {
            connectionStats = null
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var previous: NativeConnectionStats? = null
            var previousAt = 0L
            var smoothedDownload = 0.0
            var smoothedUpload = 0.0
            while (true) {
                // JNI calls and JSON decoding are small but not frame work. Some
                // vendor devices expose their cost as visible input latency, so sample
                // away from the main dispatcher.
                val snapshot = withContext(Dispatchers.Default) {
                    readConnectionStats()
                }
                val sampledAt = android.os.SystemClock.elapsedRealtime()
                if (snapshot != null) {
                    previous?.let { old ->
                        val download = sampledTrafficRate(snapshot.downloadBytes, old.downloadBytes, sampledAt - previousAt)
                        val upload = sampledTrafficRate(snapshot.uploadBytes, old.uploadBytes, sampledAt - previousAt)
                        val alpha = 0.35
                        smoothedDownload = if (smoothedDownload == 0.0) download else alpha * download + (1 - alpha) * smoothedDownload
                        smoothedUpload = if (smoothedUpload == 0.0) upload else alpha * upload + (1 - alpha) * smoothedUpload
                    }
                    previous = snapshot
                    previousAt = sampledAt
                    connectionStats = DisplayedConnectionStats(snapshot, smoothedDownload, smoothedUpload)
                }
                delay(1_000)
            }
        }
    }
    val vpnPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        scope.launch {
            val status = withContext(net.megaproxy487.data.ConfigIoDispatcher) { readAlwaysOnVpnStatus(activity) }
            systemVpnStatus = status
            if (VpnService.prepare(activity) == null) {
                if (!status.enabled) ProxyVpnService.start(activity) else error = null
            } else if (status.hasOtherProvider) {
                error = null
                showAlwaysOnConflict = true
            } else error = activity.uiText(R.string.vpn_permission_denied)
        }
    }
    val requestVpnAccess = {
        scope.launch {
            val status = withContext(net.megaproxy487.data.ConfigIoDispatcher) { readAlwaysOnVpnStatus(activity) }
            systemVpnStatus = status
            if (status.hasOtherProvider) {
                error = null
                showAlwaysOnConflict = true
            } else if (!status.enabled) {
                val intent = VpnService.prepare(activity)
                if (intent == null) ProxyVpnService.start(activity) else vpnPermission.launch(intent)
            }
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestVpnAccess()
    }
    fun continueConnection() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                activity, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else requestVpnAccess()
    }
    val promptForKeys = sshConnectionPrompt(store) {
        error = activity.uiText(R.string.ssh_unlock_profile_changed)
    }
    fun withUnlockedKeys(profile: net.megaproxy487.model.ProxyProfile, connect: () -> Unit) {
        promptForKeys(profile.copy(config = globalSettings.applyTo(profile.config)), connect)
    }

    Scaffold(
        topBar = {},
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val profileMenuMaxHeight = (maxHeight - 64.dp).coerceAtLeast(240.dp)
            val screenWidth = maxWidth
            val compactLayout = screenWidth < 360.dp
            Box(Modifier.fillMaxSize()) {
                Image(
                    painter = painterResource(id = R.drawable.elmalo3n_background),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.78f },
                )
                Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight().verticalScroll(rememberScrollState())
                    .background(Brush.radialGradient(colors = listOf(Color(0x88745A22), Color(0x990B0904), Color(0xCC020201)), radius = 1100f))
                    .padding(horizontal = if (compactLayout) 10.dp else 16.dp, vertical = 7.dp)
                    .padding(vertical = if (compactLayout) 7.dp else 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compactLayout) 7.dp else 9.dp),
            ) {
            NeonBrandHeader(onDiagnostics = onOpenDiagnostics, onVisibility = onOpenVisibility, onSettings = onOpenSettings, diagnosticsEnabled = connection != VpnConnectionState.CONNECTING, compact = screenWidth < 360.dp)
            SaveStatusBanner()
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
            }
            val connected = connection == VpnConnectionState.CONNECTED
            val statusLabel = when (connection) {
                VpnConnectionState.CONNECTED -> activity.uiText(R.string.status_connected)
                VpnConnectionState.CONNECTING -> activity.uiText(R.string.status_connecting)
                VpnConnectionState.DISCONNECTED -> activity.uiText(R.string.status_disconnected)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NeonInfoCard(
                    title = stringResource(R.string.dashboard_connection_status),
                    value = statusLabel,
                    icon = if (connected) "✓" else "⛓",
                    accent = if (connected) Color(0xFF00E676) else Color(0xFFE5B84B),
                    modifier = Modifier.weight(1f),
                )
                NeonInfoCard(
                    title = stringResource(R.string.dashboard_connection_speed),
                    value = connectionStats?.let {
                        String.format(java.util.Locale.US, "%.2f Mbps",
                            (it.downloadBytesPerSecond + it.uploadBytesPerSecond) * 8.0 / 1_000_000.0)
                    } ?: "0.00 Mbps",
                    icon = "⚡",
                    accent = Color(0xFFFFD36A),
                    modifier = Modifier.weight(1f),
                )
            }
            if (alwaysOn) {
                Text(
                    if (lockdown) activity.uiText(R.string.always_on_lockdown) else activity.uiText(R.string.always_on_badge),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFFE6A3),
                )
            }
            if (connected && transportProtocol != VpnTransportProtocol.UNKNOWN) {
                val transportLabel = when (transportProtocol) {
                    VpnTransportProtocol.SOCKS5 -> stringResource(R.string.option_proxytype_socks5)
                    VpnTransportProtocol.HTTP_1_1 -> stringResource(R.string.transport_http_1_1)
                    VpnTransportProtocol.HTTP_3 -> stringResource(R.string.transport_http_3)
                    VpnTransportProtocol.HTTP_2 -> stringResource(R.string.transport_http_2)
                    VpnTransportProtocol.SSH_MULTIPLEXED -> stringResource(R.string.transport_ssh_multiplexed)
                    VpnTransportProtocol.UNKNOWN -> ""
                }
                Text(transportLabel, style = MaterialTheme.typography.bodySmall, color = Color(0xFFE9C978))
            }
            if (http3Fallback) {
                Text(stringResource(R.string.http3_fallback_warning), color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(vertical = 8.dp))
            }
            networkWarning?.let {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer), modifier = Modifier.fillMaxWidth()) {
                    Text(it, color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.padding(14.dp))
                }
                Spacer(Modifier.height(12.dp))
            }
            if (profiles.isEmpty()) {
                Text(error ?: stringResource(R.string.loading_configuration))
                if (connection != VpnConnectionState.DISCONNECTED) {
                    Button(onClick = {
                        if (!alwaysOn) ProxyVpnService.stop(activity)
                    }, enabled = !alwaysOn, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.disconnect))
                    }
                }
                return@Column
            }
            val displayedProfileId = if (alwaysOn) runtimeProfileId.ifEmpty { connectionProfileId } else activeProfileId
            val activeProfile = profiles.firstOrNull { it.id == displayedProfileId } ?: profiles.first()
            val actualProfile = profiles.firstOrNull { it.id == runtimeProfileId }
            val activeProfileError = globalSettings.applyTo(activeProfile.config).profileValidationError()?.let { activity.uiText(it) }
            // Keep the active-profile selector inside the refined black-and-gold visual system.
            val profileColor = Color(0xFF100D06)
            val onProfileColor = Color.White
            Box(Modifier.fillMaxWidth()) {
                Card(
                    Modifier.fillMaxWidth().clickable { profileMenuExpanded = true },
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.5.dp, Color(0xFFFFC857)),
                    elevation = CardDefaults.cardElevation(defaultElevation = 9.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = profileColor,
                        contentColor = onProfileColor,
                        disabledContainerColor = profileColor,
                        disabledContentColor = onProfileColor,
                    ),
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text(stringResource(R.string.profile), style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (activeProfile.flagEmoji.isNotEmpty()) {
                            Surface(
                                color = Color.White,
                                contentColor = Color.Black,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, Color.Black.copy(alpha = 0.45f)),
                            ) {
                                Text(activeProfile.flagEmoji, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                            }
                        }
                        ProfileSelectorLabel(
                            activeProfile.localizedName(activity),
                            activeProfile.config.type,
                            onProfileColor,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.select_profile), tint = onProfileColor)
                    }
                    if (actualProfile != null && actualProfile.id != activeProfile.id && connection != VpnConnectionState.DISCONNECTED) {
                        Text(stringResource(R.string.connected_through, actualProfile.localizedNameWithFlag(activity)), style = MaterialTheme.typography.bodySmall)
                    }
                        DropdownMenu(
                            profileMenuExpanded,
                            { profileMenuExpanded = false },
                            modifier = Modifier.widthIn(min = 280.dp).heightIn(max = profileMenuMaxHeight),
                        ) {
                            profiles.forEach { profile ->
                                DropdownMenuItem(
                                    text = {
                                        ProfileSelectorLabel(
                                            profile.localizedNameWithFlag(activity),
                                            profile.config.type,                                            MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.fillMaxWidth(),                                        )
                                    },                                    onClick = {
                                        val useAsAlwaysOn = alwaysOn
                                        if (useAsAlwaysOn || connection != VpnConnectionState.DISCONNECTED) {
                                            withUnlockedKeys(profile) {
                                                if (useAsAlwaysOn) connectionProfileId = profile.id else activeProfileId = profile.id
                                                ProxyVpnService.switchProfile(activity, profile.id, useAsAlwaysOn)
                                            }
                                        } else {
                                            activeProfileId = profile.id
                                            ConfigWrites.submit("active-profile") { store.setActiveProfile(profile.id) }
                                        }
                                        profileMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
            }
            var connectionTypeExpanded by remember(activeProfile.id) { mutableStateOf(false) }
            var inlinePort by remember(activeProfile.id) { mutableStateOf(activeProfile.config.port.toString()) }
            fun updateInlineConfig(updated: net.megaproxy487.model.ProxyConfig) {
                if (updated == activeProfile.config) return
                profiles = profiles.map { if (it.id == activeProfile.id) it.copy(config = updated) else it }
                ConfigWrites.submit("profile:${activeProfile.id}") {
                    store.saveProfile(activeProfile.copy(config = updated))
                    if (ProxyVpnService.isRunning && activeProfile.id == store.connectionProfileId()) {
                        store.markPendingReconnect()
                    }
                }
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xF20A0804)),
                border = BorderStroke(1.5.dp, Color(0xFFE5B84B)),
                elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text("إعدادات الاتصال", color = Color(0xFFFFD978), style = MaterialTheme.typography.titleMedium)
                    Box {
                        GoldConfigField(
                            value = activeProfile.config.type.title,
                            label = "نوع الاتصال",
                            modifier = Modifier.fillMaxWidth().clickable { connectionTypeExpanded = true },
                            readOnly = true,
                        )
                        DropdownMenu(
                            expanded = connectionTypeExpanded,
                            onDismissRequest = { connectionTypeExpanded = false },
                        ) {
                            listOf(ProxyType.SSH, ProxyType.HTTPS, ProxyType.SOCKS5).forEach { type ->
                                DropdownMenuItem(
                                    text = { Text(type.title) },
                                    onClick = {
                                        updateInlineConfig(activeProfile.config.copy(type = type, port = type.defaultPort))
                                        inlinePort = type.defaultPort.toString()
                                        connectionTypeExpanded = false
                                    },
                                )
                            }
                        }
                    }
                    GoldConfigField(
                        value = activeProfile.config.host,
                        label = "Host / IP",
                        modifier = Modifier.fillMaxWidth(),
                        onValueChange = { updateInlineConfig(activeProfile.config.copy(host = it)) },
                    )
                    GoldConfigField(
                        value = inlinePort,
                        label = "المنفذ",
                        modifier = Modifier.fillMaxWidth(),
                        onValueChange = { value ->
                            if (value.length <= 5 && value.all(Char::isDigit)) {
                                inlinePort = value
                                value.toIntOrNull()?.takeIf { it in 1..65535 }?.let {
                                    updateInlineConfig(activeProfile.config.copy(port = it))
                                }
                            }
                        },
                    )
                    GoldConfigField(
                        value = activeProfile.config.username,
                        label = "اسم المستخدم",
                        modifier = Modifier.fillMaxWidth(),
                        onValueChange = { updateInlineConfig(activeProfile.config.copy(username = it)) },
                    )
                    GoldConfigField(
                        value = activeProfile.config.password,
                        label = "كلمة المرور",
                        modifier = Modifier.fillMaxWidth(),
                        password = true,
                        onValueChange = { updateInlineConfig(activeProfile.config.copy(password = it)) },
                    )
                    if (activeProfile.config.type.isSsh) {
                        GoldConfigField(
                            value = activeProfile.config.sshPayload,
                            label = "Payload (اختياري)",
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3,
                            onValueChange = { value ->
                                if (value.length <= 16 * 1024) updateInlineConfig(activeProfile.config.copy(sshPayload = value))
                            },
                        )
                        Text(
                            "ملاحظة: SSH WS يحتاج دعم WebSocket Upgrade فعليًا؛ اختيار SSH هنا لا يفعّله تلقائيًا.",
                            color = Color(0xFFE7D7B1),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(
                        onClick = {
                            ConfigWrites.submit("profile:${activeProfile.id}") {
                                store.saveProfile(activeProfile.copy(config = activeProfile.config.copy(
                                    port = inlinePort.toIntOrNull()?.takeIf { it in 1..65535 } ?: activeProfile.config.port
                                )))
                            }
                        },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("حفظ الكونفيج", color = Color(0xFFFFD36A))
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().clickable(
                    role = androidx.compose.ui.semantics.Role.Button, onClick = onOpenSplitTunnel,
                ).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val secondary = MaterialTheme.colorScheme.onSurfaceVariant
                Icon(Icons.AutoMirrored.Outlined.AltRoute, contentDescription = null, tint = secondary)
                AdaptiveLabelRow(
                    modifier = Modifier.weight(1f), minimumInlineWidth = 220.dp,
                    label = { Text(stringResource(R.string.vpn_apps), it, style = MaterialTheme.typography.titleSmall) },
                    trailing = {
                        Text(
                            if (globalSettings.routeAllApps) stringResource(R.string.vpn_apps_all)
                            else stringResource(R.string.vpn_apps_selected, globalSettings.selectedPackages.size),
                            style = MaterialTheme.typography.bodyMedium, color = secondary,
                        )
                    },
                )
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = secondary)
            }
            if (connection == VpnConnectionState.DISCONNECTED && activeProfileError != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AdaptiveLabelRow(
                        modifier = Modifier.padding(14.dp),
                        label = { Text(activeProfileError, modifier = it, color = MaterialTheme.colorScheme.onErrorContainer) },
                        trailing = {
                            TextButton(shape = RoundedCornerShape(12.dp), onClick = { onEditProfile(activeProfile.id) }) { Text(stringResource(R.string.configure)) }
                        },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                Text("❯❯", color = Color(0xFFE5B84B), style = MaterialTheme.typography.headlineLarge)
                Button(
                    shape = androidx.compose.foundation.shape.CircleShape,
                    onClick = {
                        if (alwaysOn) {
                            scope.launch { systemVpnStatus = withContext(net.megaproxy487.data.ConfigIoDispatcher) { readAlwaysOnVpnStatus(activity) } }
                        } else if (connection != VpnConnectionState.DISCONNECTED) {
                            ProxyVpnService.stop(activity)
                        } else {
                            error = null
                            withUnlockedKeys(activeProfile) { continueConnection() }
                        }
                    },
                    enabled = connectionActionEnabled(connection, alwaysOn, writeStatus, activeProfileError == null),
                    modifier = Modifier.width((screenWidth * 0.39f).coerceIn(136.dp, 164.dp)).height((screenWidth * 0.39f).coerceIn(136.dp, 164.dp)),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFD9001B), contentColor = Color.White,
                        disabledContainerColor = Color(0xFF65121B), disabledContentColor = Color.LightGray,
                    ),
                    contentPadding = PaddingValues(0.dp),
                    border = BorderStroke(3.dp, Color(0xFFFFD36A)),
                    elevation = androidx.compose.material3.ButtonDefaults.buttonElevation(defaultElevation = 18.dp, pressedElevation = 3.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "🚀",
                            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 34.sp),
                        )
                        Text(
                            when (connection) {
                                VpnConnectionState.CONNECTED, VpnConnectionState.CONNECTING -> stringResource(R.string.disconnect)
                                VpnConnectionState.DISCONNECTED -> stringResource(R.string.dashboard_connect_now)
                            },
                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 22.sp),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(R.string.dashboard_secure_connection),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 13.sp),
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text("❮❮", color = Color(0xFFE5B84B), style = MaterialTheme.typography.headlineLarge)
            }
            val liveSession = VpnRuntimeState.session.value
            var elapsedSeconds by remember(liveSession) { mutableStateOf(
                liveSession?.let { connectionDuration(it.elapsedMillis(SystemClock.elapsedRealtime())).seconds } ?: 0
            ) }
            LaunchedEffect(liveSession) {
                if (liveSession == null) {
                    elapsedSeconds = 0
                } else {
                    while (true) {
                        elapsedSeconds = connectionDuration(
                            liveSession.elapsedMillis(SystemClock.elapsedRealtime())
                        ).seconds
                        delay(1_000)
                    }
                }
            }
            val usedBytes = (connectionStats?.native?.downloadBytes ?: 0L) +
                (connectionStats?.native?.uploadBytes ?: 0L)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xF0060606)),
                border = BorderStroke(1.5.dp, Color(0xFFE5B84B)),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = if (compactLayout) 9.dp else 12.dp, horizontal = if (compactLayout) 4.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(horizontal = 1.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("🗄️", style = MaterialTheme.typography.headlineMedium.copy(fontSize = if (compactLayout) 21.sp else 24.sp))
                        Text(stringResource(R.string.dashboard_used_data), color = Color.White,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = if (compactLayout) 10.sp else 12.sp),
                            textAlign = TextAlign.Center, maxLines = 2)
                        Text(String.format(java.util.Locale.US, "%.2f MB", usedBytes / 1048576.0),
                            color = Color(0xFFFFD36A), style = MaterialTheme.typography.titleMedium.copy(fontSize = if (compactLayout) 12.sp else 16.sp),
                            maxLines = 1)
                    }
                    Box(Modifier.width(1.dp).height(62.dp).background(Color(0x66D6A84B)))
                    Column(Modifier.weight(1f).padding(horizontal = 1.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("◷", color = Color(0xFFFFD36A), style = MaterialTheme.typography.headlineMedium.copy(fontSize = if (compactLayout) 21.sp else 24.sp))
                        Text(stringResource(R.string.dashboard_session_duration), color = Color.White,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = if (compactLayout) 10.sp else 12.sp),
                            textAlign = TextAlign.Center, maxLines = 2)
                        Text(String.format(java.util.Locale.US, "%02d:%02d:%02d",
                            elapsedSeconds / 3600, (elapsedSeconds / 60) % 60, elapsedSeconds % 60),
                            color = Color(0xFFFFD36A), style = MaterialTheme.typography.titleMedium.copy(fontSize = if (compactLayout) 12.sp else 16.sp),
                            maxLines = 1)
                    }
                    Box(Modifier.width(1.dp).height(62.dp).background(Color(0x66D6A84B)))
                    Column(Modifier.weight(1f).padding(horizontal = 1.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("🌐", style = MaterialTheme.typography.headlineMedium.copy(fontSize = if (compactLayout) 21.sp else 24.sp))
                        Text(stringResource(R.string.dashboard_current_server), color = Color.White,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = if (compactLayout) 10.sp else 12.sp),
                            textAlign = TextAlign.Center, maxLines = 2)
                        Text(if (connected) activeProfile.localizedName(activity) else stringResource(R.string.dashboard_not_connected),
                            color = Color(0xFFE8C36A), style = MaterialTheme.typography.titleSmall.copy(fontSize = if (compactLayout) 11.sp else 14.sp),
                            textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            NeonActionTile(
                "📋",
                stringResource(R.string.dashboard_diagnostic_log),
                stringResource(R.string.dashboard_diagnostics),
                Modifier.fillMaxWidth(),
                horizontal = true,
            ) { onOpenDiagnostics() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NeonActionTile("🌐", stringResource(R.string.dashboard_server_settings), stringResource(R.string.dashboard_choose_server), Modifier.weight(1f), horizontal = screenWidth >= 400.dp) { onEditProfile(activeProfile.id) }
                NeonActionTile("🛡️", stringResource(R.string.dashboard_ssh_settings), stringResource(R.string.dashboard_ssh_payload), Modifier.weight(1f), horizontal = screenWidth >= 400.dp) { onEditProfile(activeProfile.id) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NeonActionTile("⚡", stringResource(R.string.dashboard_payload_settings), stringResource(R.string.dashboard_custom_payload), Modifier.weight(1f), horizontal = screenWidth >= 400.dp) { onEditProfile(activeProfile.id) }
                NeonActionTile("🛠️", stringResource(R.string.dashboard_advanced_settings), stringResource(R.string.dashboard_dns_more), Modifier.weight(1f), horizontal = screenWidth >= 400.dp) { onOpenSettings() }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = if (screenWidth < 520.dp) 2 else 4,
            ) {
                NeonActionTile("📤", stringResource(R.string.dashboard_share), stringResource(R.string.dashboard_application), Modifier.weight(1f)) {
                    runCatching {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, "ELMALOO3N VPN")
                        }
                        activity.startActivity(Intent.createChooser(sendIntent, "مشاركة ELMALOO3N VPN"))
                    }.onFailure { error = activity.uiText(R.string.no_browser) }
                }
                NeonActionTile("⚙️", stringResource(R.string.dashboard_settings), stringResource(R.string.dashboard_application), Modifier.weight(1f)) { onOpenSettings() }
                NeonActionTile("⭐", stringResource(R.string.dashboard_rate), stringResource(R.string.dashboard_application), Modifier.weight(1f)) {
                    val marketUri = Uri.parse("market://details?id=${activity.packageName}")
                    val webUri = Uri.parse("https://play.google.com/store/apps/details?id=${activity.packageName}")
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, marketUri))
                    } catch (_: ActivityNotFoundException) {
                        try {
                            activity.startActivity(Intent(Intent.ACTION_VIEW, webUri))
                        } catch (_: ActivityNotFoundException) {
                            error = activity.uiText(R.string.no_browser)
                        } catch (_: SecurityException) {
                            error = activity.uiText(R.string.no_browser)
                        }
                    } catch (_: SecurityException) {
                        error = activity.uiText(R.string.no_browser)
                    }
                }
            }
            if (connected) {
                FilledTonalButton(shape = RoundedCornerShape(12.dp),
                    onClick = { withUnlockedKeys(actualProfile ?: activeProfile) { ProxyVpnService.reconnect(activity) } },
                    enabled = writeStatus.pending == 0 && !writeStatus.failed,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WrappingActions(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                        Text(stringResource(R.string.reconnect))
                        if (pendingReconnect) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    stringResource(R.string.apply_new_settings),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (alwaysOn) {
                Text(
                    activity.uiText(R.string.always_on_profile_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            connectionStats?.let { stats ->
                ConnectionStatsCard(stats, quic = transportProtocol == VpnTransportProtocol.HTTP_3)
            }
            Text(
                text = buildAnnotatedString {
                    append(stringResource(R.string.version_and_commit, BuildConfig.VERSION_NAME, BuildConfig.GIT_COMMIT_HASH))
                    append(" · ")
                    val url = "https://github.com/andre487/AndroidMegaProxy"
                    withLink(LinkAnnotation.Url(url,
                        styles = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary)),
                        linkInteractionListener = {
                            try {
                                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            } catch (_: ActivityNotFoundException) {
                                error = activity.uiText(R.string.no_browser)
                            } catch (_: SecurityException) {
                                error = activity.uiText(R.string.no_browser)
                            }
                        })) {
                        append(stringResource(R.string.update_github))
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(
                onClick = {
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/201552267978")))
                    } catch (_: ActivityNotFoundException) {
                        error = activity.uiText(R.string.no_browser)
                    } catch (_: SecurityException) {
                        error = activity.uiText(R.string.no_browser)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color(0xFF101010), contentColor = Color.White,
                ),
                border = BorderStroke(1.5.dp, Color(0xFFE5B84B)),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly) {
                    Text("🇵🇸", style = MaterialTheme.typography.headlineLarge)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("🟢  " + stringResource(R.string.dashboard_developer_contact), style = MaterialTheme.typography.titleMedium)
                        Text("01552267978", color = Color(0xFF00E52D),
                            style = MaterialTheme.typography.headlineSmall)
                    }
                    Text("🇵🇸", style = MaterialTheme.typography.headlineLarge)
                }
            }
            }
            }
        }
    }
    if (showCrashReport) {
        AlertDialog(
            onDismissRequest = {},            title = { DialogTitle(stringResource(R.string.unexpected_stop_title)) },
            text = { ScrollableDialogText(stringResource(R.string.crash_report_saved)) },
            confirmButton = {
                TextButton(shape = RoundedCornerShape(12.dp), onClick = {
                    scope.launch {
                        runCatching {
                            val intent = withContext(Dispatchers.IO) {
                                FeedbackEmail.createIntent(
                                    activity,
                                    connection,
                                    alwaysOn,
                                    lockdown,
                                    crashReport = true,
                                )
                            }
                            activity.startActivity(intent)
                            CrashHandler.markReportHandled()
                            showCrashReport = false
                        }.onFailure {
                            error = activity.uiText(R.string.could_not_open_email)
                        }
                    }
                }) { Text(stringResource(R.string.report)) }
            },
            dismissButton = {
                TextButton(shape = RoundedCornerShape(12.dp), onClick = {
                    CrashHandler.markReportHandled()
                    showCrashReport = false
                }) { Text(stringResource(R.string.close)) }
            },
        )
    }

    if (showAlwaysOnConflict) {
        AlertDialog(
            onDismissRequest = { showAlwaysOnConflict = false },
            title = { DialogTitle(stringResource(R.string.always_on_conflict_title)) },
            text = { ScrollableDialogText(activity.uiText(R.string.other_always_on_vpn)) },
            confirmButton = {
                TextButton(shape = RoundedCornerShape(12.dp), onClick = {
                    showAlwaysOnConflict = false
                    openAndroidVpnSettings(activity)
                }) { Text(stringResource(R.string.change_settings)) }
            },
            dismissButton = {
                TextButton(shape = RoundedCornerShape(12.dp), onClick = { showAlwaysOnConflict = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }


}


@Composable
private fun NeonBrandHeader(
    onDiagnostics: () -> Unit,
    onVisibility: () -> Unit,
    onSettings: () -> Unit,
    diagnosticsEnabled: Boolean,
    compact: Boolean = false,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Box {
                Surface(
                    Modifier.clickable { menuExpanded = true },
                    color = Color(0xFF100D06),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.5.dp, Color(0xFFE5B84B)),
                    shadowElevation = 8.dp,
                ) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.main_actions), tint = Color.White,
                        modifier = Modifier.padding(10.dp))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        modifier = Modifier.testTag("dashboard-menu-diagnostics"),
                        text = { Text(stringResource(R.string.diagnostics)) },
                        enabled = diagnosticsEnabled,
                        onClick = { menuExpanded = false; onDiagnostics() },
                    )
                    DropdownMenuItem(
                        modifier = Modifier.testTag("dashboard-menu-visibility"),
                        text = { Text(stringResource(R.string.visibility)) },
                        onClick = { menuExpanded = false; onVisibility() },
                    )
                    DropdownMenuItem(
                        modifier = Modifier.testTag("dashboard-menu-settings"),
                        text = { Text(stringResource(R.string.settings)) },
                        onClick = { menuExpanded = false; onSettings() },
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Surface(Modifier.clickable(onClick = onSettings), color = Color(0xFF100D06),
                shape = RoundedCornerShape(50), border = BorderStroke(1.5.dp, Color(0xFFE5B84B)),
                shadowElevation = 8.dp) {
                Text("⚙", color = Color.White, fontSize = 25.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
            }
        }
        Text("👑", color = Color(0xFFFFD36A), style = MaterialTheme.typography.headlineLarge.copy(fontSize = if (compact) 40.sp else 48.sp,
            shadow = androidx.compose.ui.graphics.Shadow(Color(0xFFD6A84B), blurRadius = 18f)))
        Text(
            "✹⃝𝑰🇵🇸⃝𝑬𝑳M𝑨𝑳oo3n✯",
            color = Color.White,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontSize = if (compact) 19.sp else 25.sp, letterSpacing = 0.2.sp,
                shadow = androidx.compose.ui.graphics.Shadow(Color(0xFFE5B84B), blurRadius = 18f),
            ),
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
        )
        Surface(
            color = Color(0xFF6D4C12),
            shape = RoundedCornerShape(topStart = 18.dp, bottomEnd = 18.dp),
            border = BorderStroke(2.dp, Color(0xFFFFD36A)),
            shadowElevation = 10.dp,
        ) {
            Text("V P N", color = Color.White,
                style = MaterialTheme.typography.titleLarge.copy(
                    letterSpacing = 6.sp,
                    shadow = androidx.compose.ui.graphics.Shadow(Color(0xFFFFA0AA), blurRadius = 8f),
                ),
                modifier = Modifier.padding(horizontal = if (compact) 28.dp else 35.dp, vertical = 2.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.weight(1f).height(1.dp).background(Color(0xFFE5B84B)))
            Text(stringResource(R.string.dashboard_tagline), color = Color.White,
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Box(Modifier.weight(1f).height(1.dp).background(Color(0xFFE5B84B)))
        }
    }
}

@Composable
private fun NeonInfoCard(
    title: String,
    value: String,
    icon: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.heightIn(min = 86.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xEF090704)),
        border = BorderStroke(1.5.dp, Color(0xFFE5B84B)),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(icon, color = accent, style = MaterialTheme.typography.headlineMedium)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                Text(value, color = accent, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2)
            }
        }
    }
}

@Composable
@Composable
private fun GoldConfigField(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    password: Boolean = false,
    minLines: Int = 1,
    onValueChange: (String) -> Unit = {},
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        readOnly = readOnly,
        label = { Text(label) },
        minLines = minLines,
        maxLines = if (minLines > 1) 5 else 1,
        singleLine = minLines == 1,
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Color(0xFFFFD36A),
            unfocusedBorderColor = Color(0xFFB58B38),
            focusedLabelColor = Color(0xFFFFD36A),
            unfocusedLabelColor = Color(0xFFE4D4B0),
            cursorColor = Color(0xFFFFD36A),
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedContainerColor = Color(0xFF080704),
            unfocusedContainerColor = Color(0xFF080704),
        ),
    )
}

private fun NeonActionTile(
    emoji: String,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    horizontal: Boolean = false,
    onClick: () -> Unit,
) {
    val accent = when (emoji) {
        "🌐" -> Color(0xFFE6C36A)
        "🛡️" -> Color(0xFFFFD36A)
        "⚡" -> Color(0xFFD9AE55)
        "🛠️" -> Color(0xFFE6C36A)
        "📤" -> Color(0xFFE6C36A)
        "📋" -> Color(0xFFFFD36A)
        "⚙️" -> Color(0xFFD8C18A)
        "🧹" -> Color(0xFFFFC857)
        "🔄" -> Color(0xFFE6C36A)
        "⭐" -> Color(0xFFFFD36A)
        else -> Color(0xFFE5B84B)
    }
    Card(
        modifier = modifier
            .heightIn(min = if (horizontal) 76.dp else 72.dp)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .drawWithContent {
                drawContent()
                // Layered strokes create the soft neon halo and the crisp illuminated rim.
                val outer = 8.dp.toPx()
                val middle = 4.5.dp.toPx()
                val rim = 1.6.dp.toPx()
                val corner = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx())
                drawRoundRect(
                    color = accent.copy(alpha = 0.13f),
                    topLeft = androidx.compose.ui.geometry.Offset(outer / 2, outer / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - outer, size.height - outer),
                    cornerRadius = corner,
                    style = Stroke(width = outer),
                )
                drawRoundRect(
                    color = accent.copy(alpha = 0.25f),
                    topLeft = androidx.compose.ui.geometry.Offset(middle / 2, middle / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - middle, size.height - middle),
                    cornerRadius = corner,
                    style = Stroke(width = middle),
                )
                drawRoundRect(
                    color = accent.copy(alpha = 0.95f),
                    topLeft = androidx.compose.ui.geometry.Offset(rim / 2, rim / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - rim, size.height - rim),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(19.dp.toPx()),
                    style = Stroke(width = rim),
                )
            },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = when (emoji) { "🌐" -> Color(0xF21B170B); "🛡️" -> Color(0xF21B1609); "⚡" -> Color(0xF21A1408); "🛠️" -> Color(0xF21A160B); "📤" -> Color(0xF21A160B); "📋" -> Color(0xF21A160B); "⚙️" -> Color(0xF214120B); "⭐" -> Color(0xF21B1709); else -> Color(0xF2080704) }),
        border = BorderStroke(1.5.dp, accent),
        elevation = CardDefaults.cardElevation(defaultElevation = 12.dp),
    ) {
        if (horizontal) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text(emoji, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 29.sp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = Color(0xFFD5D5D5), style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Color.White)
            }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(emoji, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 26.sp))
                Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall.copy(fontSize = 12.sp, lineHeight = 14.sp),
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = Color(0xFFD5D5D5), style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}


internal data class DisplayedConnectionStats(
    val native: NativeConnectionStats,
    val downloadBytesPerSecond: Double,
    val uploadBytesPerSecond: Double,
)

private data class RefreshedMainConfig(
    val status: AlwaysOnVpnStatus,
    val profiles: List<ProxyProfile>,
    val activeProfileId: String,
    val connectionProfileId: String,
    val pendingReconnect: Boolean,
    val globalSettings: net.megaproxy487.model.GlobalConnectionSettings,
)

@Composable
internal fun ConnectionStatsCard(stats: DisplayedConnectionStats, quic: Boolean = false) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val unitSystem = TrafficUnitPreferences.current(context)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    ) {
        AdaptiveStatColumns(Modifier.padding(14.dp)) { statModifier ->
            StatValue(
                label = stringResource(R.string.traffic_download),
                value = "↓ ${formatTrafficRate(stats.downloadBytesPerSecond, unitSystem, systemFormattingLocale())}",
                supportingValue = stringResource(
                    R.string.traffic_total,
                    formatTrafficBytes(stats.native.downloadBytes, unitSystem, systemFormattingLocale()),
                ),
                modifier = statModifier,
            )
            StatValue(
                label = stringResource(R.string.traffic_upload),
                value = "↑ ${formatTrafficRate(stats.uploadBytesPerSecond, unitSystem, systemFormattingLocale())}",
                supportingValue = stringResource(
                    R.string.traffic_total,
                    formatTrafficBytes(stats.native.uploadBytes, unitSystem, systemFormattingLocale()),
                ),
                modifier = statModifier,
            )
            val rtt = if (quic) stats.native.quicRttMillis else stats.native.tcpRttMillis
            StatValue(
                label = stringResource(if (quic) R.string.quic_rtt else R.string.tcp_rtt),
                value = if (rtt == null) "—" else stringResource(
                    R.string.latency_milliseconds,
                    rtt.toInt(),
                ),
                modifier = statModifier,
            )
        }
        Text(
            if (quic) {
                stats.native.quicPacketsLost?.let { stringResource(R.string.quic_packets_lost, it) }
                    ?: stringResource(R.string.quic_packets_lost_unavailable)
            } else {
                stats.native.tcpRetransmits?.let { stringResource(R.string.tcp_retransmits, it) }
                    ?: stringResource(R.string.tcp_retransmits_unavailable)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
        )
        Text(
            stringResource(if (quic) R.string.quic_metrics_scope else R.string.tcp_metrics_scope),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
        )
        val session by VpnRuntimeState.session
        session?.let { ConnectionTimingDetails(it) }
    }
}

@Composable
private fun ConnectionTimingDetails(session: ConnectionSession) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var duration by remember(session) {
        mutableStateOf(connectionDuration(session.elapsedMillis(SystemClock.elapsedRealtime())))
    }
    LaunchedEffect(session, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                duration = connectionDuration(session.elapsedMillis(SystemClock.elapsedRealtime()))
                delay(duration.nextUpdateDelayMillis)
            }
        }
    }
    val startedAt = formatConnectionStartedAt(session.startedAtMillis, systemFormattingLocale())
    val seconds = duration.seconds
    val elapsed = when {
        seconds < 60 -> stringResource(R.string.connection_duration_seconds, seconds)
        seconds < 600 -> stringResource(R.string.connection_duration_minutes_seconds, seconds / 60, seconds % 60)
        seconds < 3_600 -> stringResource(R.string.connection_duration_minutes, seconds / 60)
        seconds < 86_400 -> stringResource(R.string.connection_duration_hours_minutes, seconds / 3_600, seconds / 60 % 60)
        else -> stringResource(R.string.connection_duration_days_hours, seconds / 86_400, seconds / 3_600 % 24)
    }
    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {        Text(
            stringResource(R.string.connection_started_at, startedAt),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.connection_duration, elapsed),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatValue(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    supportingValue: String? = null,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        supportingValue?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}