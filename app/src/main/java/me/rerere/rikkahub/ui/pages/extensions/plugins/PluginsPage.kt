package me.rerere.rikkahub.ui.pages.extensions.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawPlugin
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityEmpty
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityError
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityLoading
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityScaffold
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

/**
 * lyfclaw 模式的插件页：插件全在云端，仅允许查看已安装项与启停。
 *
 * 列表来自 `GET /api/tenant/plugins?bot_label=`；启停走 `POST /api/tenant/plugins/toggle`。
 * 页面不提供目录、安装、授权或进度入口。
 */
@Composable
fun PluginsPage() {
    val vm = koinViewModel<PluginsVM>()
    val plugins by vm.plugins.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val busySourceDir by vm.busySourceDir.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var detailTarget by remember { mutableStateOf<LyfclawPlugin?>(null) }
    var detailError by remember { mutableStateOf<String?>(null) }

    val filteredPlugins = remember(plugins, searchQuery) {
        plugins.filter { matchesQuery(it, searchQuery) }
    }
    val detailPlugin = detailTarget?.let { target ->
        plugins.firstOrNull { it.sourceDir == target.sourceDir } ?: target
    }

    LyfclawCapabilityScaffold(
        title = stringResource(R.string.home_discover_plugins),
        subtitle = stringResource(R.string.lyfclaw_capability_plugins_subtitle),
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                loading && plugins.isEmpty() -> {
                    item {
                        LyfclawCapabilityLoading(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        )
                    }
                }

                error != null && plugins.isEmpty() -> {
                    item {
                        LyfclawCapabilityError(
                            message = error.orEmpty(),
                            onRetry = vm::refresh,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                plugins.isEmpty() -> {
                    item {
                        LyfclawCapabilityEmpty(
                            title = stringResource(R.string.lyfclaw_plugins_empty_title),
                            description = stringResource(R.string.lyfclaw_plugins_empty_hint),
                            icon = HugeIcons.Puzzle,
                        )
                    }
                }

                else -> {
                    if (error != null) {
                        item(key = "load_error") {
                            LyfclawCapabilityError(
                                message = error.orEmpty(),
                                onRetry = vm::refresh,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    item(key = "search") {
                        PluginSearchField(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                        )
                    }
                    if (filteredPlugins.isEmpty()) {
                        item(key = "no_result") {
                            PluginSearchNoResult()
                        }
                    }
                    items(filteredPlugins, key = { plugin -> plugin.sourceDir }) { plugin ->
                        LyfclawPluginCard(
                            plugin = plugin,
                            busy = busySourceDir == plugin.sourceDir,
                            onClick = {
                                detailError = null
                                detailTarget = plugin
                            },
                        )
                    }
                }
            }
        }
    }

    detailPlugin?.let { plugin ->
        LyfclawPluginDetailSheet(
            plugin = plugin,
            busy = busySourceDir == plugin.sourceDir,
            error = detailError,
            onDismiss = { detailTarget = null },
            onToggle = { enabled ->
                vm.toggle(plugin.sourceDir, enabled) { err ->
                    detailError = err
                    err?.let { toaster.show(it) }
                }
            },
        )
    }
}

@Composable
private fun PluginSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.lyfclaw_plugins_search_placeholder)) },
        leadingIcon = {
            Icon(HugeIcons.Search01, contentDescription = null)
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(HugeIcons.Cancel01, contentDescription = null)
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

@Composable
private fun PluginSearchNoResult() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.lyfclaw_plugins_search_no_result),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.lyfclaw_plugins_search_no_result_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LyfclawPluginCard(
    plugin: LyfclawPlugin,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val unnamed = stringResource(R.string.lyfclaw_plugins_unnamed)
    CardGroup {
        item(
            onClick = onClick,
            leadingContent = { CardGroupIcon(HugeIcons.Puzzle) },
            headlineContent = {
                Text(
                    text = displayName(plugin.sourceDir).ifBlank { unnamed },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    text = plugin.sourceDir.ifBlank { unnamed },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                if (busy) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                } else {
                    PluginStateTags(plugin)
                }
            },
        )
    }
}

@Composable
private fun PluginStateTags(plugin: LyfclawPlugin) {
    val state = stateLabel(plugin)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Tag(type = if (effectiveEnabled(plugin)) TagType.SUCCESS else TagType.DEFAULT) {
            Text(
                stringResource(
                    if (effectiveEnabled(plugin)) {
                        R.string.lyfclaw_plugins_state_enabled
                    } else {
                        R.string.lyfclaw_plugins_state_disabled
                    },
                ),
            )
        }
        if (state == LyfclawPluginState.PlatformDefault || state == LyfclawPluginState.Overridden) {
            PluginStateTag(state)
        }
    }
}

