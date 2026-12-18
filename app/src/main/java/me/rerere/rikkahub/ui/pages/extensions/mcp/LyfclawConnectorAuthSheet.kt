package me.rerere.rikkahub.ui.pages.extensions.mcp

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawConnector
import me.rerere.rikkahub.service.extractLyfclawCredential
import org.koin.compose.koinInject

/**
 * 连接器授权引导：发现页点「百度网盘」等服务后，只走官方授权 + 粘贴凭据，
 * **不出现任何 MCP 配置项**（transport / url / headers 由服务端模板落库）。
 */
@Composable
fun LyfclawConnectorAuthSheet(
    connector: LyfclawConnector,
    botLabels: List<String>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val chatService: LyfclawChatService = koinInject()
    val scope = rememberCoroutineScope()

    var selectedBot by remember(botLabels) { mutableStateOf(botLabels.firstOrNull().orEmpty()) }
    var creds by remember(connector.id) { mutableStateOf(mapOf<String, String>()) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var connected by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(connector.title, style = MaterialTheme.typography.titleLarge)
            if (connector.description.isNotBlank()) {
                Text(
                    connector.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (connector.bound_bots.isNotEmpty()) {
                Text(
                    "已接入：${connector.bound_bots.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (connector.auth_steps.isNotEmpty()) {
                Text("按下面步骤授权即可使用，无需手动配置", style = MaterialTheme.typography.titleSmall)
                connector.auth_steps.forEachIndexed { index, step ->
                    Text(
                        "${index + 1}. $step",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (connector.auth_url.isNotBlank()) {
                    Button(onClick = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(connector.auth_url)))
                    }) { Text("打开授权页") }
                }
                if (connector.docs_url.isNotBlank()) {
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(connector.docs_url)))
                    }) { Text("官方文档") }
                }
            }

            connector.credential_fields.forEach { field ->
                OutlinedTextField(
                    value = creds[field.name].orEmpty(),
                    onValueChange = { raw ->
                        creds = creds + (field.name to extractLyfclawCredential(raw))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(field.label.ifBlank { field.name }) },
                    placeholder = { Text(field.placeholder) },
                    singleLine = true,
                    visualTransformation = if (field.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    supportingText = if (field.help.isNotBlank()) {
                        { Text(field.help, style = MaterialTheme.typography.bodySmall) }
                    } else {
                        null
                    },
                )
            }

            if (botLabels.size > 1) {
                Text("接入到", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    botLabels.forEach { label ->
                        FilterChip(
                            selected = selectedBot == label,
                            onClick = { selectedBot = label },
                            label = { Text(label) },
                        )
                    }
                }
            }

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (connected) {
                Text(
                    "已接入，回到对话即可使用",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            val missing = connector.credential_fields.any { creds[it.name].isNullOrBlank() }
            Button(
                enabled = !submitting && !connected && selectedBot.isNotBlank() && !missing,
                onClick = {
                    scope.launch {
                        submitting = true
                        error = null
                        runCatching {
                            chatService.authConnector(connector.id, selectedBot, creds)
                        }.onSuccess { ok ->
                            if (ok) {
                                connected = true
                            } else {
                                error = "接入失败，请检查凭据后重试"
                            }
                        }.onFailure { e ->
                            error = e.message ?: "接入失败"
                        }
                        submitting = false
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (submitting) "接入中…" else "接入")
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("关闭") }
        }
    }
}
