package me.rerere.rikkahub.ui.pages.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawScheduleRun
import me.rerere.rikkahub.service.LyfclawScheduleTask

/** Loading/live state of the run history for one task. */
data class ScheduleRunsState(
    val taskId: String,
    val loading: Boolean = true,
    val error: String? = null,
    val runs: List<LyfclawScheduleRun> = emptyList(),
)

/**
 * Owns the Automations page state so rotation/recomposition does not lose errors or busy flags.
 *
 * Every write action (create/update/toggle/remove) reports a user-displayable error through its
 * callback and, on success, refreshes the task list while keeping the previous list on failure.
 */
class LyfclawScheduleVM(
    private val settingsStore: SettingsStore,
    private val chatService: LyfclawChatService,
) : ViewModel() {

    private val _tasks = MutableStateFlow<List<LyfclawScheduleTask>>(emptyList())
    val tasks = _tasks.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _busyTaskId = MutableStateFlow<String?>(null)
    val busyTaskId = _busyTaskId.asStateFlow()

    private val _busyCreate = MutableStateFlow(false)
    val busyCreate = _busyCreate.asStateFlow()

    private val _selectedTask = MutableStateFlow<LyfclawScheduleTask?>(null)
    val selectedTask = _selectedTask.asStateFlow()

    private val _runsState = MutableStateFlow<ScheduleRunsState?>(null)
    val runsState = _runsState.asStateFlow()

    fun defaultBotLabel(): String = settingsStore.settingsFlow.value.lyfclawBotLabel

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            runCatching { chatService.listScheduleTasks() }
                .onSuccess { loaded ->
                    _tasks.value = loaded
                    // Re-resolve the open detail sheet against the fresh rows.
                    _selectedTask.value = _selectedTask.value?.let { selected ->
                        loaded.firstOrNull { it.id == selected.id }
                    }
                }
                .onFailure { throwable ->
                    // Keep the previous list so a failed refresh does not blank the page.
                    _error.value = throwable.message
                        ?: throwable::class.simpleName
                        ?: "Failed to load tasks"
                }
            _loading.value = false
        }
    }

    fun selectTask(task: LyfclawScheduleTask) {
        _selectedTask.value = task
        loadRuns(task.id)
    }

    fun clearSelection() {
        _selectedTask.value = null
        _runsState.value = null
    }

    fun loadRuns(taskId: String) {
        viewModelScope.launch {
            val previous = _runsState.value?.takeIf { it.taskId == taskId }
            _runsState.value = ScheduleRunsState(
                taskId = taskId,
                loading = true,
                runs = previous?.runs.orEmpty(),
            )
            runCatching { chatService.listScheduleRuns(taskId, limit = 20) }
                .onSuccess { runs ->
                    _runsState.value = ScheduleRunsState(taskId = taskId, loading = false, runs = runs)
                }
                .onFailure { throwable ->
                    _runsState.value = ScheduleRunsState(
                        taskId = taskId,
                        loading = false,
                        error = throwable.message
                            ?: throwable::class.simpleName
                            ?: "Failed to load runs",
                        runs = previous?.runs.orEmpty(),
                    )
                }
        }
    }

    fun create(
        botLabel: String,
        name: String,
        cronExpr: String,
        message: String,
        onResult: (String?) -> Unit,
    ) {
        if (_busyCreate.value) return
        viewModelScope.launch {
            _busyCreate.value = true
            var succeeded = false
            runCatching {
                val label = botLabel.trim().ifBlank { defaultBotLabel().trim() }
                require(label.isNotBlank()) { "No bot configured" }
                chatService.createScheduleTask(
                    botLabel = label,
                    name = name.trim(),
                    cronExpr = cronExpr.trim(),
                    message = message.trim(),
                )
            }.onSuccess {
                succeeded = true
                onResult(null)
            }.onFailure { throwable ->
                onResult(throwable.message ?: throwable::class.simpleName ?: "Failed")
            }
            _busyCreate.value = false
            if (succeeded) refresh()
        }
    }

    fun update(
        taskId: String,
        name: String?,
        cronExpr: String?,
        runAt: String?,
        message: String?,
        onResult: (String?) -> Unit,
    ) {
        if (_busyTaskId.value != null) return
        if (name == null && cronExpr == null && runAt == null && message == null) {
            onResult(null)
            return
        }
        viewModelScope.launch {
            _busyTaskId.value = taskId
            var succeeded = false
            runCatching {
                chatService.updateScheduleTask(
                    taskId = taskId,
                    name = name,
                    cronExpr = cronExpr,
                    runAt = runAt,
                    message = message,
                )
            }.onSuccess {
                succeeded = true
                onResult(null)
            }.onFailure { throwable ->
                onResult(throwable.message ?: throwable::class.simpleName ?: "Failed")
            }
            _busyTaskId.value = null
            if (succeeded) refresh()
        }
    }

    fun toggle(task: LyfclawScheduleTask, enabled: Boolean, onResult: (String?) -> Unit) {
        if (_busyTaskId.value != null) return
        viewModelScope.launch {
            _busyTaskId.value = task.id
            var succeeded = false
            runCatching { chatService.toggleScheduleTask(task.id, enabled) }
                .onSuccess {
                    succeeded = true
                    onResult(null)
                }
                .onFailure { throwable ->
                    onResult(throwable.message ?: throwable::class.simpleName ?: "Failed")
                }
            _busyTaskId.value = null
            if (succeeded) refresh()
        }
    }

    fun remove(task: LyfclawScheduleTask, onResult: (String?) -> Unit) {
        if (_busyTaskId.value != null) return
        viewModelScope.launch {
            _busyTaskId.value = task.id
            var succeeded = false
            runCatching { chatService.removeScheduleTask(task.id) }
                .onSuccess {
                    succeeded = true
                    onResult(null)
                }
                .onFailure { throwable ->
                    onResult(throwable.message ?: throwable::class.simpleName ?: "Failed")
                }
            _busyTaskId.value = null
            if (succeeded) {
                if (_selectedTask.value?.id == task.id) clearSelection()
                refresh()
            }
        }
    }
}
