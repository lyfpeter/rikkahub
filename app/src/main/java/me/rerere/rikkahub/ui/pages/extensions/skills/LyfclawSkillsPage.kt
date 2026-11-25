package me.rerere.rikkahub.ui.pages.extensions.skills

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
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawSkill
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

/**
 * lyfclaw 模式的技能页：技能全在云端。
 *
 * 只显示后端 `/api/tenant/skills` 里归属当前 bot 的技能（以及全平台内置技能），
 * 启停 / 删除 / 安装都由后端执行。
 */
@Composable
fun LyfclawSkillsPage() {
    val vm = koinViewModel<LyfclawSkillsVM>()
    val skills by vm.skills.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val toaster = LocalToaster.current
    var showInstall by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<LyfclawSkill?>(null) }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.skills_page_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showInstall = true }) {
                Icon(HugeIcons.Add01, contentDescription = null)
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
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
            if (loading) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularWavyProgressIndicator()
                    }
                }
            } else if (skills.isEmpty()) {
                item {
                    ExtensionEmptyState(
                        message = stringResource(R.string.skills_page_empty_title),
                        description = stringResource(R.string.skills_page_empty_hint),
                        icon = HugeIcons.Puzzle,
                    )
                }
            }

            items(skills, key = { it.name }) { skill ->
                LyfclawSkillCard(
                    skill = skill,
                    onToggle = { enabled ->
                        vm.setEnabled(skill, enabled) { err ->
                            err?.let { toaster.show(it) }
                        }
                    },
                    onDelete = { deleteTarget = skill },
                )
            }
        }
    }

    if (showInstall) {
        InstallSkillDialog(
            onDismiss = { showInstall = false },
            onConfirm = { source, packageId ->
                showInstall = false
                vm.install(source, packageId) { err ->
                    if (err != null) toaster.show(err)
                }
            },
        )
    }

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.skills_page_delete_title),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            deleteTarget?.let { vm.remove(it) { err -> err?.let { e -> toaster.show(e) } } }
            deleteTarget = null
        },
        onDismiss = { deleteTarget = null },
    ) {
        Text(stringResource(R.string.skills_page_delete_message, deleteTarget?.name ?: ""))
    }
}

@Composable
private fun LyfclawSkillCard(
    skill: LyfclawSkill,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val builtin = skill.bot.isBlank()
    CardGroup {
        item(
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
                Text(
                    text = skill.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // 内置技能恒启用、只读
                    if (!builtin) {
                        ItemActionMenu(
                            actions = listOf(
                                ItemAction(
                                    text = stringResource(R.string.delete),
                                    icon = HugeIcons.Delete01,
                                    destructive = true,
                                    onClick = onDelete,
                                ),
                            ),
                        )
                        Switch(checked = skill.enabled, onCheckedChange = onToggle)
                    }
                }
            },
        )
    }
}

@Composable
private fun InstallSkillDialog(
    onDismiss: () -> Unit,
    onConfirm: (source: String, packageId: String) -> Unit,
) {
    var source by rememberSaveable { mutableStateOf("") }
    var packageId by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = packageId,
                    onValueChange = { packageId = it },
                    label = { Text(stringResource(R.string.lyfclaw_skills_install_package_id)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(source.trim(), packageId.trim()) },
                enabled = source.isNotBlank(),
            ) {
                Text(stringResource(R.string.skills_page_import_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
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
                val botLabel = resolveBotLabel()
                capabilitiesClient.fetchSkills().filter { it.bot.isBlank() || it.bot == botLabel }
            }.onSuccess {
                _skills.value = it
            }.onFailure {
                _skills.value = emptyList()
            }
            _loading.value = false
        }
    }

    fun setEnabled(skill: LyfclawSkill, enabled: Boolean, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.setSkillEnabled(botLabel, skill.name, enabled)
            }.onSuccess { onResult(null) }
                .onFailure { onResult(it.message ?: "Failed") }
            refresh()
        }
    }

    fun remove(skill: LyfclawSkill, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.removeSkill(botLabel, skill.name)
            }.onSuccess { onResult(null) }
                .onFailure { onResult(it.message ?: "Failed") }
            refresh()
        }
    }

    fun install(source: String, packageId: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val botLabel = resolveBotLabel() ?: error("No bot configured")
                capabilitiesClient.installSkill(botLabel, source, packageId.ifBlank { null })
            }.onSuccess { onResult(null) }
                .onFailure { onResult(it.message ?: "Failed") }
            refresh()
        }
    }
}