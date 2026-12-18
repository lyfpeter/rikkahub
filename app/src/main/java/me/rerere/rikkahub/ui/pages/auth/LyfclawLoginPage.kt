package me.rerere.rikkahub.ui.pages.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.data.datastore.DEFAULT_LYFCLAW_BASE_URL
import me.rerere.rikkahub.data.datastore.LOCAL_LYFCLAW_BASE_URL
import me.rerere.rikkahub.data.datastore.TEST_LYFCLAW_BASE_URL
import me.rerere.rikkahub.data.datastore.TEST2_LYFCLAW_BASE_URL
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.remote.LyfclawAuthClient
import me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.readStringPreference
import me.rerere.rikkahub.ui.hooks.writeBooleanPreference
import me.rerere.rikkahub.ui.hooks.writeStringPreference
import me.rerere.rikkahub.utils.SecretCipher
import org.koin.compose.koinInject

internal const val PREF_REMEMBER_PASSWORD = "lyfclaw_remember_password"
internal const val PREF_PASSWORD_CIPHER = "lyfclaw_login_password"

@Composable
fun LyfclawLoginPage(
    onLoginSuccess: (botLabel: String?) -> Unit,
    onNavigateToRegister: () -> Unit,
    onNavigateToForgotPassword: () -> Unit,
) {
    val authClient: LyfclawAuthClient = koinInject()
    val chatService: LyfclawChatService = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var baseUrl by remember { mutableStateOf(settingsStore.settingsFlow.value.lyfclawBaseUrl) }
    var username by remember { mutableStateOf(settingsStore.settingsFlow.value.lyfclawUsername) }
    var password by remember {
        mutableStateOf(
            if (context.readBooleanPreference(PREF_REMEMBER_PASSWORD, true)) {
                context.readStringPreference(PREF_PASSWORD_CIPHER)
                    ?.let { runCatching { SecretCipher.decrypt(it) }.getOrNull() }
                    .orEmpty()
            } else ""
        )
    }
    var rememberPassword by remember {
        mutableStateOf(context.readBooleanPreference(PREF_REMEMBER_PASSWORD, true))
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("lyfclaw 登录", style = androidx.compose.material3.MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(24.dp))

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("服务地址") },
                placeholder = { Text("https://lyfclaw.asia") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = normalizeLyfclawBaseUrl(baseUrl) == DEFAULT_LYFCLAW_BASE_URL,
                    onClick = { baseUrl = DEFAULT_LYFCLAW_BASE_URL },
                    label = { Text("云端") },
                )
                FilterChip(
                    selected = normalizeLyfclawBaseUrl(baseUrl) == LOCAL_LYFCLAW_BASE_URL,
                    onClick = { baseUrl = LOCAL_LYFCLAW_BASE_URL },
                    label = { Text("本机") },
                )
                FilterChip(
                    selected = normalizeLyfclawBaseUrl(baseUrl) == TEST_LYFCLAW_BASE_URL,
                    onClick = { baseUrl = TEST_LYFCLAW_BASE_URL },
                    label = { Text("测试1") },
                )
                FilterChip(
                    selected = normalizeLyfclawBaseUrl(baseUrl) == TEST2_LYFCLAW_BASE_URL,
                    onClick = { baseUrl = TEST2_LYFCLAW_BASE_URL },
                    label = { Text("测试2") },
                )
            }
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("用户名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = rememberPassword,
                    onCheckedChange = { rememberPassword = it },
                )
                Text("记住用户名和密码")
            }
            Spacer(Modifier.height(4.dp))

            error?.let {
                Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
            }

            Button(
                onClick = {
                    if (loading) return@Button
                    loading = true
                    error = null
                    scope.launch {
                        try {
                            val resp = authClient.login(baseUrl, username, password)
                            settingsStore.update {
                                it.copy(
                                    lyfclawBaseUrl = normalizeLyfclawBaseUrl(baseUrl),
                                    lyfclawToken = resp.session_id,
                                    lyfclawRefreshToken = resp.refresh_token,
                                    lyfclawUsername = username,
                                    lyfclawBotLabel = "",
                                )
                            }
                            context.writeBooleanPreference(PREF_REMEMBER_PASSWORD, rememberPassword)
                            if (rememberPassword) {
                                runCatching {
                                    context.writeStringPreference(
                                        PREF_PASSWORD_CIPHER,
                                        SecretCipher.encrypt(password),
                                    )
                                }
                            } else {
                                context.writeStringPreference(PREF_PASSWORD_CIPHER, null)
                            }
                            // 登录后直接进该账号第一个 bot 的固定会话窗口；取不到 bot 才回助手页。
                            val botLabel = withTimeoutOrNull(5_000) {
                                runCatching { chatService.fetchBots().firstOrNull()?.label }.getOrNull()
                            }
                            if (!botLabel.isNullOrBlank()) {
                                settingsStore.update { it.copy(lyfclawBotLabel = botLabel) }
                            }
                            onLoginSuccess(botLabel)
                        } catch (e: Exception) {
                            error = e.message ?: "登录失败"
                        } finally {
                            loading = false
                        }
                    }
                },
                enabled = !loading && baseUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text("登录")
                }
            }
            Spacer(Modifier.height(8.dp))

            TextButton(onClick = onNavigateToRegister) {
                Text("没有账号？去注册")
            }
            TextButton(onClick = onNavigateToForgotPassword) {
                Text("忘记密码？找回密码")
            }
        }
    }
}