@Composable
private fun PluginStateTag(state: LyfclawPluginState) {
    val type = when (state) {
        LyfclawPluginState.Enabled -> TagType.SUCCESS
        LyfclawPluginState.Disabled -> TagType.DEFAULT
        LyfclawPluginState.Overridden -> TagType.INFO
        LyfclawPluginState.PlatformDefault -> TagType.WARNING
    }
    Tag(type = type) {
        Text(stringResource(state.labelRes()))
    }
}

@Composable
private fun LyfclawPluginDetailSheet(
    plugin: LyfclawPlugin,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val unnamed = stringResource(R.string.lyfclaw_plugins_unnamed)
    val effective = effectiveEnabled(plugin)
    val rawEnabled = plugin.enabled?.toString()
        ?: stringResource(R.string.lyfclaw_plugins_detail_raw_enabled_null)
    val overrideValue = if (plugin.overridden) {
        stringResource(R.string.lyfclaw_plugins_override_overridden)
    } else {
        stringResource(R.string.lyfclaw_plugins_override_platform_default)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = displayName(plugin.sourceDir).ifBlank { unnamed },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                PluginStateTags(plugin)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailRow(
                    label = stringResource(R.string.lyfclaw_plugins_detail_path),
                    value = plugin.sourceDir,
                )
                DetailRow(
                    label = stringResource(R.string.lyfclaw_plugins_detail_effective_status),
                    value = stringResource(
                        if (effective) {
                            R.string.lyfclaw_plugins_state_enabled
                        } else {
                            R.string.lyfclaw_plugins_state_disabled
                        },
                    ),
                )
                DetailRow(
                    label = stringResource(R.string.lyfclaw_plugins_detail_override),
                    value = overrideValue,
                )
                DetailRow(
                    label = stringResource(R.string.lyfclaw_plugins_detail_raw_enabled),
                    value = rawEnabled,
                )
            }
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.lyfclaw_plugins_action_in_progress),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            FilledTonalButton(
                onClick = { onToggle(!effective) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(
                        if (effective) {
                            R.string.lyfclaw_plugins_action_disable
                        } else {
                            R.string.lyfclaw_plugins_action_enable
                        },
                    ),
                )
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(0.35f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            modifier = Modifier.weight(0.65f),
            style = MaterialTheme.typography.bodyMedium,
            overflow = TextOverflow.Ellipsis,
        )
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

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _busySourceDir = MutableStateFlow<String?>(null)
    val busySourceDir = _busySourceDir.asStateFlow()

    /** 当前 bot 的 label（能力端点都以它为准）；为空时回退到后端第一个 bot。 */
    private suspend fun resolveBotLabel(): String? {
        val settings = settingsStore.settingsFlow.value
        settings.lyfclawBotLabel.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { chatService.fetchBots().firstOrNull()?.label }.getOrNull()
    }

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.fetchPlugins(botLabel)
            }.onSuccess { loaded ->
                _plugins.value = loaded
            }.onFailure { throwable ->
                _error.value = throwable.message
                    ?: throwable::class.simpleName
                    ?: "Failed to load plugins"
            }
            _loading.value = false
        }
    }

    fun toggle(sourceDir: String, enabled: Boolean, onResult: (String?) -> Unit) {
        if (_busySourceDir.value != null) return
        viewModelScope.launch {
            _busySourceDir.value = sourceDir
            var succeeded = false
            try {
                runCatching {
                    val botLabel = resolveBotLabel() ?: error("No bot configured")
                    capabilitiesClient.togglePlugin(botLabel, sourceDir, enabled)
                }.onSuccess {
                    succeeded = true
                    onResult(null)
                }.onFailure { throwable ->
                    onResult(throwable.message ?: "Failed")
                }
            } finally {
                _busySourceDir.value = null
            }
            if (succeeded) {
                refresh()
            }
        }
    }
}
