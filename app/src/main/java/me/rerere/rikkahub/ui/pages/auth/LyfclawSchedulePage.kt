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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import me.rerere.hugeicons.stroke.History
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawChatService.LyfclawScheduleRun
import me.rerere.rikkahub.service.LyfclawChatService.LyfclawScheduleTask
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 定时任务面（2026-12-07 三轮对比 P1）：列表 + 启停 + run 历史。
 *
 * 「移动端看 + 简单操作，创建/编辑回 config / web」——mobile 不做编辑器
 * （cron 表达式在手机上编辑体验差，且 create/update 字段多）。
 * 端点（list/toggle/runs）均已存在且服务端按归属过滤。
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
            )
        },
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
                    "暂无定时任务。可在 web 端或配置里创建。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(tasks!!, key = { it.id }) { task ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { runsFor = task }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    task.name.ifBlank { task.id },
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    "${task.expr.ifBlank { task.runAt }} · ${task.botLabel}" +
                                        (if (task.message.isBlank()) "" else " · ${task.message.take(24)}"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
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
                                checked = task.enabled,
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
    }

    if (runsFor != null) {
        ScheduleRunsSheet(
            task = runsFor!!,
            onDismiss = { runsFor = null },
        )
    }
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
                "运行记录 · ${task.name.ifBlank { task.id }}",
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
                                fmtT(fmt, run.startedAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        run.result.takeIf { it.isNotBlank() }?.let {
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
