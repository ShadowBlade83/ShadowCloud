package com.shadowcloud.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shadowcloud.app.data.AppLanguage
import com.shadowcloud.app.data.AppSettings
import com.shadowcloud.app.ui.i18n.LocalAppStrings
import com.shadowcloud.app.data.DEFAULT_BYPASS_DOMAINS
import com.shadowcloud.app.data.DiagnosticResult
import com.shadowcloud.app.data.DpiStrategy
import com.shadowcloud.app.data.ThemeMode
import com.shadowcloud.app.data.UiStyle
import com.shadowcloud.app.BuildConfig
import com.shadowcloud.app.network.AppUpdate
import com.shadowcloud.app.network.DpiBypassProxy
import com.shadowcloud.app.network.SoundCloudClient
import com.shadowcloud.app.network.UpdateChecker
import androidx.compose.material.icons.rounded.SystemUpdate
import com.shadowcloud.app.ui.components.ArtworkBox
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    settings: AppSettings,
    proxy: DpiBypassProxy,
    client: SoundCloudClient,
    onToggleDpi: (Boolean) -> Unit,
    onSelectStrategy: (DpiStrategy) -> Unit,
    onToggleDoh: (Boolean) -> Unit,
    onSaveUpstreamProxy: (String) -> Unit = {},
    onSaveDomains: (Set<String>) -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onSelectUiStyle: (UiStyle) -> Unit = {},
    onSelectLanguage: (AppLanguage) -> Unit = {},
    onToggleDynamicColor: (Boolean) -> Unit,
    onToggleHighQuality: (Boolean) -> Unit,
    onToggleAutoplay: (Boolean) -> Unit,
    onOpenChromeLogin: () -> Unit,
    onOpenWebLogin: () -> Unit,
    onTokenLogin: (String) -> Unit,
    onLogout: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var showStrategyDialog by remember { mutableStateOf(false) }
    var showDomainsDialog by remember { mutableStateOf(false) }
    var showTokenDialog by remember { mutableStateOf(false) }
    var tokenInput by remember { mutableStateOf("") }
    var tokenError by remember { mutableStateOf<String?>(null) }

    var runningDiag by remember { mutableStateOf(false) }
    var diagResults by remember { mutableStateOf<List<DiagnosticResult>>(emptyList()) }
    var domainsDraft by remember(settings.bypassDomains) {
        mutableStateOf(settings.bypassDomains.sorted().joinToString("\n"))
    }
    var proxyDraft by remember(settings.upstreamProxy) {
        mutableStateOf(settings.upstreamProxy)
    }

    val s = LocalAppStrings.current
    val ctx = LocalContext.current
    var checkingUpdate by remember { mutableStateOf(false) }
    var installingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var updateStatus by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "Настройки",
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold)
            )
            Spacer(Modifier.height(4.dp))
        }

        // Updates Card (GitHub Releases auto-updater)
        item {
            SettingsCard(title = "Обновления (v${BuildConfig.VERSION_NAME})", icon = Icons.Rounded.SystemUpdate) {
                if (updateStatus.isNotEmpty()) {
                    Text(
                        text = updateStatus,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        enabled = !checkingUpdate && !installingUpdate,
                        onClick = {
                            checkingUpdate = true
                            updateStatus = "Проверяю обновления..."
                            scope.launch {
                                UpdateChecker.checkForUpdate()
                                    .onSuccess { upd ->
                                        availableUpdate = upd
                                        updateStatus = if (upd != null) {
                                            "Доступно обновление v${upd.version}"
                                        } else {
                                            "Установлена последняя версия"
                                        }
                                    }
                                    .onFailure { e ->
                                        updateStatus = "Ошибка проверки: ${e.message}"
                                    }
                                checkingUpdate = false
                            }
                        }
                    ) {
                        if (checkingUpdate) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("Проверить")
                    }
                    availableUpdate?.let { upd ->
                        Button(
                            enabled = !installingUpdate,
                            onClick = {
                                installingUpdate = true
                                updateStatus = "Скачиваю ${upd.assetName}..."
                                scope.launch {
                                    UpdateChecker.downloadAndInstall(ctx, upd)
                                        .onSuccess { updateStatus = "Запуск установщика..." }
                                        .onFailure { e -> updateStatus = e.message ?: "Ошибка обновления" }
                                    installingUpdate = false
                                }
                            }
                        ) {
                            if (installingUpdate) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text("Обновить v${upd.version}")
                        }
                    }
                }
            }
        }

        // Account Card
        item {
            SettingsCard(title = "Аккаунт SoundCloud", icon = Icons.Rounded.Login) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ArtworkBox(url = settings.cachedAvatarUrl, modifier = Modifier.size(48.dp), isCircle = true)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (settings.oauthToken != null) settings.cachedUsername ?: "Вы вошли" else "Не авторизован",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = when {
                                settings.oauthToken != null && settings.refreshToken != null -> "OAuth 2.0 • автообновление активно"
                                settings.oauthToken != null -> "OAuth-сессия активна"
                                else -> "Работает анонимно (поиск и прослушивание)"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (settings.oauthToken == null) {
                    Button(onClick = onOpenChromeLogin, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Public, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(s.signInChrome)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onOpenWebLogin, modifier = Modifier.weight(1f)) {
                            Text("WebView (DPI)")
                        }
                        FilledTonalButton(onClick = { tokenError = null; showTokenDialog = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Key, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(s.signInToken)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            val intent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                Intent(
                                    AndroidSettings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                                    Uri.parse("package:${ctx.packageName}")
                                )
                            } else {
                                Intent(
                                    AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${ctx.packageName}")
                                )
                            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { ctx.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(s.scLinksButton)
                    }
                } else {
                    OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Logout, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(s.signOut)
                    }
                }
            }
        }

        // DPI Bypass Card
        item {
            SettingsCard(title = s.dpiCardTitle, icon = Icons.Rounded.Shield) {
                SwitchRow(
                    title = s.dpiEnableTitle,
                    subtitle = if (settings.dpiBypassEnabled) {
                        if (s.isRu) "Локальный прокси 127.0.0.1:${proxy.port} (без root и VPN)"
                        else "Local proxy 127.0.0.1:${proxy.port} (no root, no VPN)"
                    } else {
                        s.dpiOffSubtitle
                    },
                    checked = settings.dpiBypassEnabled,
                    onCheckedChange = onToggleDpi
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = settings.dpiBypassEnabled) { showStrategyDialog = true }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Tune, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Стратегия фрагментации TLS", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${settings.dpiStrategy.label} — ${settings.dpiStrategy.description}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                SwitchRow(
                    title = "DNS-over-HTTPS (DoH)",
                    subtitle = "Cloudflare 1.1.1.1 / Google 8.8.8.8 с кэшем",
                    checked = settings.dohEnabled,
                    onCheckedChange = onToggleDoh,
                    icon = Icons.Rounded.Dns
                )

                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = proxyDraft,
                    onValueChange = { proxyDraft = it },
                    label = { Text("Внешний прокси (socks5:// или http://)") },
                    placeholder = { Text("socks5://127.0.0.1:1080") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onSaveUpstreamProxy(proxyDraft) }) {
                        Text("Сохранить прокси")
                    }
                    if (settings.upstreamProxy.isNotBlank()) {
                        TextButton(onClick = { proxyDraft = ""; onSaveUpstreamProxy("") }) {
                            Text("Сбросить")
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { showDomainsDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Домены (${settings.bypassDomains.size})")
                    }
                    OutlinedButton(
                        onClick = { proxy.clearCache() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.CleaningServices, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Сброс кэша")
                    }
                }

                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        scope.launch {
                            runningDiag = true
                            diagResults = client.runDiagnostics()
                            runningDiag = false
                        }
                    },
                    enabled = !runningDiag,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (runningDiag) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Проверка…")
                    } else {
                        Icon(Icons.Rounded.NetworkCheck, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Проверить соединение")
                    }
                }

                if (diagResults.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            diagResults.forEach { r ->
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(
                                        imageVector = if (r.ok) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                                        contentDescription = null,
                                        tint = if (r.ok) Color(0xFF4CAF50) else MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp).padding(top = 2.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = buildString {
                                                append(r.step)
                                                if (r.latencyMs > 0) append(" (${r.latencyMs} мс)")
                                            },
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Text(
                                            text = r.detail,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Appearance Card
        item {
            SettingsCard(title = s.appearanceTitle, icon = Icons.Rounded.Palette) {
                Text(s.languageTitle, style = MaterialTheme.typography.titleSmall)
                Text(
                    s.languageSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    AppLanguage.entries.forEachIndexed { idx, lang ->
                        SegmentedButton(
                            selected = settings.language == lang,
                            onClick = { onSelectLanguage(lang) },
                            shape = SegmentedButtonDefaults.itemShape(idx, AppLanguage.entries.size)
                        ) {
                            Text(
                                when (lang) {
                                    AppLanguage.SYSTEM -> s.langSystem
                                    AppLanguage.RU -> s.langRu
                                    AppLanguage.EN -> s.langEn
                                }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(s.uiStyleLabel, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    UiStyle.entries.forEachIndexed { idx, style ->
                        SegmentedButton(
                            selected = settings.uiStyle == style,
                            onClick = { onSelectUiStyle(style) },
                            shape = SegmentedButtonDefaults.itemShape(idx, UiStyle.entries.size)
                        ) {
                            Text(if (style == UiStyle.MATERIAL) "Material 3" else "Liquid Glass")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { onSelectTheme(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, ThemeMode.entries.size)
                        ) { Text(s.themeLabel(mode)) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                SwitchRow(
                    title = s.dynamicColorsTitle,
                    subtitle = s.dynamicColorsSubtitle,
                    checked = settings.dynamicColor,
                    onCheckedChange = onToggleDynamicColor
                )
            }
        }

        // Playback Card
        item {
            val context = LocalContext.current
            val powerManager = remember(context) { context.getSystemService(PowerManager::class.java) }
            val ignoringBattery = remember(context) {
                powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
            }
            SettingsCard(title = s.playbackTitle, icon = Icons.Rounded.Tune) {
                SwitchRow(
                    title = s.highQualityTitle,
                    subtitle = s.highQualitySubtitle,
                    checked = settings.preferHighQuality,
                    onCheckedChange = onToggleHighQuality
                )
                SwitchRow(
                    title = s.autoplayTitle,
                    subtitle = s.autoplaySubtitle,
                    checked = settings.autoplayRelated,
                    onCheckedChange = onToggleAutoplay
                )
                Spacer(Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = {
                        try {
                            val intent = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (ignoringBattery) s.batteryAllowed else s.batteryRequest)
                }
            }
        }

        // About Card
        item {
            SettingsCard(title = s.aboutTitle, icon = Icons.Rounded.Info) {
                Text("ShadowCloud v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = s.aboutBody,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(110.dp))
        }
    }

    if (showStrategyDialog) {
        AlertDialog(
            onDismissRequest = { showStrategyDialog = false },
            title = { Text("Стратегия обхода DPI") },
            text = {
                Column {
                    DpiStrategy.entries.forEach { s ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    onSelectStrategy(s)
                                    showStrategyDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = settings.dpiStrategy == s, onClick = {
                                onSelectStrategy(s)
                                showStrategyDialog = false
                            })
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(s.label, style = MaterialTheme.typography.titleSmall)
                                Text(s.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showStrategyDialog = false }) { Text("Закрыть") }
            }
        )
    }

    if (showDomainsDialog) {
        AlertDialog(
            onDismissRequest = { showDomainsDialog = false },
            title = { Text("Домены для обхода DPI") },
            text = {
                Column {
                    OutlinedTextField(
                        value = domainsDraft,
                        onValueChange = { domainsDraft = it },
                        modifier = Modifier.fillMaxWidth().height(220.dp),
                        textStyle = MaterialTheme.typography.bodyMedium
                    )
                    TextButton(onClick = { domainsDraft = DEFAULT_BYPASS_DOMAINS.sorted().joinToString("\n") }) {
                        Text("Сбросить к стандартным")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val list = domainsDraft.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
                    if (list.isNotEmpty()) onSaveDomains(list)
                    showDomainsDialog = false
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showDomainsDialog = false }) { Text("Отмена") }
            }
        )
    }

    if (showTokenDialog) {
        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            title = { Text("Вход по OAuth-токену") },
            text = {
                Column {
                    Text(
                        "Вставьте oauth_token (2-... или eyJ...), заголовок Authorization: OAuth ... или команду cURL из DevTools (как в soundiya login).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it; tokenError = null },
                        placeholder = { Text("OAuth 2-... или eyJ...") },
                        isError = tokenError != null,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4
                    )
                    if (tokenError != null) {
                        Text(tokenError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cleaned = SoundCloudClient.cleanToken(tokenInput)
                    if (cleaned != null) {
                        onTokenLogin(cleaned)
                        tokenInput = ""
                        showTokenDialog = false
                    } else {
                        tokenError = "Не найден корректный токен SoundCloud"
                    }
                }) { Text("Войти") }
            },
            dismissButton = {
                TextButton(onClick = { showTokenDialog = false }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
