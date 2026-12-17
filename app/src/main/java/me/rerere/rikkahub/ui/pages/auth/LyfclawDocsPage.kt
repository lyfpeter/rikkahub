package me.rerere.rikkahub.ui.pages.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityEmpty
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityError
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityLoading
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityScaffold
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import org.koin.compose.koinInject

private sealed interface DocsListState {
    data object Loading : DocsListState
    data class Loaded(val docs: List<LyfclawChatService.LyfclawDocInfo>) : DocsListState
    data class Failed(val message: String) : DocsListState
}

private sealed interface DocsReadState {
    data object Loading : DocsReadState
    data class Loaded(val content: String) : DocsReadState
    data class Failed(val message: String) : DocsReadState
}

/**
 * Docs —— 仓库 docs/ 文档查看（只读）。
 *
 * 数据源 `GET /api/tenant/docs`（列表）+ `/api/tenant/docs/{name}`（内容），
 * 与 web 管理台 DocsPage 同一实现体（docs_browser），普通登录用户可读。
 */
@Composable
fun LyfclawDocsPage(
    onBack: () -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    var readingName by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var listReload by remember { mutableIntStateOf(0) }
    var readReload by remember { mutableIntStateOf(0) }
    var listState by remember { mutableStateOf<DocsListState>(DocsListState.Loading) }
    var readState by remember { mutableStateOf<DocsReadState>(DocsReadState.Loading) }

    LaunchedEffect(listReload) {
        listState = DocsListState.Loading
        listState = try {
            DocsListState.Loaded(lyfclawChatService.listDocs())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DocsListState.Failed(error.message ?: error::class.simpleName ?: "Failed to load docs")
        }
    }

    LaunchedEffect(readingName, readReload) {
        val name = readingName ?: return@LaunchedEffect
        readState = DocsReadState.Loading
        readState = try {
            DocsReadState.Loaded(lyfclawChatService.readDoc(name))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DocsReadState.Failed(error.message ?: error::class.simpleName ?: "Failed to read doc")
        }
    }

    LyfclawCapabilityScaffold(
        title = stringResource(R.string.home_discover_docs),
        subtitle = readingName ?: stringResource(R.string.lyfclaw_capability_docs_subtitle),
        onBack = {
            if (readingName != null) readingName = null else onBack()
        },
    ) { padding ->
        if (readingName != null) {
            DocsReader(
                state = readState,
                padding = padding,
                onRetry = { readReload += 1 },
                onBackToList = { readingName = null },
            )
        } else {
            when (val state = listState) {
                DocsListState.Loading -> LyfclawCapabilityLoading(
                    modifier = Modifier.fillMaxSize().padding(padding),
                )

                is DocsListState.Failed -> LyfclawCapabilityError(
                    message = state.message,
                    onRetry = { listReload += 1 },
                    modifier = Modifier.fillMaxSize().padding(padding),
                )

                is DocsListState.Loaded -> if (state.docs.isEmpty()) {
                    LyfclawCapabilityEmpty(
                        icon = HugeIcons.Book03,
                        title = stringResource(R.string.lyfclaw_capability_docs_empty_title),
                        description = stringResource(R.string.lyfclaw_capability_docs_empty_description),
                        modifier = Modifier.fillMaxSize().padding(padding),
                    )
                } else {
                    DocsList(
                        docs = filterDocs(state.docs, searchQuery),
                        searchQuery = searchQuery,
                        onSearchChange = { searchQuery = it },
                        onOpen = { doc ->
                            readState = DocsReadState.Loading
                            readingName = doc.name
                        },
                        padding = padding,
                    )
                }
            }
        }
    }
}

@Composable
private fun DocsList(
    docs: List<LyfclawChatService.LyfclawDocInfo>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onOpen: (LyfclawChatService.LyfclawDocInfo) -> Unit,
    padding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "docs_search") {
            TextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                placeholder = { Text(stringResource(R.string.lyfclaw_docs_search_placeholder)) },
                leadingIcon = {
                    Icon(HugeIcons.Search01, contentDescription = null)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(
                                HugeIcons.Cancel01,
                                contentDescription = stringResource(R.string.lyfclaw_docs_clear_search),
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
        }
        if (docs.isEmpty()) {
            item(key = "docs_no_result") {
                LyfclawCapabilityEmpty(
                    icon = HugeIcons.Search01,
                    title = stringResource(R.string.lyfclaw_docs_search_no_result),
                    description = stringResource(R.string.lyfclaw_docs_search_no_result_hint),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
        } else {
            items(docs, key = { it.name }) { doc ->
                DocRow(doc = doc, onClick = { onOpen(doc) })
            }
        }
    }
}

@Composable
private fun DocRow(doc: LyfclawChatService.LyfclawDocInfo, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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

@Composable
private fun DocsReader(
    state: DocsReadState,
    padding: PaddingValues,
    onRetry: () -> Unit,
    onBackToList: () -> Unit,
) {
    when (state) {
        DocsReadState.Loading -> Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp))
        }

        is DocsReadState.Failed -> Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text(
                text = stringResource(R.string.lyfclaw_docs_read_error_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onBackToList) {
                    Text(stringResource(R.string.lyfclaw_docs_back_to_list))
                }
                FilledTonalButton(onClick = onRetry) {
                    Text(stringResource(R.string.lyfclaw_capability_retry))
                }
            }
        }

        is DocsReadState.Loaded -> Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            MarkdownBlock(content = state.content)
        }
    }
}
