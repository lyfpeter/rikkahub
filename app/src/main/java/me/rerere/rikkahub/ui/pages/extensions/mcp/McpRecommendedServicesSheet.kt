package me.rerere.rikkahub.ui.pages.extensions.mcp

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Link01
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.skills.McpServiceCatalog
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawConnector
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import org.koin.compose.koinInject

/**
 * lyfclaw 模式的只读推荐目录：仅展示第三方 MCP / Skill 文档。
 *
 * 不含启停、安装或保存动作，也不读写 SettingsStore。
 */
@Composable
fun McpRecommendedServicesSheet(onDismiss: () -> Unit) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val grouped = remember(searchQuery) { McpServiceCatalog.grouped(searchQuery) }
    val context = LocalContext.current

    // 服务端内置连接器：命中的条目走「授权引导接入」，其余保持只读文档目录。
    val chatService: LyfclawChatService = koinInject()
    var connectors by remember { mutableStateOf<List<LyfclawConnector>>(emptyList()) }
    var botLabels by remember { mutableStateOf<List<String>>(emptyList()) }
    var activeConnector by remember { mutableStateOf<LyfclawConnector?>(null) }
    LaunchedEffect(Unit) {
        runCatching { chatService.listConnectors() }.onSuccess {
            connectors = it.connectors
            botLabels = it.bots
        }
    }

    activeConnector?.let { connector ->
        LyfclawConnectorAuthSheet(
            connector = connector,
            botLabels = botLabels,
            onDismiss = { activeConnector = null },
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.lyfclaw_mcp_recommended_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = stringResource(R.string.lyfclaw_mcp_recommended_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.lyfclaw_mcp_recommended_search_placeholder)) },
                leadingIcon = {
                    Icon(HugeIcons.Search01, contentDescription = null)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                HugeIcons.Cancel01,
                                contentDescription = stringResource(R.string.mcp_services_page_clear_search),
                            )
                        }
                    }
                },
                singleLine = true,
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )

            if (grouped.isEmpty()) {
                Text(
                    text = stringResource(R.string.lyfclaw_mcp_recommended_no_result),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    textAlign = TextAlign.Center,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    grouped.forEach { (category, services) ->
                        item(key = category.name) {
                            CardGroup(title = { Text(category.title) }) {
                                services.forEach { service ->
                                    val connector = connectors.firstOrNull { it.id == service.connectorId }
                                    val openDocs = {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(service.url)))
                                    }
                                    item(
                                        onClick = {
                                            if (connector != null) activeConnector = connector else openDocs()
                                        },
                                        leadingContent = { CardGroupIcon(HugeIcons.McpServer) },
                                        headlineContent = {
                                            Text(
                                                text = service.name,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        supportingContent = {
                                            Text(if (connector != null) "授权即可使用，无需手动配置" else category.title)
                                        },
                                        trailingContent = {
                                            IconButton(onClick = openDocs) {
                                                Icon(
                                                    HugeIcons.Link01,
                                                    contentDescription = stringResource(
                                                        R.string.mcp_services_page_view_docs,
                                                    ),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
