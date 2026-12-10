package me.rerere.rikkahub.ui.pages.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import org.koin.compose.koinInject

/**
 * 「点子」——仓库 docs/ 文档查看（只读）。
 *
 * 数据源 `GET /api/tenant/docs`（列表）+ `/api/tenant/docs/{name}`（内容），
 * 与 web 管理台 DocsPage 同一实现体（docs_browser），普通登录用户可读。
 * 列表点开即渲染 Markdown（复用聊天消息的 MarkdownBlock）；全只读，无写入口。
 */
@Composable
fun LyfclawDocsPage(
    onBack: () -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()

    // 阅读中的文档（name = 相对 docs/ 的 POSIX 路径）；null = 列表态
    var readingName by remember { mutableStateOf<String?>(null) }

    val docs by produceState(
        initialValue = null as List<LyfclawChatService.LyfclawDocInfo>?,
    ) {
        value = runCatching { lyfclawChatService.listDocs() }.getOrElse { emptyList() }
    }

    val content by produceState(
        initialValue = null as String?,
        key1 = readingName,
    ) {
        value = if (readingName == null) null
        else runCatching { lyfclawChatService.readDoc(readingName!!) }
            .getOrElse { "读取失败: ${it.message}" }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("点子", style = MaterialTheme.typography.titleMedium)
                        val sub = readingName ?: "代码仓 docs 文档"
                        Text(
                            sub, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (readingName != null) readingName = null else onBack()
                    }) {
                        Icon(HugeIcons.ArrowLeft01, "Back")
                    }
                },
            )
        },
    ) { padding ->
        when {
            readingName != null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                if (content == null) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                } else {
                    MarkdownBlock(content = content.orEmpty())
                }
            }
            docs == null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { CircularProgressIndicator() }
            docs!!.isEmpty() -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
            ) {
                Text(
                    "（暂无文档或服务端尚未更新 docs 接口）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(docs!!, key = { it.name }) { doc ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { readingName = doc.name }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(doc.title.ifBlank { doc.name }, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            buildString {
                                append(doc.name)
                                if (doc.modified.isNotBlank()) {
                                    append(" · ")
                                    append(doc.modified.take(10))
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}