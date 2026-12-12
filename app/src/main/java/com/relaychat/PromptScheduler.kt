package com.relaychat

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.relaychat.data.ChatDatabase
import com.relaychat.data.ChatModel
import com.relaychat.data.scheduledPromptRequirements
import com.relaychat.data.ChatTurn
import com.relaychat.data.Conversation
import com.relaychat.data.CustomProvider
import com.relaychat.data.KeyVault
import com.relaychat.data.Message
import com.relaychat.data.Provider
import com.relaychat.data.ReplyMetadata
import com.relaychat.data.ReplyUsage
import com.relaychat.data.RequestActivity
import com.relaychat.data.RequestActivityStore
import com.relaychat.data.RequestFailure
import com.relaychat.data.RequestSource
import com.relaychat.data.RequestStatus
import com.relaychat.data.Role
import com.relaychat.data.ScheduledPrompt
import com.relaychat.data.UsageSpendStore
import com.relaychat.data.withTokenUsage
import com.relaychat.data.encode
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.retryPrompt
import com.relaychat.network.ChatStreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val OPEN_SCHEDULES_ACTION = "com.relaychat.OPEN_SCHEDULES"
private const val PROMPT_ID = "promptId"
private const val DUE_AT = "dueAt"
private const val MANUAL_RUN = "manualRun"

internal class PromptScheduler(context: Context) {
    private val database = ChatDatabase.get(context)
    private val dao = database.chatDao()
    private val work = WorkManager.getInstance(context)
    val prompts = dao.observeScheduledPrompts()

    suspend fun save(draft: ScheduledPrompt) {
        // Register reconciliation before saving so a process exit between save and enqueue is recoverable.
        work.enqueueUniquePeriodicWork("scheduled-prompt-reconciliation", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ScheduledPromptWorker>(1, TimeUnit.HOURS).build())
        val previous = database.withTransaction {
            val current = dao.scheduledPrompt(draft.id)
            check(current?.runningToken == null && current?.queuedRun == null) { "Wait for this run to finish." }
            dao.saveScheduledPrompt(draft.copy(lastRunAt = current?.lastRunAt, lastChatId = current?.lastChatId,
                lastError = current?.lastError))
            current
        }
        if (previous?.nextAt != null && (!draft.enabled || previous.nextAt != draft.nextAt)) {
            work.cancelUniqueWork(timedName(draft.id, previous.nextAt))
        }
        enqueue(draft)
    }

    suspend fun runNow(id: String) {
        val prompt = database.withTransaction {
            val current = requireNotNull(dao.scheduledPrompt(id))
            check(current.runningToken == null && current.queuedRun == null) { "This prompt is already queued." }
            current.copy(queuedRun = UUID.randomUUID().toString()).also { dao.saveScheduledPrompt(it) }
        }
        enqueue(prompt)
    }

    suspend fun delete(id: String) {
        if (dao.deleteScheduledPrompt(id) == 0) throw IllegalStateException("Wait for this run to finish.")
        work.cancelAllWorkByTag(workTag(id))
    }

    suspend fun reconcile() = dao.activeScheduledPrompts().forEach(::enqueue)

    fun enqueue(prompt: ScheduledPrompt) {
        val dueAt = prompt.nextAt?.takeIf { prompt.enabled }
        val token = prompt.queuedRun
        // Let a queued manual run settle before dispatching its timed occurrence.
        if (token != null) {
            enqueue(prompt.id, "${workTag(prompt.id)}:$token", null, token)
        } else if (dueAt != null) {
            enqueue(prompt.id, timedName(prompt.id, dueAt), dueAt, null)
        }
    }

    suspend fun deferTimedRun(id: String, dueAt: Long) {
        enqueue(id, timedName(id, dueAt), dueAt, null, ExistingWorkPolicy.APPEND_OR_REPLACE).await()
    }

