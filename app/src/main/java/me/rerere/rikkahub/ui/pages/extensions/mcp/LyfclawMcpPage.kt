package me.rerere.rikkahub.ui.pages.extensions.mcp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawMcpServer
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

/**
 * lyfclaw 模式的 MCP 页：直接显示后端该 bot 的 MCP server 清单，可增 / 改 / 删 / 停用。
 */
@Composable
fun LyfclawMcpPage() {
    val vm = koinViewModel<LyfclawMcpVM>()
    val servers by vm.servers.collectAsStateWithLifecycle()
    val disabled by vm.disabledNames.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val toaster = LocalToaster.current
    var editTarget by remember { mutableStateOf<LyfclawMcpServer?>(null) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.mcp_services_page_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(HugeIcons.Add01, contentDescription = null)
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(16.dp) + PaddingValues(bottom = 72.dp),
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
            } else if (servers.isEmpty()) {
                item {
                    ExtensionEmptyState(
                        message = stringResource(R.string.lyfclaw_mcp_empty_title),
                        description = stringResource(R.string.lyfclaw_mcp_empty_hint),
                        icon = HugeIcons.McpServer,
                    )
                }
            }

            if (servers.isNotEmpty()) {
                item(key = "servers") {
                    CardGroup {
                        servers.forEach { server ->
                            val enabled = server.name !in disabled
                            item(
                                onClick = { editTarget = server },
                                leadingContent = { CardGroupIcon(HugeIcons.McpServer) },
                                headlineContent = {
                                    Text(
                                        text = server.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = server.url.ifBlank { server.command },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        ItemActionMenu(
                                            actions = listOf(
                                                ItemAction(
                                                    text = stringResource(R.string.delete),
                                                    icon = HugeIcons.Delete01,
                                                    destructive = true,
                                                    onClick = { deleteTarget = server.name },
                                                ),
                                            ),
                                        )
                                        Switch(
                                            checked = enabled,
                                            onCheckedChange = { vm.setEnabled(server.name, it) { err ->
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

    if (showAdd || editTarget != null) {
        McpServerEditDialog(
            initial = editTarget,
            onDismiss = { showAdd = false; editTarget = null },
            onConfirm = { server ->
                val editing = editTarget
                showAdd = false
                editTarget = null
                vm.saveServer(server, editing != null) { err -> err?.let { toaster.show(it) } }
            },
        )
    }

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.lyfclaw_mcp_delete_title),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            deleteTarget?.let { vm.removeServer(it) { err -> err?.let { e -> toaster.show(e) } } }
            deleteTarget = null
        },
        onDismiss = { deleteTarget = null },
    ) {
        Text(stringResource(R.string.lyfclaw_mcp_delete_message, deleteTarget ?: ""))
    }
}

@Composable
private fun McpServerEditDialog(
    initial: LyfclawMcpServer?,
    onDismiss: () -> Unit,
    onConfirm: (LyfclawMcpServer) -> Unit,
) {
    var name by rememberSaveable(initial) { mutableStateOf(initial?.name ?: "") }
    var transport by rememberSaveable(initial) { mutableStateOf(initial?.transport ?: "stdio") }
    var url by rememberSaveable(initial) { mutableStateOf(initial?.url ?: "") }
    var command by rememberSaveable(initial) { mutableStateOf(initial?.command ?: "") }
    var timeout by rememberSaveable(initial) { mutableStateOf((initial?.timeoutSeconds ?: 0).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (initial == null) R.string.lyfclaw_mcp_add_title else R.string.lyfclaw_mcp_edit_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.lyfclaw_mcp_field_name)) },
                    singleLine = true,
                    enabled = initial == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = transport,
                    onValueChange = { transport = it },
                    label = { Text(stringResource(R.string.lyfclaw_mcp_field_transport)) },
                    placeholder = { Text("stdio / sse / http") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.lyfclaw_mcp_field_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text(stringResource(R.string.lyfclaw_mcp_field_command)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = timeout,
                    onValueChange = { timeout = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(R.string.lyfclaw_mcp_field_timeout)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        LyfclawMcpServer(
                            name = name.trim(),
                            transport = transport.trim(),
                            url = url.trim(),
                            command = command.trim(),
                            timeoutSeconds = timeout.toIntOrNull() ?: 0,
                        )
                    )
                },
                enabled = name.isNotBlank(),
            ) {
                Text(stringResource(R.string.skills_page_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

class LyfclawMcpVM(
    private val settingsStore: SettingsStore,
    private val capabilitiesClient: LyfclawCapabilitiesClient,
    private val chatService: LyfclawChatService,
) : ViewModel() {

    private val _servers = MutableStateFlow<List<LyfclawMcpServer>>(emptyList())
    val servers = _servers.asStateFlow()

    private val _disabledNames = MutableStateFlow<List<String>>(emptyList())
    val disabledNames = _disabledNames.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()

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
                capabilitiesClient.fetchMcp(botLabel)
            }.onSuccess {
                _servers.value = it.servers
                _disabledNames.value = it.disabledNames
            }.onFailure {
                _servers.value = emptyList()
                _disabledNames.value = emptyList()
            }
            _loading.value = false
        }
    }

    fun setEnabled(name: String, enabled: Boolean, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val newDisabled = if (enabled) _disabledNames.value - name else _disabledNames.value + name
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.putMcpServers(botLabel, _servers.value, newDisabled)
            }.onSuccess {
                _servers.value = it.servers
                _disabledNames.value = it.disabledNames
                onResult(null)
            }.onFailure { onResult(it.message ?: "Failed") }
        }
    }

    fun saveServer(server: LyfclawMcpServer, isEdit: Boolean, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val updated = if (isEdit) {
                _servers.value.map { if (it.name == server.name) server else it }
            } else {
                _servers.value.filter { it.name != server.name } + server
            }
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.putMcpServers(botLabel, updated, _disabledNames.value)
            }.onSuccess {
                _servers.value = it.servers
                _disabledNames.value = it.disabledNames
                onResult(null)
            }.onFailure { onResult(it.message ?: "Failed") }
        }
    }

    fun removeServer(name: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.deleteMcpServer(botLabel, name)
            }.onSuccess {
                _servers.value = it.servers
                _disabledNames.value = it.disabledNames
                onResult(null)
            }.onFailure { onResult(it.message ?: "Failed") }
        }
    }
}