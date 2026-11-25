package me.rerere.rikkahub.ui.pages.extensions.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawPlugin
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

/**
 * lyfclaw 模式的插件页：插件全在云端，仅允许启停。
 *
 * 列表来自 `GET /api/tenant/plugins?bot_label=`；启停走 `POST /api/tenant/plugins/toggle`。
 */
@Composable
fun PluginsPage() {
    val vm = koinViewModel<PluginsVM>()
    val plugins by vm.plugins.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val toaster = LocalToaster.current

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.extensions_page_plugins)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (loading) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularWavyProgressIndicator()
                    }
                }
            } else if (plugins.isEmpty()) {
                item {
                    ExtensionEmptyState(
                        message = stringResource(R.string.lyfclaw_plugins_empty_title),
                        description = stringResource(R.string.lyfclaw_plugins_empty_hint),
                        icon = HugeIcons.Puzzle,
                    )
                }
            }

            if (plugins.isNotEmpty()) {
                item(key = "plugins") {
                    CardGroup {
                        plugins.forEach { plugin ->
                            // enabled=null 表示未覆盖，回退平台默认（此处按真实取值展示）
                            val enabled = plugin.enabled ?: true
                            item(
                                leadingContent = { CardGroupIcon(HugeIcons.Puzzle) },
                                headlineContent = {
                                    Text(
                                        text = plugin.sourceDir,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    if (plugin.overridden) {
                                        Text(
                                            text = stringResource(R.string.lyfclaw_plugins_overridden),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (plugin.overridden) {
                                            Tag { Text(stringResource(R.string.lyfclaw_plugins_overridden_tag)) }
                                        }
                                        Switch(
                                            checked = enabled,
                                            onCheckedChange = { vm.toggle(plugin.sourceDir, it) { err ->
                                                err?.let { e -> toaster.show(e) }
                                            } },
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

class PluginsVM(
    private val settingsStore: SettingsStore,
    private val capabilitiesClient: LyfclawCapabilitiesClient,
    private val chatService: LyfclawChatService,
) : ViewModel() {

    private val _plugins = MutableStateFlow<List<LyfclawPlugin>>(emptyList())
    val plugins = _plugins.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()

    /** 当前 bot 的 label（能力端点都以它为准）；为空时回退到后端第一个 bot。 */
    private suspend fun resolveBotLabel(): String? {
        val settings = settingsStore.settingsFlow.value
        settings.lyfclawBotLabel.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { chatService.fetchBots().firstOrNull()?.label }.getOrNull()
    }

    init {
        refresh()
    }

    private fun refresh() {
        viewModelScope.launch {
            _loading.value = true
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.fetchPlugins(botLabel)
            }.onSuccess {
                _plugins.value = it
            }.onFailure {
                _plugins.value = emptyList()
            }
            _loading.value = false
        }
    }

    fun toggle(sourceDir: String, enabled: Boolean, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.togglePlugin(botLabel, sourceDir, enabled)
            }.onSuccess { onResult(null) }
                .onFailure { onResult(it.message ?: "Failed") }
            refresh()
        }
    }
}