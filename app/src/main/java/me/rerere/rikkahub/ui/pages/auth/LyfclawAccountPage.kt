package me.rerere.rikkahub.ui.pages.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.remote.LyfclawAuthClient
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawDeviceSession
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun LyfclawAccountPage(
    onPasswordChanged: () -> Unit,
    onLogout: () -> Unit,
) {
    val authClient: LyfclawAuthClient = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val lyfclawChatService: LyfclawChatService = koinInject()
    val scope = rememberCoroutineScope()
    val settings = settingsStore.settingsFlow.value

    var oldPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var success by remember { mutableStateOf(false) }

    // 设备管理（2026-12-07 Top3）：多端活跃提示 + 设备互踢
    val devicesState = produceState<List<LyfclawDeviceSession>?>(initialValue = null) {
        value = runCatching { lyfclawChatService.listDeviceSessions() }.getOrNull()
    }
    var devices by remember { mutableStateOf<List<LyfclawDeviceSession>?>(null) }
    // produceState 拉回后同步给可变本地态（互踢后本地移除）
    devices = devicesState.value ?: devices
    var kickingSid by remember { mutableStateOf<String?>(null) }

    fun fmtTime(epoch: Double): String {
        if (epoch <= 0) return "—"
        return runCatching {
            DateTimeFormatter.ofPattern("MM-dd HH:mm")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochSecond(epoch.toLong()))
        }.getOrDefault("—")
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("修改密码", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text("当前账号: ${settings.lyfclawUsername}", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(24.dp))

            OutlinedTextField(
                value = oldPassword,
                onValueChange = { oldPassword = it },
                label = { Text("当前密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = newPassword,
                onValueChange = { newPassword = it },
                label = { Text("新密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = confirmPassword,
                onValueChange = { confirmPassword = it },
                label = { Text("确认新密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
            }
            if (success) {
                Text("密码已修改，请重新登录", color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
            }

            Button(
                onClick = {
                    if (loading) return@Button
                    if (newPassword != confirmPassword) {
                        error = "两次输入的新密码不一致"
                        return@Button
                    }
                    loading = true
                    error = null
                    success = false
                    scope.launch {
                        try {
                            authClient.changePassword(
                                settings.lyfclawBaseUrl,
                                settings.lyfclawToken ?: "",
                                oldPassword,
                                newPassword,
                            )
                            // 改密后清除 token，需要重新登录
                            settingsStore.update {
                                it.copy(lyfclawToken = null, lyfclawRefreshToken = null)
                            }
                            success = true
                            onPasswordChanged()
                        } catch (e: Exception) {
                            error = e.message ?: "修改密码失败"
                        } finally {
                            loading = false
                        }
                    }
                },
                enabled = !loading && oldPassword.isNotBlank() && newPassword.isNotBlank() && confirmPassword.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text("修改密码")
                }
            }
            Spacer(Modifier.height(24.dp))
            TextButton(
                onClick = {
                    if (loading) return@TextButton
                    scope.launch {
                        settingsStore.update { it.copy(lyfclawToken = null, lyfclawRefreshToken = null) }
                        onLogout()
                    }
                },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("退出登录", color = MaterialTheme.colorScheme.error)
            }

            // ── 设备管理：多端活跃提示 + 互踢（2026-12-07 Top3）──
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text("已登录设备", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "多端登录会实时同步会话；可将其它设备下线。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            when {
                devices == null -> CircularProgressIndicator(modifier = Modifier.size(24.dp))
                devices!!.isEmpty() -> Text(
                    "暂无活跃设备信息",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> devices!!.forEach { device ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val clientType = device.clientType ?: ""
                            val userAgent = device.userAgent ?: ""
                            Text(
                                if (device.current == true) "本设备（${clientType.ifBlank { "unknown" }}）"
                                else clientType.ifBlank { userAgent.ifBlank { "其它设备" } },
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                "最近活跃 ${fmtTime(device.lastSeenAt ?: 0.0)}" +
                                    ((device.lastIp ?: "").takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (device.current != true) {
                            OutlinedButton(
                                onClick = {
                                    if (kickingSid != null) return@OutlinedButton
                                    kickingSid = device.sid
                                    scope.launch {
                                        runCatching { lyfclawChatService.revokeDeviceSession(device.sid) }
                                            .onSuccess { devices = devices?.filter { it.sid != device.sid } }
                                            .onFailure { error = "下线失败: ${it.message}" }
                                        kickingSid = null
                                    }
                                },
                                enabled = kickingSid == null,
                            ) {
                                if (kickingSid == device.sid) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("下线", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
