package me.rerere.rikkahub.ui.pages.extensions.skills

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawSkill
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
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

/**
 * lyfclaw 模式的技能页：技能全在云端。
 *
 * 只显示后端 `/api/tenant/skills` 里归属当前 bot 的技能（以及全平台内置技能），
 * 搜索 / 筛选 / 分组只在前端进行；启停 / 删除 / 安装都由后端执行。
 */
@Composable
fun LyfclawSkillsPage() {
    val vm = koinViewModel<LyfclawSkillsVM>()
    val skills by vm.skills.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val busySkillName by vm.busySkillName.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current

    var showInstall by rememberSaveable { mutableStateOf(false) }
    var installSubmitting by remember { mutableStateOf(false) }
    var installError by remember { mutableStateOf<String?>(null) }
    var detailTarget by remember { mutableStateOf<LyfclawSkill?>(null) }
    var detailError by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<LyfclawSkill?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(LyfclawSkillFilter.All) }

    val counts = remember(skills) { countsByFilter(skills) }
    val filteredSkills = remember(skills, searchQuery, filter) {
        applyFilter(skills, searchQuery, filter)
    }
    val groupedSkills = remember(filteredSkills) { groupSkills(filteredSkills) }
    val detailSkill = detailTarget?.let { target ->
        skills.firstOrNull { it.name == target.name } ?: target
    }

    LyfclawCapabilityScaffold(
        title = stringResource(R.string.home_discover_skills),
        subtitle = stringResource(R.string.lyfclaw_capability_skills_subtitle),
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    installError = null
                    installSubmitting = false
                    showInstall = true
                },
            ) {
                Icon(HugeIcons.Add01, contentDescription = null)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 16.dp + 72.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                loading && skills.isEmpty() -> {
                    item {
                        LyfclawCapabilityLoading(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        )
                    }
                }

                error != null && skills.isEmpty() -> {
                    item {
                        LyfclawCapabilityError(
                            message = error.orEmpty(),
                            onRetry = vm::refresh,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                skills.isEmpty() -> {
                    item {
                        LyfclawCapabilityEmpty(
                            title = stringResource(R.string.lyfclaw_skills_empty_title),
                            description = stringResource(R.string.lyfclaw_skills_empty_description),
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
                        TextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(stringResource(R.string.skills_page_search_placeholder)) },
                            leadingIcon = {
                                Icon(HugeIcons.Search01, contentDescription = null)
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(
                                            HugeIcons.Cancel01,
                                            contentDescription = stringResource(R.string.skills_page_clear_search),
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
                    item(key = "filters") {
                        FilterChipsRow(
                            filter = filter,
                            counts = counts,
                            onFilterChange = { filter = it },
                        )
                    }
                    if (filteredSkills.isEmpty()) {
                        item(key = "no_result") {
                            SearchNoResult()
                        }
                    }
                    groupedSkills.forEach { (group, groupSkills) ->
                        item(key = "group_${group.name}") {
                            SkillGroupHeader(group)
                        }
                        items(groupSkills, key = { skill -> "${group.name}_${skill.name}" }) { skill ->
                            LyfclawSkillCard(
                                skill = skill,
                                busy = busySkillName == skill.name,
                                onClick = {
                                    detailError = null
                                    detailTarget = skill
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showInstall) {
        InstallSkillDialog(
            submitting = installSubmitting,
            error = installError,
            onDismiss = {
                if (!installSubmitting) {
                    showInstall = false
                    installError = null
                }
            },
            onConfirm = { source, packageId ->
                installSubmitting = true
                installError = null
                vm.install(source, packageId) { err ->
                    installSubmitting = false
                    if (err != null) {
                        installError = err
                        toaster.show(err)
                    } else {
                        showInstall = false
                    }
                }
            },
        )
    }

    detailSkill?.let { skill ->
        LyfclawSkillDetailSheet(
            skill = skill,
            busy = busySkillName == skill.name,
            error = detailError,
            onDismiss = { detailTarget = null },
            onToggle = { enabled ->
                vm.setEnabled(skill, enabled) { err ->
                    detailError = err
                    err?.let { toaster.show(it) }
                }
            },
            onDelete = { deleteTarget = skill },
        )
    }

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.skills_page_delete_title),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            val target = deleteTarget
            deleteTarget = null
            if (target != null && busySkillName != target.name) {
                vm.remove(target) { err ->
                    detailError = err
                    if (err == null) {
                        detailTarget = null
                    } else {
                        toaster.show(err)
                    }
                }
            }
        },
        onDismiss = { deleteTarget = null },
    ) {
        Text(stringResource(R.string.skills_page_delete_message, deleteTarget?.name ?: ""))
    }
}

@Composable
private fun FilterChipsRow(
    filter: LyfclawSkillFilter,
    counts: Map<LyfclawSkillFilter, Int>,
    onFilterChange: (LyfclawSkillFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LyfclawSkillFilter.values().forEach { item ->
            FilterChip(
                selected = filter == item,
                onClick = { onFilterChange(item) },
                label = {
                    Text(
                        stringResource(
                            R.string.lyfclaw_skills_filter_count,
                            stringResource(filterLabelRes(item)),
                            counts[item] ?: 0,
                        ),
                    )
                },
            )
        }
    }
}

@Composable
private fun SkillGroupHeader(group: LyfclawSkillGroup) {
    Text(
        text = stringResource(
            when (group) {
                LyfclawSkillGroup.PlatformBuiltIn -> R.string.lyfclaw_skills_group_platform_builtin
                LyfclawSkillGroup.Installed -> R.string.lyfclaw_skills_group_installed
            },
        ),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, start = 4.dp),
    )
}

@Composable
private fun SearchNoResult() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.skills_page_search_no_result),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.lyfclaw_skills_search_no_result_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LyfclawSkillCard(
    skill: LyfclawSkill,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val builtin = skill.bot.isBlank()
    CardGroup {
        item(
            onClick = onClick,
            leadingContent = { CardGroupIcon(HugeIcons.Puzzle) },
            headlineContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = skill.name,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (builtin) {
                        Tag { Text(stringResource(R.string.skills_page_builtin_tag)) }
                    } else if (skill.origin == "self-evolution") {
                        Tag { Text(stringResource(R.string.lyfclaw_skills_self_evolution_tag)) }
                    }
                }
            },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (skill.description.isNotBlank()) {
                        Text(
                            text = skill.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (skill.source.isNotBlank()) {
                        Text(
                            text = skill.source,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            trailingContent = {
                if (busy) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                } else {
                    LyfclawSkillStatusTag(statusOf(skill))
                }
            },
        )
    }
}

@Composable
private fun LyfclawSkillDetailSheet(
    skill: LyfclawSkill,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val builtin = skill.bot.isBlank()
    val emptyValue = stringResource(R.string.lyfclaw_skills_detail_empty_value)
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
                    text = skill.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                LyfclawSkillStatusTag(statusOf(skill))
            }
            Text(
                text = skill.description.ifBlank { emptyValue },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailRow(
                    label = stringResource(R.string.lyfclaw_skills_detail_source),
                    value = skill.source,
                )
                DetailRow(
                    label = stringResource(R.string.lyfclaw_skills_detail_origin),
                    value = skill.origin,
                )
                DetailRow(
                    label = stringResource(R.string.lyfclaw_skills_detail_bot),
                    value = skill.bot,
                )
                DetailRow(
                    label = stringResource(R.string.lyfclaw_skills_detail_status),
                    value = stringResource(statusLabelRes(statusOf(skill))),
                )
            }
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.lyfclaw_skills_action_in_progress),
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
            if (builtin) {
                Text(
                    text = stringResource(R.string.lyfclaw_skills_builtin_readonly),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FilledTonalButton(
                    onClick = { onToggle(!skill.enabled) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            if (skill.enabled) {
                                R.string.lyfclaw_skills_action_disable
                            } else {
                                R.string.lyfclaw_skills_action_enable
                            },
                        ),
                    )
                }
                TextButton(
                    onClick = onDelete,
                    enabled = !busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(HugeIcons.Delete01, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.delete),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val emptyValue = stringResource(R.string.lyfclaw_skills_detail_empty_value)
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
            text = value.ifBlank { emptyValue },
            modifier = Modifier.weight(0.65f),
            style = MaterialTheme.typography.bodyMedium,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LyfclawSkillStatusTag(status: LyfclawSkillStatus) {
    val type = when (status) {
        LyfclawSkillStatus.Enabled -> TagType.SUCCESS
        LyfclawSkillStatus.NeedsSetup -> TagType.WARNING
        LyfclawSkillStatus.Disabled -> TagType.DEFAULT
    }
    Tag(type = type) {
        Text(stringResource(statusLabelRes(status)))
    }
}

@StringRes
private fun filterLabelRes(filter: LyfclawSkillFilter): Int = when (filter) {
    LyfclawSkillFilter.All -> R.string.lyfclaw_skills_filter_all
    LyfclawSkillFilter.Enabled -> R.string.lyfclaw_skills_filter_enabled
    LyfclawSkillFilter.NeedsSetup -> R.string.lyfclaw_skills_filter_needs_setup
    LyfclawSkillFilter.Disabled -> R.string.lyfclaw_skills_filter_disabled
}

@StringRes
private fun statusLabelRes(status: LyfclawSkillStatus): Int = when (status) {
    LyfclawSkillStatus.Enabled -> R.string.lyfclaw_skills_status_enabled
    LyfclawSkillStatus.NeedsSetup -> R.string.lyfclaw_skills_status_needs_setup
    LyfclawSkillStatus.Disabled -> R.string.lyfclaw_skills_status_disabled
}

@Composable
private fun InstallSkillDialog(
    submitting: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (source: String, packageId: String) -> Unit,
) {
    var source by rememberSaveable { mutableStateOf("") }
    var packageId by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text(stringResource(R.string.lyfclaw_skills_install_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.lyfclaw_skills_install_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = source,
                    onValueChange = { source = it },
                    label = { Text(stringResource(R.string.lyfclaw_skills_install_source)) },
                    placeholder = { Text("clawhub:<slug> / builtin:<id> / https://github.com/...") },
                    singleLine = true,
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = packageId,
                    onValueChange = { packageId = it },
                    label = { Text(stringResource(R.string.lyfclaw_skills_install_package_id)) },
                    singleLine = true,
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Text(
                        text = stringResource(R.string.lyfclaw_skills_install_failed, error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (submitting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.lyfclaw_skills_action_in_progress),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(source.trim(), packageId.trim()) },
                enabled = source.isNotBlank() && !submitting,
            ) {
                Text(stringResource(R.string.skills_page_import_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !submitting) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

class LyfclawSkillsVM(
    private val settingsStore: SettingsStore,
    private val capabilitiesClient: LyfclawCapabilitiesClient,
    private val chatService: LyfclawChatService,
) : ViewModel() {

    private val _skills = MutableStateFlow<List<LyfclawSkill>>(emptyList())
    val skills = _skills.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _busySkillName = MutableStateFlow<String?>(null)
    val busySkillName = _busySkillName.asStateFlow()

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
                val botLabel = resolveBotLabel()
                capabilitiesClient.fetchSkills().filter { it.bot.isBlank() || it.bot == botLabel }
            }.onSuccess { loaded ->
                _skills.value = loaded
            }.onFailure { throwable ->
                _error.value = throwable.message
                    ?: throwable::class.simpleName
                    ?: "Failed to load skills"
            }
            _loading.value = false
        }
    }

    fun setEnabled(skill: LyfclawSkill, enabled: Boolean, onResult: (String?) -> Unit) {
        runSkillAction(skill, onResult) { botLabel ->
            capabilitiesClient.setSkillEnabled(botLabel, skill.name, enabled)
        }
    }

    fun remove(skill: LyfclawSkill, onResult: (String?) -> Unit) {
        runSkillAction(skill, onResult) { botLabel ->
            capabilitiesClient.removeSkill(botLabel, skill.name)
        }
    }

    fun install(source: String, packageId: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.installSkill(botLabel, source, packageId.ifBlank { null })
            }.onSuccess {
                onResult(null)
                refresh()
            }.onFailure {
                onResult(it.message ?: "Failed")
            }
        }
    }

    private fun runSkillAction(
        skill: LyfclawSkill,
        onResult: (String?) -> Unit,
        action: suspend (botLabel: String) -> Unit,
    ) {
        viewModelScope.launch {
            _busySkillName.value = skill.name
            var succeeded = false
            try {
                runCatching {
                    val botLabel = resolveBotLabel() ?: error("No bot configured")
                    action(botLabel)
                }.onSuccess {
                    succeeded = true
                    onResult(null)
                }.onFailure {
                    onResult(it.message ?: "Failed")
                }
            } finally {
                _busySkillName.value = null
            }
            if (succeeded) {
                refresh()
            }
        }
    }
}
