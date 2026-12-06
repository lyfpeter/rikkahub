package me.rerere.rikkahub.ui.pages.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawChatService
import org.koin.compose.koinInject

/**
 * 会话工作区只读浏览（2026-12-07 Top5 之 ⑤）：「移动端看、桌面端做」分工。
 *
 * 目录树（`/api/tenant/files/tree`，目录在前）逐层下钻；文本文件点开预览
 * （`/api/tenant/files/content`，二进制由后端回 reason 不回内容）。
 * 全只读——移动端不给写入口（要改回 web/桌面端）。
 */
@Composable
fun LyfclawWorkspacePage(
    onBack: () -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val botLabel = settingsStore.settingsFlow.value.lyfclawBotLabel

    // 面包屑路径栈：空 = 根目录；点目录 push，返回上一级 pop（与 Toolbar 返回键区分开）
    var dirPath by remember { mutableStateOf("") }
    // 预览中的文件（rel）；null = 在目录列表态
    var previewRel by remember { mutableStateOf<String?>(null) }

    val entries by produceState(
        initialValue = null as List<LyfclawChatService.LyfclawTreeEntry>?,
        key1 = dirPath,
    ) {
        if (botLabel.isBlank()) {
            value = emptyList()
        } else {
            value = runCatching {
                lyfclawChatService.listWorkspaceTree(botLabel, path = dirPath)
            }.getOrElse { emptyList() }
        }
    }

    val preview by produceState(
        initialValue = null as String?,
        key1 = previewRel,
    ) {
        value = if (previewRel == null || botLabel.isBlank()) null
        else runCatching { lyfclawChatService.readWorkspaceFile(botLabel, previewRel!!) }
            .getOrElse { "读取失败: ${it.message}" }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("工作区", style = MaterialTheme.typography.titleMedium)
                        val sub = previewRel ?: dirPath.ifBlank { "/" }
                        Text(
                            sub, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            previewRel != null -> previewRel = null
                            dirPath.isNotEmpty() -> {
                                dirPath = dirPath.substringBeforeLast('/', "").ifBlank { "" }
                            }
                            else -> onBack()
                        }
                    }) {
                        Icon(HugeIcons.ArrowLeft01, "Back")
                    }
                },
            )
        },
    ) { padding ->
        when {
            botLabel.isBlank() -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
            ) {
                Text("未选择 bot，无法浏览工作区。", style = MaterialTheme.typography.bodyMedium)
            }
            previewRel != null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                if (preview == null) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                } else {
                    Text(
                        preview.orEmpty(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace, lineHeight = 18.sp
                        ),
                    )
                }
            }
            else -> when {
                entries == null -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { CircularProgressIndicator() }
                entries!!.isEmpty() -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(24.dp),
                ) {
                    Text(
                        "（空目录或工作区尚未创建）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                    items(entries!!, key = { it.rel }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (entry.type == "dir") dirPath = entry.rel
                                    else previewRel = entry.rel
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (entry.type == "dir") {
                                Icon(
                                    HugeIcons.Folder01, null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Spacer(Modifier.size(24.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.bodyLarge)
                                if (entry.type == "file" && entry.size > 0) {
                                    Text(
                                        formatBytes(entry.size),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

private fun formatBytes(size: Long): String = when {
    size >= 1_048_576 -> "%.1f MB".format(size / 1_048_576.0)
    size >= 1024 -> "%.1f KB".format(size / 1024.0)
    else -> "$size B"
}
