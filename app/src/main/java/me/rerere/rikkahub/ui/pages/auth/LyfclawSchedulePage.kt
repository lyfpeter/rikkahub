package me.rerere.rikkahub.ui.pages.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.History
import me.rerere.hugeicons.stroke.Setting07
import me.rerere.rikkahub.R
import me.rerere.rikkahub.service.LyfclawScheduleRun
import me.rerere.rikkahub.service.LyfclawScheduleTask
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityEmpty
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityError
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityLoading
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityScaffold
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel
import java.time.DayOfWeek

/**
 * Automations page: a task list plus a single detail sheet with History/Settings tabs.
 *
 * All state is owned by [LyfclawScheduleVM]; every write goes through the existing
 * `/api/tenant/schedule` endpoints and refreshes the list on success. Complex fields
 * (skills, delivery targets, session policy, scripts) stay in the web console.
 */
@Composable
fun LyfclawSchedulePage(
    onBack: () -> Unit,
) {
    val vm = koinViewModel<LyfclawScheduleVM>()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val busyTaskId by vm.busyTaskId.collectAsStateWithLifecycle()
    val busyCreate by vm.busyCreate.collectAsStateWithLifecycle()
    val selectedTask by vm.selectedTask.collectAsStateWithLifecycle()
    val runsState by vm.runsState.collectAsStateWithLifecycle()

    var taskFilterName by rememberSaveable { mutableStateOf(ScheduleTaskFilter.All.name) }
    val taskFilter = ScheduleTaskFilter.valueOf(taskFilterName)
    val taskSummary = remember(tasks) { scheduleTaskSummary(tasks) }
    val filteredTasks = remember(tasks, taskFilter) { filterScheduleTasks(tasks, taskFilter) }

    var showCreate by rememberSaveable { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<LyfclawScheduleTask?>(null) }
    var disableTarget by remember { mutableStateOf<LyfclawScheduleTask?>(null) }
    var sheetError by remember { mutableStateOf<String?>(null) }
    var snack by remember { mutableStateOf<String?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val errorFormat = stringResource(R.string.lyfclaw_schedule_error)
    val createdMessage = stringResource(R.string.lyfclaw_schedule_created)
    val updatedMessage = stringResource(R.string.lyfclaw_schedule_updated)
    val deletedMessage = stringResource(R.string.lyfclaw_schedule_delete_done)

    LaunchedEffect(snack) {
        val message = snack ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        snack = null
    }

    val detailTask = selectedTask?.let { selected ->
        tasks.firstOrNull { it.id == selected.id } ?: selected
    }
    val detailRuns = runsState?.takeIf { state -> state.taskId == detailTask?.id }

    LyfclawCapabilityScaffold(
        title = stringResource(R.string.home_discover_automations),
        subtitle = stringResource(R.string.lyfclaw_capability_automations_subtitle),
        onBack = onBack,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    createError = null
                    showCreate = true
                },
                icon = { Icon(HugeIcons.Add01, contentDescription = null) },
                text = { Text(stringResource(R.string.lyfclaw_schedule_create)) },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { padding ->
        when {
            loading && tasks.isEmpty() && error == null -> LyfclawCapabilityLoading(
                modifier = Modifier.fillMaxSize().padding(padding),
            )

            error != null && tasks.isEmpty() -> LyfclawCapabilityError(
                message = error.orEmpty(),
                onRetry = vm::refresh,
                modifier = Modifier.fillMaxSize().padding(padding),
            )

            tasks.isEmpty() -> LyfclawCapabilityEmpty(
                icon = HugeIcons.Calendar03,
                title = stringResource(R.string.lyfclaw_capability_automations_empty_title),
                modifier = Modifier.fillMaxSize().padding(padding),
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = padding + PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (error != null) {
                    item(key = "load_error") {
                        LyfclawCapabilityError(
                            message = error.orEmpty(),
                            onRetry = vm::refresh,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (loading) {
                    item(key = "refreshing") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                            Text(
                                text = stringResource(R.string.lyfclaw_schedule_action_in_progress),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item(key = "summary") {
                    ScheduleSummarySection(
                        summary = taskSummary,
                        selected = taskFilter,
                        onSelect = { taskFilterName = it.name },
                    )
                }
                if (filteredTasks.isEmpty()) {
                    item(key = "filter_empty") {
                        Text(
                            text = stringResource(R.string.lyfclaw_schedule_filter_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
                items(filteredTasks, key = { task -> task.id }) { task ->
                    ScheduleTaskCard(
                        task = task,
                        busy = busyTaskId == task.id,
                        onClick = {
                            sheetError = null
                            vm.selectTask(task)
                        },
                        onToggle = { enabled ->
                            if (enabled) {
                                vm.toggle(task, true) { failure ->
                                    failure?.let { snack = errorFormat.format(it) }
                                }
                            } else {
                                disableTarget = task
                            }
                        },
                    )
                }
            }
        }
    }

    if (detailTask != null) {
        LyfclawScheduleDetailSheet(
            task = detailTask,
            busy = busyTaskId == detailTask.id,
            runsState = detailRuns,
            error = sheetError,
            onDismiss = {
                if (busyTaskId == null) {
                    sheetError = null
                    vm.clearSelection()
                }
            },
            onToggle = { enabled ->
                if (enabled) {
                    vm.toggle(detailTask, true) { failure ->
                        failure?.let { sheetError = errorFormat.format(it) }
                    }
                } else {
                    disableTarget = detailTask
                }
            },
            onRetryRuns = { vm.loadRuns(detailTask.id) },
            onSave = { edit ->
                val hasChanges = edit.name != null ||
                    edit.cronExpr != null ||
                    edit.runAt != null ||
                    edit.message != null
                if (hasChanges) {
                    sheetError = null
                    vm.update(
                        taskId = detailTask.id,
                        name = edit.name,
                        cronExpr = edit.cronExpr,
                        runAt = edit.runAt,
                        message = edit.message,
                    ) { failure ->
                        if (failure == null) {
                            snack = updatedMessage
                        } else {
                            sheetError = errorFormat.format(failure)
                        }
                    }
                }
            },
            onDelete = { deleteTarget = detailTask },
        )
    }

    if (showCreate) {
        val initialBotLabel = remember { vm.defaultBotLabel() }
        ScheduleCreateDialog(
            initialBotLabel = initialBotLabel,
            busy = busyCreate,
            error = createError,
            onDismiss = {
                if (!busyCreate) {
                    createError = null
                    showCreate = false
                }
            },
            onSubmit = { botLabel, name, cron, message ->
                vm.create(botLabel, name, cron, message) { failure ->
                    if (failure == null) {
                        createError = null
                        showCreate = false
                        snack = createdMessage
                    } else {
                        createError = errorFormat.format(failure)
                    }
                }
            },
        )
    }

    if (disableTarget != null) {
        val target = disableTarget!!
        AlertDialog(
            onDismissRequest = { disableTarget = null },
            title = { Text(stringResource(R.string.lyfclaw_schedule_disable_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.lyfclaw_schedule_disable_text,
                        scheduleDisplayName(target),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = busyTaskId == null,
                    onClick = {
                        vm.toggle(target, false) { failure ->
                            failure?.let { sheetError = errorFormat.format(it) }
                        }
                        disableTarget = null
                    },
                ) {
                    Text(stringResource(R.string.lyfclaw_schedule_disable_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { disableTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (deleteTarget != null) {
        val target = deleteTarget!!
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.lyfclaw_schedule_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.lyfclaw_schedule_delete_text,
                        scheduleDisplayName(target),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = busyTaskId == null,
                    onClick = {
                        vm.remove(target) { failure ->
                            if (failure == null) {
                                sheetError = null
                                snack = deletedMessage
                            } else {
                                sheetError = errorFormat.format(failure)
                            }
                            deleteTarget = null
                        }
                    },
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun scheduleDisplayName(task: LyfclawScheduleTask): String {
    val unnamed = stringResource(R.string.lyfclaw_schedule_unnamed)
    return task.name?.takeIf { it.isNotBlank() } ?: task.id.ifBlank { unnamed }
}

@Composable
private fun ScheduleTaskCard(
    task: LyfclawScheduleTask,
    busy: Boolean,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val enabled = isScheduleEnabled(task)
    CardGroup {
        item(
            onClick = onClick,
            leadingContent = { CardGroupIcon(HugeIcons.Calendar03) },
            headlineContent = {
                Text(
                    text = scheduleDisplayName(task),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = scheduleText(describeSchedule(task)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.lyfclaw_schedule_next_run,
                            nextRunLabel(task.nextRun),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            trailingContent = {
                if (busy) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(20.dp))
                } else {
                    Switch(
                        checked = enabled,
                        onCheckedChange = onToggle,
                    )
                }
            },
        )
    }
}

@Composable
private fun ScheduleSummarySection(
    summary: ScheduleTaskSummary,
    selected: ScheduleTaskFilter,
    onSelect: (ScheduleTaskFilter) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                ScheduleMetric(
                    label = stringResource(R.string.lyfclaw_schedule_summary_total),
                    value = summary.total.toString(),
                    modifier = Modifier.weight(1f),
                )
                ScheduleMetric(
                    label = stringResource(R.string.lyfclaw_schedule_summary_active),
                    value = summary.active.toString(),
                    modifier = Modifier.weight(1f),
                )
                ScheduleMetric(
                    label = stringResource(R.string.lyfclaw_schedule_summary_paused),
                    value = summary.paused.toString(),
                    modifier = Modifier.weight(1f),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScheduleFilterChip(
                    label = stringResource(R.string.lyfclaw_schedule_filter_all, summary.total),
                    selected = selected == ScheduleTaskFilter.All,
                    onClick = { onSelect(ScheduleTaskFilter.All) },
                )
                ScheduleFilterChip(
                    label = stringResource(R.string.lyfclaw_schedule_filter_active, summary.active),
                    selected = selected == ScheduleTaskFilter.Active,
                    onClick = { onSelect(ScheduleTaskFilter.Active) },
                )
                ScheduleFilterChip(
                    label = stringResource(R.string.lyfclaw_schedule_filter_paused, summary.paused),
                    selected = selected == ScheduleTaskFilter.Paused,
                    onClick = { onSelect(ScheduleTaskFilter.Paused) },
                )
            }
        }
    }
}

@Composable
private fun ScheduleMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = value, style = MaterialTheme.typography.titleLarge)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ScheduleFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
    )
}

internal data class ScheduleEdit(
    val name: String?,
    val cronExpr: String?,
    val runAt: String?,
    val message: String?,
)

/**
 * Build the update delta for Settings.
 *
 * A changed name is sent even when empty so the user can clear it. When only the message changes
 * we also carry the current name: the update endpoint otherwise falls back to the message prefix,
 * which would silently rename an explicitly named task.
 */
internal fun buildScheduleEdit(
    task: LyfclawScheduleTask,
    isRunAt: Boolean,
    nameValue: String,
    scheduleValue: String,
    messageValue: String,
): ScheduleEdit {
    val name = nameValue.trim()
    val schedule = scheduleValue.trim()
    val message = messageValue.trim()
    val originalName = task.name.orEmpty()
    val originalSchedule = if (isRunAt) task.runAt.orEmpty() else task.expr.orEmpty()
    val messageChanged = message != task.message.orEmpty()
    return ScheduleEdit(
        name = name.takeIf { it != originalName || messageChanged },
        cronExpr = if (!isRunAt) schedule.takeIf { it != originalSchedule } else null,
        runAt = if (isRunAt) schedule.takeIf { it != originalSchedule } else null,
        message = message.takeIf { messageChanged },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyfclawScheduleDetailSheet(
    task: LyfclawScheduleTask,
    busy: Boolean,
    runsState: ScheduleRunsState?,
    error: String?,
    onDismiss: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRetryRuns: () -> Unit,
    onSave: (ScheduleEdit) -> Unit,
    onDelete: () -> Unit,
) {
    val enabled = isScheduleEnabled(task)
    val isRunAt = !task.runAt.isNullOrBlank() || task.taskType == "run_at"
    val description = describeSchedule(task)
    var tab by rememberSaveable { mutableStateOf(0) }

    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = scheduleDisplayName(task),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (busy) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(20.dp))
                } else {
                    Switch(checked = enabled, onCheckedChange = onToggle)
                }
            }

            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    text = { Text(stringResource(R.string.lyfclaw_schedule_tab_history)) },
                    icon = { Icon(HugeIcons.History, contentDescription = null) },
                )
                Tab(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    text = { Text(stringResource(R.string.lyfclaw_schedule_tab_settings)) },
                    icon = { Icon(HugeIcons.Setting07, contentDescription = null) },
                )
            }

            if (tab == 0) {
                ScheduleHistoryTab(
                    task = task,
                    description = description,
                    runsState = runsState,
                    onRetryRuns = onRetryRuns,
                )
            } else {
                ScheduleSettingsTab(
                    task = task,
                    isRunAt = isRunAt,
                    busy = busy,
                    onSave = onSave,
                )
            }

            TextButton(
                onClick = onDelete,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ScheduleHistoryTab(
    task: LyfclawScheduleTask,
    description: ScheduleDescription,
    runsState: ScheduleRunsState?,
    onRetryRuns: () -> Unit,
) {
    val dash = SCHEDULE_EMPTY_VALUE
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DetailRow(
            label = stringResource(R.string.lyfclaw_schedule_detail_message),
            value = task.message?.takeIf { it.isNotBlank() } ?: dash,
        )
        DetailRow(
            label = stringResource(R.string.lyfclaw_schedule_detail_schedule),
            value = scheduleText(description),
        )
        DetailRow(
            label = stringResource(R.string.lyfclaw_schedule_detail_next_run),
            value = nextRunLabel(task.nextRun),
        )
        DetailRow(
            label = stringResource(R.string.lyfclaw_schedule_detail_bot),
            value = task.botLabel?.takeIf { it.isNotBlank() } ?: dash,
        )
        DetailRow(
            label = stringResource(R.string.lyfclaw_schedule_detail_task_id),
            value = task.id.ifBlank { dash },
        )
        Text(
            text = stringResource(R.string.lyfclaw_schedule_runs_title),
            style = MaterialTheme.typography.titleSmall,
        )
        ScheduleRunsSection(runsState = runsState, onRetryRuns = onRetryRuns)
    }
}

@Composable
private fun ScheduleRunsSection(
    runsState: ScheduleRunsState?,
    onRetryRuns: () -> Unit,
) {
    when {
        runsState == null || (runsState.loading && runsState.runs.isEmpty()) -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.lyfclaw_schedule_action_in_progress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        else -> {
            val runs = runsState.runs
            var runFilterName by rememberSaveable(runsState.taskId) {
                mutableStateOf(ScheduleRunFilter.All.name)
            }
            val runFilter = ScheduleRunFilter.valueOf(runFilterName)
            val runCounts = remember(runs) { scheduleRunCounts(runs) }
            val filteredRuns = remember(runs, runFilter) { filterScheduleRuns(runs, runFilter) }

            if (runsState.loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(16.dp))
                    Text(
                        text = stringResource(R.string.lyfclaw_schedule_action_in_progress),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (runsState.error != null) {
                Text(
                    text = stringResource(R.string.lyfclaw_schedule_runs_error, runsState.error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = onRetryRuns) {
                    Text(stringResource(R.string.lyfclaw_capability_retry))
                }
            }
            if (runs.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScheduleFilterChip(
                        label = stringResource(R.string.lyfclaw_schedule_filter_all, runCounts.getValue(ScheduleRunFilter.All)),
                        selected = runFilter == ScheduleRunFilter.All,
                        onClick = { runFilterName = ScheduleRunFilter.All.name },
                    )
                    ScheduleFilterChip(
                        label = stringResource(
                            R.string.lyfclaw_schedule_run_filter_success,
                            runCounts.getValue(ScheduleRunFilter.Success),
                        ),
                        selected = runFilter == ScheduleRunFilter.Success,
                        onClick = { runFilterName = ScheduleRunFilter.Success.name },
                    )
                    ScheduleFilterChip(
                        label = stringResource(
                            R.string.lyfclaw_schedule_run_filter_problem,
                            runCounts.getValue(ScheduleRunFilter.Problem),
                        ),
                        selected = runFilter == ScheduleRunFilter.Problem,
                        onClick = { runFilterName = ScheduleRunFilter.Problem.name },
                    )
                    ScheduleFilterChip(
                        label = stringResource(
                            R.string.lyfclaw_schedule_run_filter_running,
                            runCounts.getValue(ScheduleRunFilter.Running),
                        ),
                        selected = runFilter == ScheduleRunFilter.Running,
                        onClick = { runFilterName = ScheduleRunFilter.Running.name },
                    )
                }
            }
            if (runs.isEmpty() && runsState.error == null && !runsState.loading) {
                Text(
                    text = stringResource(R.string.lyfclaw_schedule_runs_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (runs.isNotEmpty() && filteredRuns.isEmpty() && runsState.error == null && !runsState.loading) {
                Text(
                    text = stringResource(R.string.lyfclaw_schedule_runs_filter_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            filteredRuns.forEach { run ->
                ScheduleRunRow(run = run)
            }
        }
    }
}

@Composable
private fun ScheduleRunRow(run: LyfclawScheduleRun) {
    val started = formatScheduleTime(run.startedAt)
    val finished = formatScheduleTime(run.finishedAt)
    val timeText = if (finished == SCHEDULE_EMPTY_VALUE) {
        started
    } else {
        stringResource(R.string.lyfclaw_schedule_run_time_range, started, finished)
    }
    val status = scheduleRunStatus(run.status)
    val statusLabel = when (status) {
        ScheduleRunStatus.Success -> stringResource(R.string.lyfclaw_schedule_run_status_success)
        ScheduleRunStatus.Running -> stringResource(R.string.lyfclaw_schedule_run_status_running)
        ScheduleRunStatus.Failed -> stringResource(R.string.lyfclaw_schedule_run_status_failed)
        ScheduleRunStatus.Abandoned -> stringResource(R.string.lyfclaw_schedule_run_status_abandoned)
        ScheduleRunStatus.Unknown -> run.status?.trim().orEmpty().ifBlank { SCHEDULE_EMPTY_VALUE }
    }
    val statusColor = when (status) {
        ScheduleRunStatus.Success -> MaterialTheme.colorScheme.primary
        ScheduleRunStatus.Running -> MaterialTheme.colorScheme.tertiary
        ScheduleRunStatus.Failed,
        ScheduleRunStatus.Abandoned,
        -> MaterialTheme.colorScheme.error
        ScheduleRunStatus.Unknown -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelMedium,
                color = statusColor,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = timeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        run.result?.takeIf { it.isNotBlank() }?.let { result ->
            Text(
                text = result.take(120),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ScheduleSettingsTab(
    task: LyfclawScheduleTask,
    isRunAt: Boolean,
    busy: Boolean,
    onSave: (ScheduleEdit) -> Unit,
) {
    var name by remember(task.id) { mutableStateOf(task.name.orEmpty()) }
    var scheduleValue by remember(task.id) {
        mutableStateOf(if (isRunAt) task.runAt.orEmpty() else task.expr.orEmpty())
    }
    var message by remember(task.id) { mutableStateOf(task.message.orEmpty()) }

    val valid = scheduleValue.isNotBlank() && message.isNotBlank() && !busy

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.lyfclaw_schedule_settings_name)) },
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            value = scheduleValue,
            onValueChange = { scheduleValue = it },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text(
                    stringResource(
                        if (isRunAt) {
                            R.string.lyfclaw_schedule_settings_run_at
                        } else {
                            R.string.lyfclaw_schedule_settings_cron
                        },
                    ),
                )
            },
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            value = message,
            onValueChange = { message = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.lyfclaw_schedule_settings_message)) },
            minLines = 3,
            enabled = !busy,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
        ) {
            Text(
                text = stringResource(R.string.lyfclaw_schedule_settings_hint),
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!valid && !busy && (scheduleValue.isNotBlank() || message.isNotBlank() || name.isNotBlank())) {
            Text(
                text = stringResource(R.string.lyfclaw_schedule_settings_validation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        FilledTonalButton(
            onClick = {
                onSave(buildScheduleEdit(task, isRunAt, name, scheduleValue, message))
            },
            enabled = valid,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.save))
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
        )
    }
}

@Composable
private fun ScheduleCreateDialog(
    initialBotLabel: String,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (botLabel: String, name: String, cron: String, message: String) -> Unit,
) {
    var botLabel by remember { mutableStateOf(initialBotLabel) }
    var name by remember { mutableStateOf("") }
    var cron by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }

    val valid = botLabel.isNotBlank() && cron.isNotBlank() && message.isNotBlank() && !busy
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.lyfclaw_schedule_create_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = botLabel,
                    onValueChange = { botLabel = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.lyfclaw_schedule_create_bot)) },
                    singleLine = true,
                    enabled = !busy,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.lyfclaw_schedule_create_name)) },
                    singleLine = true,
                    enabled = !busy,
                )
                OutlinedTextField(
                    value = cron,
                    onValueChange = { cron = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.lyfclaw_schedule_create_cron)) },
                    singleLine = true,
                    enabled = !busy,
                )
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.lyfclaw_schedule_create_message)) },
                    minLines = 2,
                    enabled = !busy,
                )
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
                        Text(
                            text = stringResource(R.string.lyfclaw_schedule_action_in_progress),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onSubmit(
                        botLabel.trim(),
                        name.trim(),
                        cron.trim(),
                        message.trim(),
                    )
                },
            ) {
                Text(stringResource(R.string.lyfclaw_schedule_create_action))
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
private fun scheduleText(description: ScheduleDescription): String = when (description) {
    is ScheduleDescription.Daily -> stringResource(
        R.string.lyfclaw_schedule_daily,
        timeOfDay(description.hour, description.minute),
    )

    is ScheduleDescription.Weekly -> stringResource(
        R.string.lyfclaw_schedule_weekly,
        weekdayLabel(description.dayOfWeek),
        timeOfDay(description.hour, description.minute),
    )

    is ScheduleDescription.Monthly -> stringResource(
        R.string.lyfclaw_schedule_monthly,
        description.dayOfMonth,
        timeOfDay(description.hour, description.minute),
    )

    is ScheduleDescription.Hourly -> stringResource(
        R.string.lyfclaw_schedule_hourly,
        twoDigits(description.minute),
    )

    is ScheduleDescription.RunAt -> description.text
    is ScheduleDescription.Raw -> description.text
    ScheduleDescription.Empty -> stringResource(R.string.lyfclaw_schedule_empty)
}

@Composable
private fun weekdayLabel(dayOfWeek: DayOfWeek): String = stringResource(
    when (dayOfWeek) {
        DayOfWeek.MONDAY -> R.string.lyfclaw_schedule_weekday_monday
        DayOfWeek.TUESDAY -> R.string.lyfclaw_schedule_weekday_tuesday
        DayOfWeek.WEDNESDAY -> R.string.lyfclaw_schedule_weekday_wednesday
        DayOfWeek.THURSDAY -> R.string.lyfclaw_schedule_weekday_thursday
        DayOfWeek.FRIDAY -> R.string.lyfclaw_schedule_weekday_friday
        DayOfWeek.SATURDAY -> R.string.lyfclaw_schedule_weekday_saturday
        DayOfWeek.SUNDAY -> R.string.lyfclaw_schedule_weekday_sunday
    },
)

private fun timeOfDay(hour: Int, minute: Int): String = "${twoDigits(hour)}:${twoDigits(minute)}"

private fun twoDigits(value: Int): String = value.toString().padStart(2, '0')