    private fun enqueue(
        id: String, name: String, dueAt: Long?, manual: String?, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    ): Operation {
        val request = OneTimeWorkRequestBuilder<ScheduledPromptWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(((dueAt ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(PROMPT_ID to id, DUE_AT to (dueAt ?: 0L), MANUAL_RUN to manual))
            .addTag(workTag(id))
            .build()
        return work.enqueueUniqueWork(name, policy, request)
    }

    private fun workTag(id: String) = "scheduled-prompt:$id"
    private fun timedName(id: String, dueAt: Long) = "${workTag(id)}:$dueAt"
}

class ScheduledPromptWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val database = ChatDatabase.get(context)
    private val dao = database.chatDao()
    private val scheduler = PromptScheduler(context)

    override suspend fun doWork(): Result {
        val promptId = inputData.getString(PROMPT_ID)
        if (promptId == null) {
            scheduler.reconcile()
            return Result.success()
        }
        val manual = inputData.getString(MANUAL_RUN)
        val dueAt = inputData.getLong(DUE_AT, 0)
        val token = id.toString()
        var beforeDue = false
        val prompt = database.withTransaction {
            val current = dao.scheduledPrompt(promptId) ?: return@withTransaction null
            val expected = if (manual != null) current.queuedRun == manual else
                current.enabled && current.nextAt == dueAt
            if (!expected) return@withTransaction null
            beforeDue = manual == null && System.currentTimeMillis() < dueAt
            if (!beforeDue && current.runningToken == null && (manual != null || current.queuedRun == null)) {
                dao.saveScheduledPrompt(current.copy(runningToken = token))
            }
            current
        }
        if (prompt == null) {
            dao.scheduledPrompt(promptId)?.let(scheduler::enqueue)
            return Result.success()
        }
        // A queued job can arrive early if the wall clock moved back after scheduling.
        if (beforeDue) {
            // A persisted claim must be recovered by the original WorkManager ID.
            if (prompt.runningToken != null) return Result.retry()
            return try {
                scheduler.deferTimedRun(promptId, dueAt)
                Result.success()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Result.retry()
            }
        }
        // Keep timed work pending while a manual run can still leave its occurrence due.
        if (prompt.runningToken != token && (prompt.runningToken != null || (manual == null && prompt.queuedRun != null))) {
            return Result.retry()
        }

        val now = System.currentTimeMillis()
        val started = SystemClock.elapsedRealtime()
        var provider: ChatModel? = null
        var response: String? = null
        var usage: ReplyUsage? = null
        var error: String? = null
        var outcome = RequestStatus.SUCCESS
        var failure: RequestFailure? = null
        try {
            if (prompt.runningToken == token) throw ChatFailure("The previous attempt was interrupted.")
            val api = ChatApi()
            val config = ProviderConfiguration(KeyVault(applicationContext), api, RequestActivityStore.get(applicationContext))
            config.load()
            val profile = config.provider(prompt.providerId)?.takeIf { it.enabled }
                ?: throw ChatFailure("This provider is unavailable. Edit the scheduled prompt to choose another model.")
            val model = config.resolveModel(ChatModel(profile, prompt.modelId, prompt.modelLabel))
            provider = model
            scheduledPromptRequirements.failureFor(model)?.let {
                throw ChatFailure("$it Edit the scheduled prompt to switch models.")
            }
            val connection = config.connection(profile)
            val retryLimit = try { applicationContext.relayPreferences.data.first().retryLimit() }
                catch (_: java.io.IOException) { 0 }
            val answer = StringBuilder()
            api.streamEvents(model, connection.key, listOf(ChatTurn(Role.USER, prompt.prompt)), connection.options)
                .retryPrompt(retryLimit) { answer.clear() }
                .collect { event ->
                    when (event) {
                        is ChatStreamEvent.TextDelta -> if (answer.length + event.text.length <= MAX_REPLY_CHARS) {
                            answer.append(event.text)
                        } else throw ChatFailure("The reply exceeded the scheduled prompt size limit.")
                        is ChatStreamEvent.Usage -> usage = event.usage
                        else -> Unit
                    }
                }
            response = answer.toString().takeIf { it.isNotBlank() } ?: throw ChatFailure("The model returned no text.")
        } catch (cancelled: CancellationException) {
            error = "The scheduled run was interrupted."
            outcome = RequestStatus.CANCELLED
            throw cancelled
        } catch (problem: Exception) {
            error = (problem as? ChatFailure)?.message ?: "Could not run the scheduled prompt."
            outcome = RequestStatus.ERROR
            failure = RequestFailure.from(problem)
        } finally {
            withContext(NonCancellable) {
                val finished = complete(prompt, token, manual, now, response, provider, usage, error)
                finished?.let(scheduler::enqueue)
                val protocol = provider?.provider?.protocol
                if (protocol != null) withContext(Dispatchers.IO) {
                    runCatching {
                        val activity = RequestActivity(
                            provider = prompt.providerId, model = prompt.modelId, source = RequestSource.SCHEDULED_PROMPT,
                            status = outcome, elapsedMs = SystemClock.elapsedRealtime() - started,
                            failure = failure, scheduleId = prompt.id,
                            conversationId = finished?.lastChatId.takeIf { outcome == RequestStatus.SUCCESS }
                        ).withTokenUsage(usage, protocol)
                        val spend = UsageSpendStore.get(applicationContext)
                        if (activity.reportedCostUsd == null && spend.preferences.value.dailyBudget != null) {
                            runCatching { spend.refreshPrices(includeAnonRouter = activity.provider == Provider.ANONROUTER.name) }
                        }
                        RequestActivityStore.get(applicationContext).record(activity, notificationContext = applicationContext)
                    }
                }
                if (finished != null) notifyResult(prompt.id, error == null)
            }
        }
        return Result.success()
    }

    private suspend fun complete(
        prompt: ScheduledPrompt, token: String, manual: String?, started: Long, text: String?, model: ChatModel?,
        usage: ReplyUsage?, error: String?
    ): ScheduledPrompt? = database.withTransaction {
        val current = dao.scheduledPrompt(prompt.id)?.takeIf { it.runningToken == token } ?: return@withTransaction null
        val finished = System.currentTimeMillis()
        val chatId = if (text != null && model != null) {
            val chatId = UUID.randomUUID().toString()
            dao.insert(Conversation(chatId, prompt.title, model.provider as? Provider ?: Provider.DEMO, model.id,
                model.label, finished, createdAt = started, customProviderId = (model.provider as? CustomProvider)?.name))
            val metadata = ReplyMetadata(providerLabel = model.provider.label, modelLabel = model.label,
                elapsedMillis = (finished - started).coerceAtLeast(0), usage = usage).encode()
            dao.insert(listOf(Message(UUID.randomUUID().toString(), chatId, 0, Role.USER, prompt.prompt, createdAt = started),
                Message(UUID.randomUUID().toString(), chatId, 1, Role.ASSISTANT, text, createdAt = finished, replyMetadata = metadata)))
            chatId
        } else current.lastChatId
        val next = current.nextAfterRun(manual = manual != null, succeeded = error == null, started = started, finished = finished)
        current.copy(nextAt = next, enabled = current.enabled && next != null, runningToken = null,
            lastRunAt = started, lastChatId = chatId, lastError = error,
            queuedRun = if (manual == null) current.queuedRun else null).also { dao.saveScheduledPrompt(it) }
    }

    private fun notifyResult(promptId: String, success: Boolean) {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = "scheduled_prompts"
        val launch = Intent(context, MainActivity::class.java).setAction(OPEN_SCHEDULES_ACTION)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, channel).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (success) "Scheduled prompt complete" else "Scheduled prompt failed")
            .setContentText("Open ChatDeck to see the result.").setContentIntent(pending).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        runCatching {
            manager.createNotificationChannel(NotificationChannel(channel, "Scheduled prompts", NotificationManager.IMPORTANCE_DEFAULT))
            manager.notify(promptId, 1, notification)
        }
    }

    private companion object { const val MAX_REPLY_CHARS = 128_000 }
}
