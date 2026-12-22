package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.BridgeRuntimeState
import com.example.model.BridgeStatus
import com.example.model.ProxyConfig
import com.example.model.SelfTestResult
import com.example.model.WifiCredentialHelper
import com.example.ui.components.CopyableCredentialRow
import com.example.ui.components.LtrText
import com.example.ui.components.SectionHeader
import com.example.ui.theme.MonoValueSmall

@Composable
fun SettingsScreen(
    config: ProxyConfig,
    runtime: BridgeRuntimeState,
    selfTestResult: SelfTestResult,
    onSaveConfig: (ProxyConfig) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onRunSelfTest: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onCopy: (label: String, value: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val context = LocalContext.current

    var httpPortText by remember { mutableStateOf(config.httpPort.toString()) }
    var socksEnabled by remember { mutableStateOf(config.socksEnabled) }
    var socksPortText by remember { mutableStateOf(config.socksPort.toString()) }
    var killSwitch by remember { mutableStateOf(config.killSwitchEnabled) }
    var authEnabled by remember { mutableStateOf(config.authEnabled) }
    var authUser by remember { mutableStateOf(config.authUsername) }
    var authPass by remember { mutableStateOf(config.authPassword) }
    var customWifiEnabled by remember { mutableStateOf(config.customWifiEnabled) }
    var customWifiName by remember { mutableStateOf(config.customWifiName) }
    var customWifiPass by remember { mutableStateOf(config.customWifiPassword) }
    var customWifiPassVisible by remember { mutableStateOf(false) }
    var wifiValidationError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(config) {
        httpPortText = config.httpPort.toString()
        socksEnabled = config.socksEnabled
        socksPortText = config.socksPort.toString()
        killSwitch = config.killSwitchEnabled
        authEnabled = config.authEnabled
        authUser = config.authUsername
        authPass = config.authPassword
        customWifiEnabled = config.customWifiEnabled
        customWifiName = config.customWifiName
        customWifiPass = config.customWifiPassword
    }

    val isActive = runtime.status == BridgeStatus.ACTIVE
    val hostIp = runtime.credentials.hostIp
        ?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
        ?: runtime.vpnInfo.localShareIp
        ?: "192.168.49.1"
    val activeHttpPort = if (isActive) runtime.activeHttpPort else config.httpPort
    val pacUrl = "http://$hostIp:$activeHttpPort/proxy.pac"

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.nav_settings),
                    style = MaterialTheme.typography.headlineMedium,
                    color = colorScheme.onBackground,
                )
            }

            // Real Self-Test Card
            item {
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.settings_self_test),
                            icon = Icons.Rounded.NetworkCheck,
                        )
                        Text(
                            text = stringResource(R.string.settings_self_test_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = onRunSelfTest,
                            enabled = !selfTestResult.isRunning,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("run_self_test_button"),
                        ) {
                            if (selfTestResult.isRunning) {
                                CircularProgressIndicator(
                                    color = colorScheme.onPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.settings_self_test_running))
                            } else {
                                Text("بدء الفحص الآن")
                            }
                        }

                        AnimatedVisibility(visible = selfTestResult.completed) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .background(colorScheme.surfaceContainer)
                                    .padding(12.dp),
                            ) {
                                TestCheckRow("نفق VPN النشط", selfTestResult.vpnDetected)
                                TestCheckRow("خادم HTTP / HTTPS", selfTestResult.httpProxyReachable)
                                TestCheckRow("ملف التهيئة التلقائية (PAC)", selfTestResult.pacEndpointValid)
                                TestCheckRow("خادم SOCKS5", selfTestResult.socksProxyReachable)
                                if (!selfTestResult.summaryMessage.isNullOrBlank()) {
                                    HorizontalDivider(color = colorScheme.outlineVariant)
                                    Text(
                                        text = selfTestResult.summaryMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Setup Guide Card (Dynamic with live credentials)
            item {
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.settings_guide_title),
                            icon = Icons.Rounded.HelpOutline,
                        )
                        GuideStep(
                            number = "1",
                            title = "شغّل VPN على هذا الهاتف ثم ابدأ البث",
                            detail = "يُوجَّه جميع ما يستقبله خادم البروكسي تلقائياً عبر نفق VPN النشط بدون الحاجة إلى روت.",
                        )
                        GuideStep(
                            number = "2",
                            title = "اتصل بالواي فاي من الهاتف الثاني",
                            detail = if (!runtime.credentials.ssid.isNullOrBlank()) {
                                "ابحث عن الشبكة ${runtime.credentials.ssid} وأدخل كلمة المرور المعروضة في شاشة البث."
                            } else {
                                "اتصل بشبكة الواي فاي المباشر أو بنفس نقطة الاتصال/الراوتر مع هذا الهاتف."
                            },
                        )
                        GuideStep(
                            number = "3",
                            title = "أضف إعدادات البروكسي يدوياً في الهاتف الثاني",
                            detail = "إعدادات الواي فاي ← تعديل الشبكة ← خيارات متقدمة ← الوكيل (Proxy) ← يدوي.",
                        )
                        CopyableCredentialRow(
                            label = "عنوان الخادم (Hostname)",
                            value = hostIp,
                            onCopy = { onCopy("IP", hostIp) },
                            testTag = "guide_copy_ip",
                        )
                        CopyableCredentialRow(
                            label = "المنفذ (Port)",
                            value = activeHttpPort.toString(),
                            onCopy = { onCopy("المنفذ", activeHttpPort.toString()) },
                            testTag = "guide_copy_port",
                        )
                        GuideStep(
                            number = "4",
                            title = "أو استخدم التهيئة التلقائية (PAC)",
                            detail = "اختر Proxy Auto-Config في الهاتف الثاني أو الحاسوب والصق الرابط التالي:",
                        )
                        CopyableCredentialRow(
                            label = stringResource(R.string.credentials_pac_url),
                            value = pacUrl,
                            onCopy = { onCopy("PAC URL", pacUrl) },
                            testTag = "guide_copy_pac",
                        )
                        OutlinedButton(
                            onClick = onOpenWifiSettings,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.open_wifi_settings))
                        }
                    }
                }
            }

            // Custom Wi-Fi Name & Password Card
            item {
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.settings_wifi_title),
                            icon = Icons.Rounded.Wifi,
                        )
                        SettingToggleRow(
                            title = stringResource(R.string.settings_custom_wifi_enabled),
                            description = stringResource(R.string.settings_custom_wifi_desc),
                            checked = customWifiEnabled,
                            onCheckedChange = {
                                customWifiEnabled = it
                                wifiValidationError = null
                            },
                            testTag = "custom_wifi_enabled_switch",
                        )

                        AnimatedVisibility(visible = customWifiEnabled) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = customWifiName,
                                    onValueChange = {
                                        customWifiName = it
                                        wifiValidationError = null
                                    },
                                    label = { Text(stringResource(R.string.settings_custom_wifi_name)) },
                                    placeholder = { Text("MyVPN") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("custom_wifi_name_input"),
                                )
                                val previewName = WifiCredentialHelper.normalizeDirectSsid(customWifiName)
                                if (previewName.isNotEmpty()) {
                                    Surface(
                                        color = colorScheme.primaryContainer.copy(alpha = 0.4f),
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        ) {
                                            Text(
                                                text = "سيظهر باسم:",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colorScheme.onSurfaceVariant,
                                            )
                                            LtrText(
                                                text = previewName,
                                                style = MonoValueSmall.copy(fontWeight = FontWeight.Bold),
                                                color = colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = customWifiPass,
                                    onValueChange = {
                                        customWifiPass = it
                                        wifiValidationError = null
                                    },
                                    label = { Text(stringResource(R.string.settings_custom_wifi_password)) },
                                    visualTransformation = if (customWifiPassVisible) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    trailingIcon = {
                                        IconButton(onClick = { customWifiPassVisible = !customWifiPassVisible }) {
                                            Icon(
                                                imageVector = if (customWifiPassVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                                contentDescription = stringResource(
                                                    if (customWifiPassVisible) R.string.hide_password else R.string.reveal_password
                                                ),
                                            )
                                        }
                                    },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("custom_wifi_password_input"),
                                )
                                if (!wifiValidationError.isNullOrBlank()) {
                                    Text(
                                        text = wifiValidationError ?: "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorScheme.error,
                                    )
                                }
                                if (isActive) {
                                    Text(
                                        text = "أوقف البث ثم أعد تشغيله لتطبيق الاسم وكلمة السر الجديدة.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorScheme.tertiary,
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = {
                                if (customWifiEnabled) {
                                    val error = WifiCredentialHelper.validate(customWifiName, customWifiPass)
                                    if (error != null) {
                                        wifiValidationError = error
                                        return@Button
                                    }
                                }
                                wifiValidationError = null
                                val parsedHttp = (httpPortText.toIntOrNull() ?: 8080).coerceIn(1024, 65535)
                                val parsedSocks = (socksPortText.toIntOrNull() ?: 1080).coerceIn(1024, 65535)
                                onSaveConfig(
                                    config.copy(
                                        httpPort = parsedHttp,
                                        socksEnabled = socksEnabled,
                                        socksPort = parsedSocks,
                                        killSwitchEnabled = killSwitch,
                                        authEnabled = authEnabled,
                                        authUsername = authUser.trim(),
                                        authPassword = authPass,
                                        customWifiEnabled = customWifiEnabled,
                                        customWifiName = customWifiName.trim(),
                                        customWifiPassword = customWifiPass,
                                    )
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("save_wifi_credentials_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Save,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("حفظ اسم الشبكة وكلمة السر")
                        }
                    }
                }
            }

            // Proxy Server Settings Card
            item {
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.settings_proxy_title),
                            icon = Icons.Rounded.Tune,
                        )
                        if (isActive) {
                            Text(
                                text = "لتطبيق تعديلات المنافذ أو الحماية، أوقف البث ثم أعد تشغيله.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.tertiary,
                            )
                        }

                        OutlinedTextField(
                            value = httpPortText,
                            onValueChange = { httpPortText = it.filter(Char::isDigit).take(5) },
                            label = { Text(stringResource(R.string.settings_http_port)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("http_port_input"),
                        )

                        SettingToggleRow(
                            title = stringResource(R.string.settings_socks_enabled),
                            description = stringResource(R.string.settings_socks_enabled_desc),
                            checked = socksEnabled,
                            onCheckedChange = { socksEnabled = it },
                            testTag = "socks_enabled_switch",
                        )

                        AnimatedVisibility(visible = socksEnabled) {
                            OutlinedTextField(
                                value = socksPortText,
                                onValueChange = { socksPortText = it.filter(Char::isDigit).take(5) },
                                label = { Text(stringResource(R.string.settings_socks_port)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("socks_port_input"),
                            )
                        }

                        HorizontalDivider(color = colorScheme.outlineVariant)

                        SectionHeader(
                            title = stringResource(R.string.settings_security_title),
                            icon = Icons.Rounded.Security,
                        )

                        SettingToggleRow(
                            title = stringResource(R.string.settings_kill_switch),
                            description = stringResource(R.string.settings_kill_switch_desc),
                            checked = killSwitch,
                            onCheckedChange = { killSwitch = it },
                            testTag = "kill_switch_toggle",
                        )

                        SettingToggleRow(
                            title = stringResource(R.string.settings_auth_enabled),
                            description = stringResource(R.string.settings_auth_enabled_desc),
                            checked = authEnabled,
                            onCheckedChange = { authEnabled = it },
                            testTag = "auth_enabled_toggle",
                        )

                        AnimatedVisibility(visible = authEnabled) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = authUser,
                                    onValueChange = { authUser = it },
                                    label = { Text(stringResource(R.string.settings_auth_username)) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_username_input"),
                                )
                                OutlinedTextField(
                                    value = authPass,
                                    onValueChange = { authPass = it },
                                    label = { Text(stringResource(R.string.settings_auth_password)) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_password_input"),
                                )
                            }
                        }

                        Button(
                            onClick = {
                                if (customWifiEnabled) {
                                    val error = WifiCredentialHelper.validate(customWifiName, customWifiPass)
                                    if (error != null) {
                                        wifiValidationError = error
                                        return@Button
                                    }
                                }
                                wifiValidationError = null
                                val parsedHttp = (httpPortText.toIntOrNull() ?: 8080).coerceIn(1024, 65535)
                                val parsedSocks = (socksPortText.toIntOrNull() ?: 1080).coerceIn(1024, 65535)
                                onSaveConfig(
                                    config.copy(
                                        httpPort = parsedHttp,
                                        socksEnabled = socksEnabled,
                                        socksPort = parsedSocks,
                                        killSwitchEnabled = killSwitch,
                                        authEnabled = authEnabled,
                                        authUsername = authUser.trim(),
                                        authPassword = authPass,
                                        customWifiEnabled = customWifiEnabled,
                                        customWifiName = customWifiName.trim(),
                                        customWifiPassword = customWifiPass,
                                    )
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("save_settings_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Save,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_save))
                        }
                    }
                }
            }

            // Appearance Card
            item {
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SectionHeader(
                            title = stringResource(R.string.settings_appearance_title),
                            icon = Icons.Rounded.DarkMode,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SettingToggleRow(
                            title = stringResource(R.string.settings_dark_theme),
                            description = "تصميم داكن مريح للعين وموفر للبطارية",
                            checked = config.darkTheme,
                            onCheckedChange = onToggleDarkTheme,
                            testTag = "dark_theme_switch",
                        )
                    }
                }
            }

            // Developer & Contact Card
            item {
                val devName = stringResource(R.string.dev_name)
                val devPhone = stringResource(R.string.dev_phone)
                val fbUrl = stringResource(R.string.dev_facebook_url)
                val waUrl = stringResource(R.string.dev_whatsapp_url)

                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.dev_card_title),
                            icon = Icons.Rounded.Person,
                        )
                        LtrText(
                            text = devName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = colorScheme.primary,
                        )
                        CopyableCredentialRow(
                            label = "رقم الهاتف",
                            value = devPhone,
                            onCopy = { onCopy("رقم المطور", devPhone) },
                            testTag = "copy_dev_phone_button",
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    try {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(fbUrl)).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(intent)
                                    } catch (_: Exception) {
                                        onCopy("رابط فيسبوك", fbUrl)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("open_dev_facebook_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Public,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.dev_facebook))
                            }
                            Button(
                                onClick = {
                                    try {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(waUrl)).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(intent)
                                    } catch (_: Exception) {
                                        onCopy("رقم واتساب", devPhone)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("open_dev_whatsapp_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Chat,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.dev_whatsapp))
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun TestCheckRow(label: String, passed: Boolean) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            imageVector = if (passed) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
            contentDescription = null,
            tint = if (passed) colorScheme.primary else colorScheme.error,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (passed) "ناجح" else "غير متاح",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = if (passed) colorScheme.primary else colorScheme.error,
        )
    }
}

@Composable
private fun GuideStep(
    number: String,
    title: String,
    detail: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(colorScheme.primaryContainer),
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = colorScheme.primary,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}
