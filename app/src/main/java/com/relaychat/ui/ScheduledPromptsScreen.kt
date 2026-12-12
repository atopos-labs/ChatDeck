package com.relaychat.ui

import androidx.compose.runtime.mutableIntStateOf
import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relaychat.ChatViewModel
import com.relaychat.PromptScheduler
import com.relaychat.data.ChatModel
import com.relaychat.data.scheduledPromptRequirements
import com.relaychat.data.PromptCadence
import com.relaychat.data.SavedPrompt
import com.relaychat.data.ScheduledPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.Serializable
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

private const val SCHEDULE_TITLE_LIMIT = 120

private val scheduledDateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

internal class SchedulePromptPrefill(val prompt: String, model: ChatModel?) : Serializable {
    val modelReference = model?.let { arrayListOf(it.provider.name, it.id, it.label) }

    val title: String
        get() {
            val line = prompt.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (line.length <= SCHEDULE_TITLE_LIMIT) return line
            return line.take(SCHEDULE_TITLE_LIMIT - 1).dropLastWhile { it.isHighSurrogate() }.trimEnd() + "…"
        }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduledPromptsScreen(
    viewModel: ChatViewModel, defaultModel: ChatModel?, onOpenChat: (String) -> Unit,
    chatIds: Set<String>, onProviders: () -> Unit, onBack: () -> Unit,
    savedPrompts: List<SavedPrompt>, onManagePrompts: () -> Unit,
    targetScheduleId: String? = null, scheduleJump: Int = 0,
    promptPrefill: SchedulePromptPrefill? = null, onPromptPrefillHandled: () -> Unit = {}
) {
    val context = LocalContext.current
    val scheduler = remember(context.applicationContext) { PromptScheduler(context.applicationContext) }
    val loadedSchedules by scheduler.prompts.collectAsStateWithLifecycle(initialValue = null)
    val schedules = loadedSchedules.orEmpty()
    val listState = rememberLazyListState()
    var handledJump by rememberSaveable { mutableIntStateOf(0) }
    val targetIndex = schedules.indexOfFirst { it.id == targetScheduleId }
    LaunchedEffect(scheduleJump, targetIndex) {
        if (scheduleJump != handledJump && targetIndex >= 0) {
            listState.scrollToItem(targetIndex + 1)
            handledJump = scheduleJump
        }
    }
    val scope = rememberCoroutineScope()
    var formId by rememberSaveable { mutableStateOf<String?>(null) }
    var newSchedule by rememberSaveable { mutableStateOf(false) }
    var autoEnable by rememberSaveable { mutableStateOf(false) }
    var fromChatPrompt by rememberSaveable { mutableStateOf(false) }
    var titleDraft by rememberSaveable(stateSaver = titleDraftSaver) { mutableStateOf<String?>(null) }
    var promptDraft by rememberSaveable(stateSaver = promptDraftSaver) { mutableStateOf<String?>(null) }
    var titleRejected by rememberSaveable(formId) { mutableStateOf(false) }
    var promptRejected by rememberSaveable(formId) { mutableStateOf(false) }
    var actionMenuId by remember { mutableStateOf<String?>(null) }
    var modelRef by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var dateTime by rememberSaveable { mutableStateOf(LocalDateTime.now()) }
    var defaultFirstAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var zone by rememberSaveable { mutableStateOf(ZoneId.systemDefault().id) }
    var cadence by rememberSaveable { mutableStateOf(PromptCadence.ONCE) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var promptsOpen by rememberSaveable { mutableStateOf(false) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmEarlyRun by remember { mutableStateOf<ScheduledPrompt?>(null) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var originalModelRef by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var originalDateTime by rememberSaveable { mutableStateOf(dateTime) }
    var originalCadence by rememberSaveable { mutableStateOf(PromptCadence.ONCE) }
    var error by remember { mutableStateOf<String?>(null) }
    var updating by remember { mutableStateOf(false) }
    var notifications by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    var notificationPermissionRequested by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val editing = schedules.firstOrNull { it.id == formId }
    val title = titleDraft ?: editing?.title.orEmpty()
    val prompt = promptDraft ?: editing?.prompt.orEmpty()
    val selected = modelRef?.let { (provider, id, label) ->
        viewModel.providerSettings.provider(provider)?.let { viewModel.resolveModel(ChatModel(it, id, label)) }
    }
    val modelFailure = selected?.let { scheduledPromptRequirements.failureFor(it) }
    val timingChanged = dateTime != originalDateTime || cadence != originalCadence
    fun closeForm() {
        formId = null
        fromChatPrompt = false
        titleDraft = null
        promptDraft = null
        originalModelRef = null
        confirmDiscard = false
        error = null
    }
    fun startForm(task: ScheduledPrompt?, enable: Boolean = false, prefill: SchedulePromptPrefill? = null) {
        val now = System.currentTimeMillis()
        formId = task?.id ?: UUID.randomUUID().toString()
        newSchedule = task == null
        autoEnable = enable
        fromChatPrompt = prefill != null
        titleDraft = prefill?.title
        promptDraft = prefill?.prompt
        modelRef = when {
            task != null -> arrayListOf(task.providerId, task.modelId, task.modelLabel)
            prefill != null -> prefill.modelReference
            else -> defaultModel?.takeIf { it.provider in viewModel.configured }
                ?.let { arrayListOf(it.provider.name, it.id, it.label) }
        }
        zone = task?.zone ?: ZoneId.systemDefault().id
        defaultFirstAt = if (task == null || enable) now + 3_600_000 else null
        dateTime = defaultFirstAt?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.of(zone)) }
            ?: requireNotNull(task).dateTimeForEditing()
        cadence = task?.cadence ?: PromptCadence.ONCE
        originalModelRef = modelRef
        originalDateTime = dateTime
        originalCadence = cadence
        picker = false
        promptsOpen = false
        deleteId = null
        confirmDiscard = false
        error = null
    }
    LaunchedEffect(promptPrefill, formId, updating) {
        if (promptPrefill != null && formId == null && !updating) {
            startForm(null, prefill = promptPrefill)
            onPromptPrefillHandled()
        }
    }
    val replaceForm = promptPrefill?.takeIf { formId != null && !updating }
    if (replaceForm != null) {
        AlertDialog(
            onDismissRequest = onPromptPrefillHandled,
            title = { Text("Open a new schedule?") },
            text = { Text("This replaces the schedule draft you’re editing.") },
            confirmButton = {
                TextButton(onClick = {
                    startForm(null, prefill = replaceForm)
                    onPromptPrefillHandled()
                }) { Text("Open new schedule") }
            },
            dismissButton = { TextButton(onClick = onPromptPrefillHandled) { Text("Keep editing") } }
        )
    }
    fun change(action: suspend () -> Unit) {
        if (updating) return
        updating = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                error = (problem as? IllegalStateException)?.message ?: "Could not update this schedule."
            } finally { updating = false }
        }
    }
    val back = {
        if (updating && formId != null) Unit
        else if (picker) picker = false
        else if (promptsOpen) promptsOpen = false
        else if (formId != null) {
            if (timingChanged || title != editing?.title.orEmpty() ||
                prompt != editing?.prompt.orEmpty() || modelRef != originalModelRef) confirmDiscard = true
            else closeForm()
        }
        else onBack()
    }
    BackHandler(formId != null, onBack = back)
    if (picker) {
        ModelPicker(viewModel, selected, branching = false, onDismiss = { picker = false }, onSettings = onProviders,
            requiredInputs = scheduledPromptRequirements.inputs, needsTextReply = true, onSelect = { model -> modelRef = arrayListOf(model.provider.name, model.id, model.label); picker = false })
        return
    }
    Column(Modifier.fillMaxSize().imePadding().enterOnChange(formId)) {
        PageHeader(if (formId == null) "Scheduled prompts" else if (newSchedule) "New scheduled prompt" else "Edit schedule", back)
        if (formId != null) {
            val resolvedDateTime = dateTime.atZone(ZoneId.of(zone))
            val restartTiming = newSchedule || autoEnable || timingChanged
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (fromChatPrompt) {
                    Text("This schedule sends the prompt by itself and saves each reply in a new chat.",
                        style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(title, {
                    titleRejected = rejectPromptLengthEdit(title, it, MAX_TITLE_DRAFT_CHARS)
                    if (!titleRejected) titleDraft = it
                }, Modifier.fillMaxWidth(), enabled = !updating, label = { Text("Title") }, singleLine = true,
                    isError = titleRejected || title.length > SCHEDULE_TITLE_LIMIT,
                    supportingText = { PromptLengthHint(title.length, SCHEDULE_TITLE_LIMIT, MAX_TITLE_DRAFT_CHARS, titleRejected) })
                OutlinedTextField(prompt, {
                    promptRejected = rejectPromptLengthEdit(prompt, it, MAX_PROMPT_DRAFT_CHARS)
                    if (!promptRejected) promptDraft = it
                }, Modifier.fillMaxWidth(), enabled = !updating, label = { Text("Prompt") }, minLines = 4,
                    isError = promptRejected || prompt.length > ChatViewModel.MAX_PROMPT_CHARS,
                    supportingText = { PromptLengthHint(prompt.length, ChatViewModel.MAX_PROMPT_CHARS, MAX_PROMPT_DRAFT_CHARS, promptRejected) })
                TextButton(onClick = { promptsOpen = true }, enabled = !updating) {
                    Text(if (prompt.isBlank()) "Use saved prompt" else "Replace with saved prompt")
                }
                TextButton(onClick = { picker = true }, enabled = !updating) {
                    Text(selected?.let { "Model: ${it.label} · ${it.provider.label}" } ?: "Choose model")
                }
                if (selected?.provider !in viewModel.configured && modelRef != null) {
                    Text("Choose a model from a configured provider to save this schedule.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Text(if (newSchedule || autoEnable) "First run" else "Scheduled time", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !updating, onClick = {
                        DatePickerDialog(context, { _, year, month, day ->
                            dateTime = dateTime.toLocalTime().atDate(java.time.LocalDate.of(year, month + 1, day))
                        }, dateTime.year, dateTime.monthValue - 1, dateTime.dayOfMonth).show()
                    }) { Text(dateTime.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))) }
                    TextButton(enabled = !updating, onClick = {
                        TimePickerDialog(context, { _, hour, minute ->
                            dateTime = dateTime.toLocalDate().atTime(hour, minute)
                        }, dateTime.hour, dateTime.minute, DateFormat.is24HourFormat(context)).show()
                    }) { Text(dateTime.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))) }
                }
                if (resolvedDateTime.toLocalDateTime() != dateTime) {
                    val adjusted = resolvedDateTime.format(scheduledDateTime)
                    Text("A clock change moves this occurrence to $adjusted.", style = MaterialTheme.typography.bodySmall)
                }
                SettingChoice("Repeat", cadence.label, PromptCadence.entries.map { it.label to it }) {
                    if (!updating) cadence = it
                }
                Text("Runs on this device in ${zone.replace('_', ' ')}. Android may delay a run until the device and network are available.",
                    style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
                modelFailure?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Button(enabled = !updating && (newSchedule || editing != null) && !titleRejected && !promptRejected &&
                    modelFailure == null && promptFitsLimits(title, prompt, SCHEDULE_TITLE_LIMIT) &&
                    selected?.provider in viewModel.configured, onClick = {
                        val id = formId ?: return@Button
                        val model = selected ?: return@Button
                        val time = defaultFirstAt?.takeIf { dateTime == originalDateTime }
                            ?: resolvedDateTime.toInstant().toEpochMilli()
                        if (restartTiming && time <= System.currentTimeMillis()) {
                            error = "Choose a time in the future."
                            return@Button
                        }
                        val draft = ScheduledPrompt(id, title.trim(), prompt, model.provider.name, model.id,
                            model.label, if (restartTiming) time else editing?.firstAt ?: time, zone, cadence,
                            if (restartTiming) time else editing?.nextAt,
                            enabled = newSchedule || autoEnable || editing?.enabled == true,
                            firstLocalDateTime = if (restartTiming) dateTime.toString() else editing?.firstLocalDateTime)
                        change {
                            scheduler.save(draft)
                            closeForm()
                        }
                    }) { Text(if (updating) "Saving…" else "Save schedule") }
            }
        } else if (loadedSchedules != null) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (schedules.isEmpty()) item {
                    Text("Run a prompt once or repeat it on a schedule. Replies appear in your chats.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { startForm(null) }, enabled = !updating) { ActionLabel(GlyphShape.CALENDAR, "New scheduled prompt") }
                        if (!notifications) {
                            val canRequestPermission = Build.VERSION.SDK_INT >= 33 && !notificationPermissionRequested
                            TextButton(onClick = {
                                if (canRequestPermission) {
                                    notificationPermissionRequested = true
                                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                            }) { Text(if (canRequestPermission) "Enable notifications" else "Notification settings") }
                        }
                    }
                    error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
                }
                items(schedules, key = ScheduledPrompt::id) { task ->
                    val queued = task.runningToken != null || task.queuedRun != null
                    Column(Modifier.animateItem(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val fitsLimits = promptFitsLimits(task.title, task.prompt, SCHEDULE_TITLE_LIMIT)
                        Text(task.title, style = MaterialTheme.typography.titleMedium,
                            color = if (task.id == targetScheduleId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        Text("${task.modelLabel} · ${task.cadence.label}", style = MaterialTheme.typography.bodySmall)
                        Text(when {
                            task.runningToken != null -> "Running…"
                            task.queuedRun != null -> "Waiting to run"
                            task.enabled && task.nextAt != null -> "Next run ${formatScheduleTime(task.nextAt, task.zone)}"
                            task.cadence == PromptCadence.ONCE && task.nextAt == null -> if (task.lastError != null) "Last run failed" else "Finished"
                            else -> "Paused"
                        }, style = MaterialTheme.typography.bodySmall)
                        task.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (!fitsLimits) Text("Shorten the title or prompt before running this schedule.",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        FlowRow {
                            task.lastChatId?.takeIf { it in chatIds }?.let { id ->
                                TextButton(onClick = { onOpenChat(id) }) { ActionLabel(GlyphShape.CHAT, if (task.lastError != null) "View previous result" else "View result") }
                            }
                            TextButton(enabled = !queued && !updating && fitsLimits, onClick = {
                                if (task.oneTimeRunReplacedBySuccess(System.currentTimeMillis()) != null) confirmEarlyRun = task
                                else change { scheduler.runNow(task.id) }
                            }) { ActionLabel(GlyphShape.PLAY, if (task.lastError != null) "Retry now" else "Run now") }
                            Box {
                                GlyphButton(GlyphShape.MORE, "Actions for ${task.title}", { actionMenuId = task.id })
                                DropdownMenu(expanded = actionMenuId == task.id, onDismissRequest = { actionMenuId = null }) {
                                    DropdownMenuItem(
                                        text = { Text("Edit schedule") }, enabled = !queued && !updating,
                                        onClick = { actionMenuId = null; startForm(task) }
                                    )
                                    val timingAction = if (task.enabled) "Pause"
                                        else if (task.cadence == PromptCadence.ONCE && task.nextAt == null) "Reschedule" else "Resume"
                                    DropdownMenuItem(text = { Text(timingAction) },
                                        enabled = !queued && !updating && (task.enabled || fitsLimits), onClick = {
                                        actionMenuId = null
                                        val now = System.currentTimeMillis()
                                        val next = task.nextAt?.takeIf { it > now } ?: task.nextOccurrenceAfter(now)
                                        if (!task.enabled && next == null) startForm(task, enable = true)
                                        else change { scheduler.save(task.copy(enabled = !task.enabled, nextAt = if (task.enabled) task.nextAt else next)) }
                                    })
                                    DropdownMenuItem(
                                        text = { Text("Delete schedule", color = MaterialTheme.colorScheme.error) },
                                        enabled = !updating && task.runningToken == null,
                                        onClick = { actionMenuId = null; deleteId = task.id }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (formId != null && confirmDiscard && replaceForm == null) {
        AlertDialog(onDismissRequest = { confirmDiscard = false }, title = { Text("Discard schedule changes?") },
            confirmButton = { TextButton(onClick = { closeForm() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } })
    }
    if (formId != null && promptsOpen && replaceForm == null) {
        SavedPromptPicker(
            savedPrompts,
            onUse = { promptDraft = it; promptRejected = false; promptsOpen = false },
            onManage = { promptsOpen = false; onManagePrompts() },
            onDismiss = { promptsOpen = false },
            useLabel = "Use in schedule"
        )
    }
    schedules.firstOrNull { it == confirmEarlyRun }?.let { schedule ->
        val due = schedule.nextAt ?: return@let
        AlertDialog(onDismissRequest = { confirmEarlyRun = null }, title = { Text("Run this prompt early?") },
            text = { Text("If “${schedule.title}” succeeds now, it won’t run again at ${formatScheduleTime(due, schedule.zone)}.") },
            confirmButton = {
                TextButton(enabled = !updating, onClick = {
                    confirmEarlyRun = null
                    change { scheduler.runNow(schedule.id) }
                }) { Text(if (schedule.lastError != null) "Retry now" else "Run now") }
            },
            dismissButton = { TextButton(onClick = { confirmEarlyRun = null }) { Text("Cancel") } })
    }
    schedules.firstOrNull { it.id == deleteId }?.let { schedule ->
        AlertDialog(onDismissRequest = { deleteId = null }, title = { Text("Delete scheduled prompt?") },
            text = { Text("Delete “${schedule.title}” and cancel its future runs? Saved replies stay in your chats.") },
            confirmButton = {
                TextButton(enabled = !updating && schedule.runningToken == null,
                    onClick = { deleteId = null; change { scheduler.delete(schedule.id) } }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel") } })
    }
}

private fun formatScheduleTime(at: Long, zone: String) = scheduledDateTime.format(Instant.ofEpochMilli(at).atZone(ZoneId.of(zone)))
