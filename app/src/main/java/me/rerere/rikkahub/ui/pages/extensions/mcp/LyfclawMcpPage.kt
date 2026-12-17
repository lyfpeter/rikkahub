package me.rerere.rikkahub.ui.pages.extensions.mcp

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawAccessService
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawMcpServer
import me.rerere.rikkahub.service.LyfclawMcpState
import me.rerere.rikkahub.service.isTenantAdminRole
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityEmpty
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityError
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityLoading
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityScaffold
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.context.LocalToaster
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
    val error by vm.error.collectAsStateWithLifecycle()
    val busyName by vm.busyName.collectAsStateWithLifecycle()
    val baselineNames by vm.baselineNames.collectAsStateWithLifecycle()
    val limits by vm.limits.collectAsStateWithLifecycle()
    val canManage by vm.canManage.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current
    var editTarget by remember { mutableStateOf<LyfclawMcpServer?>(null) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showRecommended by rememberSaveable { mutableStateOf(false) }
    var confirmTarget by remember { mutableStateOf<McpConfirmTarget?>(null) }
    var dialogError by remember { mutableStateOf<String?>(null) }

    val errorFormat = stringResource(R.string.lyfclaw_mcp_error)
    val limitMessage = stringResource(R.string.lyfclaw_mcp_server_limit, limits.maxServersPerBot)
    val deletedMessage = stringResource(R.string.lyfclaw_mcp_deleted)
    val restoredMessage = stringResource(R.string.lyfclaw_mcp_restored)
    val unknownLabel = stringResource(R.string.lyfclaw_mcp_unknown)
    val permissionTitle = stringResource(R.string.lyfclaw_mcp_permission_title)
    val permissionHint = stringResource(R.string.lyfclaw_mcp_permission_hint)
    val activeCount = activeMcpServerCount(servers, disabled)

    LyfclawCapabilityScaffold(
        title = stringResource(R.string.home_discover_mcp),
        subtitle = stringResource(R.string.lyfclaw_capability_mcp_subtitle),
        floatingActionButton = {
            if (canManage == true) {
                FloatingActionButton(onClick = {
                    if (busyName != null) return@FloatingActionButton
                    if (activeCount >= limits.maxServersPerBot) {
                        toaster.show(limitMessage)
                    } else {
                        dialogError = null
                        showAdd = true
                    }
                }) {
                    Icon(HugeIcons.Add01, contentDescription = null)
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(16.dp) + PaddingValues(bottom = 72.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                canManage == false -> item {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        LyfclawCapabilityEmpty(
                            title = permissionTitle,
                            description = permissionHint,
                            icon = HugeIcons.McpServer,
                        )
                        FilledTonalButton(
                            onClick = vm::refresh,
                            modifier = Modifier.padding(top = 12.dp),
                        ) {
                            Text(stringResource(R.string.lyfclaw_capability_retry))
                        }
                    }
                }

                canManage == null || (loading && servers.isEmpty()) -> item {
                    LyfclawCapabilityLoading(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    )
                }

                error != null && servers.isEmpty() -> item {
                    LyfclawCapabilityError(
                        message = error.orEmpty(),
                        onRetry = vm::refresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                servers.isEmpty() -> item {
                    LyfclawCapabilityEmpty(
                        title = stringResource(R.string.lyfclaw_mcp_empty_title),
                        description = stringResource(R.string.lyfclaw_mcp_empty_hint),
                        icon = HugeIcons.McpServer,
                    )
                }

                else -> {
                    if (loading) {
                        item(key = "refreshing") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (error != null) {
                        item(key = "load_error") {
                            LyfclawCapabilityError(
                                message = error.orEmpty(),
                                onRetry = vm::refresh,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    item(key = "servers") {
                        CardGroup {
                            servers.forEach { server ->
                                val enabled = server.name !in disabled
                                val isPlatform = server.source == MCP_SOURCE_PLATFORM
                                val rowBusy = busyName == server.name
                                item(
                                    onClick = if (!isPlatform && busyName == null) {
                                        {
                                            dialogError = null
                                            editTarget = server
                                        }
                                    } else {
                                        null
                                    },
                                    leadingContent = { CardGroupIcon(HugeIcons.McpServer) },
                                    headlineContent = {
                                        Text(
                                            text = server.name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent = {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = stringResource(
                                                    R.string.lyfclaw_mcp_meta,
                                                    server.transport.ifBlank { unknownLabel },
                                                    mcpSourceLabel(server.source),
                                                    mcpStateLabel(enabled),
                                                ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = server.url.ifBlank { server.command },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    trailingContent = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (rowBusy) {
                                                CircularWavyProgressIndicator(modifier = Modifier.size(20.dp))
                                            } else {
                                                when {
                                                    !isPlatform -> ItemActionMenu(
                                                        actions = listOf(
                                                            ItemAction(
                                                                text = stringResource(R.string.delete),
                                                                icon = HugeIcons.Delete01,
                                                                destructive = true,
                                                                enabled = busyName == null,
                                                                onClick = {
                                                                    confirmTarget = McpConfirmTarget(server, restore = false)
                                                                },
                                                            ),
                                                        ),
                                                    )

                                                    !enabled -> ItemActionMenu(
                                                        actions = listOf(
                                                            ItemAction(
                                                                text = stringResource(R.string.lyfclaw_mcp_restore_action),
                                                                icon = HugeIcons.Refresh01,
                                                                enabled = busyName == null,
                                                                onClick = {
                                                                    confirmTarget = McpConfirmTarget(server, restore = true)
                                                                },
                                                            ),
                                                        ),
                                                    )
                                                }
                                                if (isPlatform) {
                                                    Switch(
                                                        checked = enabled,
                                                        enabled = busyName == null,
                                                        onCheckedChange = { next ->
                                                            vm.setEnabled(server, next) { failure ->
                                                                failure?.let { toaster.show(errorFormat.format(it)) }
                                                            }
                                                        },
                                                    )
                                                } else {
                                                    Text(
                                                        text = mcpStateLabel(enabled),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (canManage == true) {
                item(key = "recommended") {
                    CardGroup(title = { Text(stringResource(R.string.lyfclaw_mcp_recommended_title)) }) {
                        item(
                            onClick = { showRecommended = true },
                            leadingContent = { CardGroupIcon(HugeIcons.McpServer) },
                            headlineContent = {
                                Text(stringResource(R.string.lyfclaw_mcp_recommended_entry_title))
                            },
                            supportingContent = {
                                Text(stringResource(R.string.lyfclaw_mcp_recommended_description))
                            },
                            trailingContent = {
                                Icon(HugeIcons.ArrowRight01, contentDescription = null)
                            },
                        )
                    }
                }
            }
        }
    }

    if (showRecommended) {
        McpRecommendedServicesSheet(onDismiss = { showRecommended = false })
    }

    if (canManage == true && (showAdd || editTarget != null)) {
        val initial = editTarget
        McpServerEditDialog(
            initial = initial,
            limits = limits,
            servers = servers,
            baselineNames = baselineNames,
            disabledNames = disabled,
            busy = busyName != null,
            error = dialogError,
            onDismiss = {
                if (busyName == null) {
                    dialogError = null
                    showAdd = false
                    editTarget = null
                }
            },
            onConfirm = { form ->
                vm.saveServer(form, initial?.name) { failure ->
                    if (failure == null) {
                        dialogError = null
                        showAdd = false
                        editTarget = null
                    } else {
                        dialogError = errorFormat.format(failure)
                    }
                }
            },
        )
    }

    val restoring = confirmTarget?.restore == true
    RikkaConfirmDialog(
        show = canManage == true && confirmTarget != null,
        title = stringResource(
            if (restoring) R.string.lyfclaw_mcp_restore_title else R.string.lyfclaw_mcp_delete_title,
        ),
        confirmText = stringResource(
            if (restoring) R.string.lyfclaw_mcp_restore_action else R.string.delete,
        ),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            val target = confirmTarget
            if (target != null) {
                confirmTarget = null
                vm.removeServer(target.server) { failure ->
                    if (failure == null) {
                        toaster.show(if (target.restore) restoredMessage else deletedMessage)
                    } else {
                        toaster.show(errorFormat.format(failure))
                    }
                }
            }
        },
        onDismiss = { confirmTarget = null },
    ) {
        val target = confirmTarget
        Text(
            stringResource(
                if (restoring) R.string.lyfclaw_mcp_restore_message else R.string.lyfclaw_mcp_delete_message,
                target?.server?.name.orEmpty(),
            ),
        )
    }
}

private data class McpConfirmTarget(
    val server: LyfclawMcpServer,
    val restore: Boolean,
)

@Composable
private fun McpServerEditDialog(
    initial: LyfclawMcpServer?,
    limits: McpLimits,
    servers: List<LyfclawMcpServer>,
    baselineNames: List<String>,
    disabledNames: List<String>,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (McpFormState) -> Unit,
) {
    var form by remember(initial, limits) {
        mutableStateOf(
            initial?.let { McpFormState.fromServer(it, limits) } ?: McpFormState.empty(limits),
        )
    }
    val errors = validateMcpForm(
        form = form,
        limits = limits,
        servers = servers,
        baselineNames = baselineNames,
        originalName = initial?.name,
        disabledNames = disabledNames,
    )
    val editing = initial != null

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(stringResource(if (initial == null) R.string.lyfclaw_mcp_add_title else R.string.lyfclaw_mcp_edit_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = form.name,
                    onValueChange = { form = form.copy(name = it) },
                    label = { Text(stringResource(R.string.lyfclaw_mcp_field_name)) },
                    singleLine = true,
                    enabled = !busy,
                    readOnly = editing,
                    isError = errors.name != null,
                    supportingText = errors.name?.let { issue ->
                        { Text(mcpErrorMessage(issue, limits)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.lyfclaw_mcp_field_transport),
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    limits.allowedTransports.forEach { transport ->
                        FilterChip(
                            selected = form.transport == transport,
                            onClick = {
                                if (!busy) form = form.withTransport(transport)
                            },
                            enabled = !busy,
                            label = { Text(transport) },
                        )
                    }
                }
                errors.transport?.let { issue ->
                    Text(
                        text = mcpErrorMessage(issue, limits),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (form.transport == MCP_TRANSPORT_STDIO) {
                    OutlinedTextField(
                        value = form.command,
                        onValueChange = { form = form.copy(command = it) },
                        label = { Text(stringResource(R.string.lyfclaw_mcp_field_command)) },
                        singleLine = true,
                        enabled = !busy,
                        isError = errors.command != null,
                        supportingText = errors.command?.let { issue ->
                            { Text(mcpErrorMessage(issue, limits)) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = form.url,
                        onValueChange = { form = form.copy(url = it) },
                        label = { Text(stringResource(R.string.lyfclaw_mcp_field_url)) },
                        singleLine = true,
                        enabled = !busy,
                        isError = errors.url != null,
                        supportingText = errors.url?.let { issue ->
                            { Text(mcpErrorMessage(issue, limits)) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = form.timeoutSeconds,
                    onValueChange = { value ->
                        form = form.copy(timeoutSeconds = value.filter { it.isDigit() })
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.lyfclaw_mcp_field_timeout_range,
                                limits.timeoutMin,
                                limits.timeoutMax,
                            ),
                        )
                    },
                    singleLine = true,
                    enabled = !busy,
                    isError = errors.timeout != null,
                    supportingText = errors.timeout?.let { issue ->
                        { Text(mcpErrorMessage(issue, limits)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                errors.general?.let { issue ->
                    Text(
                        text = mcpErrorMessage(issue, limits),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(form) },
                enabled = errors.isValid && !busy,
            ) {
                Text(stringResource(R.string.skills_page_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun mcpSourceLabel(source: String): String = when (source) {
    MCP_SOURCE_PLATFORM -> stringResource(R.string.lyfclaw_mcp_source_platform)
    MCP_SOURCE_TENANT -> stringResource(R.string.lyfclaw_mcp_source_tenant)
    else -> source.ifBlank { stringResource(R.string.lyfclaw_mcp_unknown) }
}

@Composable
private fun mcpStateLabel(enabled: Boolean): String = stringResource(
    if (enabled) R.string.lyfclaw_mcp_state_enabled else R.string.lyfclaw_mcp_state_disabled,
)

@Composable
private fun mcpErrorMessage(error: McpValidationError, limits: McpLimits): String = when (error) {
    McpValidationError.NAME_INVALID -> stringResource(R.string.lyfclaw_mcp_name_invalid)
    McpValidationError.NAME_RESERVED -> stringResource(
        R.string.lyfclaw_mcp_name_reserved,
        limits.reservedNamePrefix,
    )

    McpValidationError.NAME_BASELINE -> stringResource(R.string.lyfclaw_mcp_name_baseline)
    McpValidationError.NAME_DUPLICATE -> stringResource(R.string.lyfclaw_mcp_name_duplicate)
    McpValidationError.TRANSPORT_INVALID -> stringResource(R.string.lyfclaw_mcp_transport_invalid)
    McpValidationError.TIMEOUT_INVALID -> stringResource(
        R.string.lyfclaw_mcp_timeout_invalid,
        limits.timeoutMin,
        limits.timeoutMax,
    )

    McpValidationError.COMMAND_REQUIRED -> stringResource(R.string.lyfclaw_mcp_command_required)
    McpValidationError.URL_INVALID -> stringResource(R.string.lyfclaw_mcp_url_invalid)
    McpValidationError.SERVER_LIMIT -> stringResource(
        R.string.lyfclaw_mcp_server_limit,
        limits.maxServersPerBot,
    )
}

private const val TENANT_ADMIN_REQUIRED = "Tenant admin required"

class LyfclawMcpVM(
    private val settingsStore: SettingsStore,
    private val capabilitiesClient: LyfclawCapabilitiesClient,
    private val chatService: LyfclawChatService,
    private val accessService: LyfclawAccessService,
) : ViewModel() {

    private val _servers = MutableStateFlow<List<LyfclawMcpServer>>(emptyList())
    val servers = _servers.asStateFlow()

    private val _disabledNames = MutableStateFlow<List<String>>(emptyList())
    val disabledNames = _disabledNames.asStateFlow()

    private val _baselineNames = MutableStateFlow<List<String>>(emptyList())
    val baselineNames = _baselineNames.asStateFlow()

    private val _limits = MutableStateFlow(McpLimits())
    val limits = _limits.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _busyName = MutableStateFlow<String?>(null)
    val busyName = _busyName.asStateFlow()

    /** null = 角色确认中；false = 非租户管理员；true = 租户管理员。 */
    private val _canManage = MutableStateFlow<Boolean?>(null)
    val canManage = _canManage.asStateFlow()

    private suspend fun resolveBotLabel(): String? {
        val settings = settingsStore.settingsFlow.value
        settings.lyfclawBotLabel.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { chatService.fetchBots().firstOrNull()?.label }.getOrNull()
    }

    private suspend fun fetchState(): LyfclawMcpState {
        val botLabel = resolveBotLabel() ?: error("No bot configured")
        return capabilitiesClient.fetchMcp(botLabel)
    }

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            _canManage.value = null
            if (!isTenantAdminRole(accessService.currentRole(force = true))) {
                // 非管理员：fail-closed，不发起任何 /api/tenant/mcp/* 请求。
                _servers.value = emptyList()
                _disabledNames.value = emptyList()
                _baselineNames.value = emptyList()
                _canManage.value = false
                _loading.value = false
                return@launch
            }
            _canManage.value = true
            runCatching {
                fetchState()
            }.onSuccess { state ->
                applyLoadedState(state)
            }.onFailure { throwable ->
                // Keep the last successfully loaded list when a refresh fails.
                _error.value = failureMessage(throwable)
            }
            _loading.value = false
        }
    }

    fun setEnabled(server: LyfclawMcpServer, enabled: Boolean, onResult: (String?) -> Unit) {
        if (_canManage.value != true) {
            onResult(TENANT_ADMIN_REQUIRED)
            return
        }
        if (server.source != MCP_SOURCE_PLATFORM) {
            onResult("Only platform baseline servers can be enabled or disabled")
            return
        }
        if (_busyName.value != null) return
        _busyName.value = server.name
        viewModelScope.launch {
            try {
                val newDisabled = if (enabled) {
                    _disabledNames.value.filterNot { it == server.name }
                } else if (server.name in _disabledNames.value) {
                    _disabledNames.value
                } else {
                    _disabledNames.value + server.name
                }
                runCatching {
                    val botLabel = resolveBotLabel() ?: error("No bot configured")
                    capabilitiesClient.putMcpServers(
                        botLabel,
                        tenantPayload(),
                        newDisabled,
                    )
                }.onSuccess { state ->
                    applyPutState(state)
                    onResult(null)
                }.onFailure { throwable ->
                    onResult(failureMessage(throwable))
                }
            } finally {
                _busyName.value = null
            }
        }
    }

    fun saveServer(
        form: McpFormState,
        originalName: String?,
        onResult: (String?) -> Unit,
    ) {
        if (_canManage.value != true) {
            onResult(TENANT_ADMIN_REQUIRED)
            return
        }
        if (_busyName.value != null) return
        val validation = validateMcpForm(
            form = form,
            limits = _limits.value,
            servers = _servers.value,
            baselineNames = _baselineNames.value,
            originalName = originalName,
            disabledNames = _disabledNames.value,
        )
        if (!validation.isValid) {
            onResult("Invalid MCP server form")
            return
        }
        val server = form.toServer()
        _busyName.value = server.name.ifBlank { "new-server" }
        viewModelScope.launch {
            try {
                val updated = if (originalName != null) {
                    tenantPayload().map {
                        if (it.name == originalName) {
                            server.copy(source = MCP_SOURCE_TENANT)
                        } else {
                            it
                        }
                    }
                } else {
                    tenantPayload().filterNot { it.name == server.name } +
                        server.copy(source = MCP_SOURCE_TENANT)
                }
                runCatching {
                    val botLabel = resolveBotLabel() ?: error("No bot configured")
                    capabilitiesClient.putMcpServers(botLabel, updated, _disabledNames.value)
                }.onSuccess { state ->
                    applyPutState(state)
                    onResult(null)
                }.onFailure { throwable ->
                    onResult(failureMessage(throwable))
                }
            } finally {
                _busyName.value = null
            }
        }
    }

    fun removeServer(server: LyfclawMcpServer, onResult: (String?) -> Unit) {
        if (_canManage.value != true) {
            onResult(TENANT_ADMIN_REQUIRED)
            return
        }
        if (_busyName.value != null) return
        _busyName.value = server.name
        viewModelScope.launch {
            try {
                runCatching {
                    val botLabel = resolveBotLabel() ?: error("No bot configured")
                    capabilitiesClient.deleteMcpServer(botLabel, server.name)
                }.onSuccess { state ->
                    val remainingDisabled = _disabledNames.value.filterNot { it == server.name }
                    _disabledNames.value = remainingDisabled
                    _servers.value = visibleMcpServers(
                        servers = state.servers,
                        baselineNames = _baselineNames.value,
                        disabledNames = remainingDisabled,
                    )
                    state.limits?.let { _limits.value = McpLimits.fromJson(it) }
                    onResult(null)
                }.onFailure { throwable ->
                    onResult(failureMessage(throwable))
                }
            } finally {
                _busyName.value = null
            }
        }
    }

    private fun applyPutState(state: LyfclawMcpState) {
        if (state.baselineNames.isNotEmpty()) {
            _baselineNames.value = state.baselineNames
        }
        _disabledNames.value = state.disabledNames
        _servers.value = visibleMcpServers(
            servers = state.servers,
            baselineNames = _baselineNames.value,
            disabledNames = state.disabledNames,
        )
        state.limits?.let { _limits.value = McpLimits.fromJson(it) }
    }

    private fun applyLoadedState(state: LyfclawMcpState) {
        _baselineNames.value = state.baselineNames
        _disabledNames.value = state.disabledNames
        _servers.value = visibleMcpServers(
            servers = state.servers,
            baselineNames = state.baselineNames,
            disabledNames = state.disabledNames,
        )
        _limits.value = McpLimits.fromJson(state.limits)
    }

    /** PUT replaces the tenant layer only; platform baseline rows are never part of its body. */
    private fun tenantPayload(): List<LyfclawMcpServer> =
        _servers.value.filter { it.source == MCP_SOURCE_TENANT }

    private fun failureMessage(throwable: Throwable): String =
        throwable.message ?: throwable::class.simpleName ?: "Failed"
}
