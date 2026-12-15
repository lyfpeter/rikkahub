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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Edit02
import me.rerere.hugeicons.stroke.History
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawScheduleRun
import me.rerere.rikkahub.service.LyfclawScheduleTask
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 定时任务面（2026-12-07 三轮对比 P1；R18 补增删改）：列表 + 启停 + run 历史 + 创建/改名/删除。
 *
 * 移动端保持轻交互：创建只暴露 cron/message/name 三字段（cron 表达式 + 提示词），
 * 复杂字段（skills/delivery_targets/session_policy）仍回 config / web 管理。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyfclawSchedulePage(
    onBack: () -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    val scope = rememberCoroutineScope()
    var refreshKey by remember { mutableStateOf(0) }
    var toggling by remember { mutableStateOf<String?>(null) }
    var runsFor by remember { mutableStateOf<LyfclawScheduleTask?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var renameFor by remember { mutableStateOf<LyfclawScheduleTask?>(null) }
    var deleteFor by remember { mutableStateOf<LyfclawScheduleTask?>(null) }
    var busy by remember { mutableStateOf(false) }
    var snack by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(snack) {
        val message = snack ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        snack = null
    }

    val tasks by produceState(
        initialValue = null as List<LyfclawScheduleTask>?,
        key1 = refreshKey,
    ) {
        value = runCatching { lyfclawChatService.listScheduleTasks() }.getOrNull()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("定时任务") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(HugeIcons.ArrowLeft01, "Back") }
                },
                actions = {
                    IconButton(onClick = { showCreate = true }) {
                        Icon(HugeIcons.Add01, "新建定时任务")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { padding ->
        when {
            tasks == null -> Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { CircularProgressIndicator() }
            tasks!!.isEmpty() -> Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
            ) {
                Text(
                    "暂无定时任务。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(tasks!!, key = { it.id }) { task ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { runsFor = task }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                (task.name ?: "").ifBlank { task.id },
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                "${(task.expr ?: "").ifBlank { task.runAt ?: "" }} · ${task.botLabel ?: ""}" +
                                    (if ((task.message ?: "").isBlank()) "" else " · ${(task.message ?: "").take(24)}"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        IconButton(onClick = { renameFor = task }) {
                            Icon(
                                HugeIcons.Edit02, "Rename",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { deleteFor = task }) {
                            Icon(
                                HugeIcons.Delete01, "Delete",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { runsFor = task }) {
                            Icon(
                                HugeIcons.History, "Run history",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Switch(
                            checked = (task.enabled ?: 1) != 0,
                            enabled = toggling == null,
                            onCheckedChange = { want ->
                                toggling = task.id
                                scope.launch {
                                    runCatching {
                                        lyfclawChatService.toggleScheduleTask(task.id, want)
                                    }.onSuccess { refreshKey++ }
                                    toggling = null
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (runsFor != null) {
        ScheduleRunsSheet(
            task = runsFor!!,
            onDismiss = { runsFor = null },
        )
    }

    if (showCreate) {
        ScheduleCreateDialog(
            busy = busy,
            onDismiss = { showCreate = false },
            onSubmit = { botLabel, name, cron, message ->
                busy = true
                scope.launch {
                    runCatching {
                        lyfclawChatService.createScheduleTask(
                            botLabel = botLabel, name = name, cronExpr = cron, message = message,
                        )
                    }.onSuccess {
                        showCreate = false
                        refreshKey++
                        snack = "已创建"
                    }.onFailure { snack = "创建失败：${it.message?.take(80)}" }
                    busy = false
                }
            },
        )
    }

    if (renameFor != null) {
        ScheduleRenameDialog(
            initial = (renameFor!!.name ?: "").ifBlank { renameFor!!.id },
            busy = busy,
            onDismiss = { renameFor = null },
            onSubmit = { newName ->
                val task = renameFor!!
                busy = true
                scope.launch {
                    runCatching {
                        lyfclawChatService.updateScheduleTask(task.id, name = newName)
                    }.onSuccess {
                        renameFor = null
                        refreshKey++
                        snack = "已重命名"
                    }.onFailure { snack = "重命名失败：${it.message?.take(80)}" }
                    busy = false
                }
            },
        )
    }

    if (deleteFor != null) {
        val task = deleteFor!!
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            title = { Text("删除定时任务") },
            text = { Text("删除「${(task.name ?: "").ifBlank { task.id }}」？不可恢复。") },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            runCatching { lyfclawChatService.removeScheduleTask(task.id) }
                                .onSuccess {
                                    deleteFor = null
                                    refreshKey++
                                    snack = "已删除"
                                }
                                .onFailure { snack = "删除失败：${it.message?.take(80)}" }
                            busy = false
                        }
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text("取消") } },
        )
    }
}

/** 创建任务（极简三字段：bot / cron+提示词 / 名称）。 */
@Composable
private fun ScheduleCreateDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (botLabel: String, name: String, cron: String, message: String) -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    val settingsStore: me.rerere.rikkahub.data.datastore.SettingsStore = koinInject()
    val defaultBot = settingsStore.settingsFlow.value.lyfclawBotLabel
    var botLabel by remember { mutableStateOf(defaultBot) }
    var name by remember { mutableStateOf("") }
    var cron by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建定时任务") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = botLabel, onValueChange = { botLabel = it },
                    label = { Text("Bot") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("名称（可选）") }, singleLine = true,
                )
                OutlinedTextField(
                    value = cron, onValueChange = { cron = it },
                    label = { Text("cron 表达式（如 0 9 * * *）") }, singleLine = true,
                )
                OutlinedTextField(
                    value = message, onValueChange = { message = it },
                    label = { Text("到点提示词") }, minLines = 2,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && botLabel.isNotBlank() && cron.isNotBlank() && message.isNotBlank(),
                onClick = { onSubmit(botLabel.trim(), name.trim(), cron.trim(), message.trim()) },
            ) { Text("创建") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 重命名任务（单字段）。 */
@Composable
private fun ScheduleRenameDialog(
    initial: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名任务") },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it },
                label = { Text("名称") }, singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                enabled = !busy && name.isNotBlank(),
                onClick = { onSubmit(name.trim()) },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 单任务 run 历史（最近 20 条）：状态 + 起止时间 + 结果摘要。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleRunsSheet(
    task: LyfclawScheduleTask,
    onDismiss: () -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    val runs by produceState(initialValue = null as List<LyfclawScheduleRun>?, key1 = task.id) {
        value = runCatching { lyfclawChatService.listScheduleRuns(task.id, limit = 20) }
            .getOrDefault(emptyList())
    }
    val fmt = remember {
        DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "运行记录 · ${(task.name ?: "").ifBlank { task.id }}",
                style = MaterialTheme.typography.titleMedium,
            )
            when {
                runs == null -> CircularProgressIndicator(modifier = Modifier.size(24.dp))
                runs!!.isEmpty() -> runSheetEmpty()
                else -> runs!!.forEach { run ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when (run.status) {
                                    "success", "delivered" -> "✓ ${run.status}"
                                    "running" -> "… running"
                                    else -> "✕ ${run.status}"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = when (run.status) {
                                    "success", "delivered" -> MaterialTheme.colorScheme.primary
                                    "running" -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.error
                                },
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                fmtT(fmt, run.startedAt ?: 0.0),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        (run.result ?: "").takeIf { it.isNotBlank() }?.let {
                            Text(
                                it.take(120),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun runSheetEmpty() {
    Text(
        "还没有运行记录",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun fmtT(fmt: DateTimeFormatter, epoch: Double): String =
    if (epoch <= 0) "—" else runCatching {
        fmt.format(Instant.ofEpochSecond(epoch.toLong()))
    }.getOrDefault("—")
