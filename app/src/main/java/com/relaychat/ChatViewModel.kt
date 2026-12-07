package com.relaychat

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.relaychat.data.ChatDatabase
import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.Conversation
import com.relaychat.data.KeyVault
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.Role
import com.relaychat.data.model
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

private val Context.relayPreferences by preferencesDataStore("relay_preferences")
private val defaultProviderPreference = stringPreferencesKey("default_provider")
private val defaultModelPreference = stringPreferencesKey("default_model")
private val defaultLabelPreference = stringPreferencesKey("default_label")
private val appearancePreference = stringPreferencesKey("appearance")

enum class AppearanceMode { LIGHT, DARK, SYSTEM }
data class Transcript(val chatId: String?, val messages: List<Message>)
data class LiveReply(val messageId: String, val text: String)

class ChatViewModel(application: Application, private val savedState: SavedStateHandle) :
    AndroidViewModel(application) {
    private val database = ChatDatabase.get(application)
    private val dao = database.chatDao()
    private val api = ChatApi()
    private val vault = KeyVault(application)
    private val preferences = application.relayPreferences
    private val appName = application.getString(R.string.app_name)

    val appearance = preferences.data
        .catch { failure -> if (failure is IOException) emit(emptyPreferences()) else throw failure }
        .map { saved ->
            AppearanceMode.entries.firstOrNull { it.name == saved[appearancePreference] } ?: AppearanceMode.LIGHT
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppearanceMode.LIGHT)

    val selectedId = savedState.getStateFlow<String?>("selectedChat", null)
    val conversations = dao.observeConversations().stateIn(
        viewModelScope, SharingStarted.Eagerly, emptyList()
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    val transcript = selectedId.flatMapLatest { id ->
        if (id == null) flowOf(Transcript(null, emptyList()))
        else dao.observeMessages(id).map { Transcript(id, it) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Transcript(null, emptyList()))

    var draft by mutableStateOf("")
        private set
    var draftModel by mutableStateOf<ChatModel?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var canStop by mutableStateOf(false)
        private set
    var liveReply by mutableStateOf<LiveReply?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var configured by mutableStateOf(emptySet<Provider>())
        private set
    var models by mutableStateOf(emptyMap<Provider, List<ChatModel>>())
        private set
    var modelErrors by mutableStateOf(emptyMap<Provider, String>())
        private set
    var loadingModels by mutableStateOf(emptySet<Provider>())
        private set
    var editingKey by mutableStateOf<Provider?>(null)
        private set
    var keyError by mutableStateOf<String?>(null)
        private set
    var keyCanSkipValidation by mutableStateOf(false)
        private set

    private var replyJob: Job? = null

    init {
        viewModelScope.launch {
            try {
                dao.recoverInterruptedReplies()
                configured = withContext(Dispatchers.IO) { vault.providers() }
                val saved = try {
                    preferences.data.first()
                } catch (_: IOException) {
                    emptyPreferences()
                }
                val savedProvider = Provider.entries.firstOrNull { it.name == saved[defaultProviderPreference] }
                val savedId = saved[defaultModelPreference]
                if (savedProvider != null && savedProvider in configured && !savedId.isNullOrBlank()) {
                    val label = saved[defaultLabelPreference] ?: savedId
                    draftModel = ChatModel(savedProvider, savedId, label)
                }
                val id = selectedId.value
                if (id != null && dao.conversation(id) == null) select(null)
                ready = true
            } catch (_: Exception) {
                notice = "$appName couldn’t open your local chat storage."
            }
        }
    }

    fun updateDraft(value: String) {
        if (value.length <= MAX_PROMPT_CHARS) draft = value
    }

    fun setAppearance(mode: AppearanceMode) {
        viewModelScope.launch {
            try {
                preferences.edit { it[appearancePreference] = mode.name }
            } catch (_: IOException) {
                notice = "Couldn’t save your appearance setting."
            }
        }
    }

    fun openChat(id: String) = select(id)

    fun searchMessages(term: String, limit: Int) = dao.observeMessageSearch(term, limit)

    fun newChat() {
        select(null)
        draft = ""
    }

    fun clearNotice() {
        notice = null
    }

    fun selectModel(model: ChatModel) {
        if (busy || !ready || !canUse(model)) return
        val id = selectedId.value
        rememberModel(model)
        if (id != null) {
            viewModelScope.launch {
                try {
                    database.withTransaction {
                        val chat = dao.conversation(id) ?: return@withTransaction
                        dao.update(chat.copy(provider = model.provider, modelId = model.id, modelLabel = model.label))
                    }
                } catch (_: Exception) {
                    notice = "$appName couldn’t save the model for this conversation."
                }
            }
        }
    }

    fun send() {
        val prompt = draft.trim()
        if (prompt.isEmpty() || !ready || busy) return
        val chatId = selectedId.value
        val model = (if (chatId == null) draftModel else conversations.value.firstOrNull { it.id == chatId }?.model)
            ?: return
        if (!canUse(model)) return
        draft = ""
        startReply(onPreparationFailure = { if (draft.isEmpty()) draft = prompt }) {
            val now = System.currentTimeMillis()
            val chat = chatId?.let { dao.conversation(it) ?: error("Missing chat") }
                ?: Conversation(uuid(), titleFrom(prompt), model.provider, model.id, model.label, now)
                    .also { dao.insert(it) }
            check(canUse(chat.model))
            val history = dao.messages(chat.id)
            val user = Message(uuid(), chat.id, history.size, Role.USER, prompt)
            val assistant = blankReply(chat.id, history.size + 1)
            dao.insert(listOf(user, assistant))
            dao.touch(chat.id, now)
            PendingReply(chat, history + user, assistant)
        }
    }

    fun retry() {
        if (!ready || busy) return
        val id = selectedId.value ?: return
        if (!canUse(conversations.value.firstOrNull { it.id == id }?.model)) return
        startReply {
            val chat = dao.conversation(id) ?: error("Missing chat")
            check(canUse(chat.model))
            val history = dao.messages(id)
            val last = history.lastOrNull()?.takeIf { it.role == Role.ASSISTANT } ?: error("Missing reply")
            val assistant = last.copy(text = "", status = MessageStatus.STREAMING, error = null)
            dao.update(assistant)
            dao.touch(id, System.currentTimeMillis())
            PendingReply(chat, history.dropLast(1), assistant)
        }
    }

    fun branch(chatId: String, messageId: String, model: ChatModel) {
        if (!ready || busy || !canUse(model)) return
        startReply {
            val history = dao.messages(chatId)
            val chosen = history.indexOfFirst { it.id == messageId }
            val promptIndex = history.take(chosen + 1).indexOfLast { it.role == Role.USER }
            check(promptIndex >= 0)
            val id = uuid()
            val messages = history.take(promptIndex + 1).map {
                it.copy(id = uuid(), conversationId = id)
            }
            val chat = Conversation(
                id, titleFrom(messages.last().text), model.provider, model.id, model.label, System.currentTimeMillis()
            )
            val assistant = blankReply(id, messages.size)
            dao.insert(chat)
            dao.insert(messages + assistant)
            PendingReply(chat, messages, assistant)
        }
    }

    fun stop() {
        if (!canStop) return
        canStop = false
        replyJob?.cancel()
    }

    fun rename(id: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            try {
                dao.rename(id, name.trim().take(100))
            } catch (_: Exception) {
                notice = "$appName couldn’t rename this chat."
            }
        }
    }

    fun setPinned(id: String, pinned: Boolean) {
        viewModelScope.launch {
            try {
                dao.setPinned(id, pinned)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = if (pinned) "Couldn’t pin this chat." else "Couldn’t unpin this chat."
            }
        }
    }

    fun delete(id: String) {
        if (busy) return
        viewModelScope.launch {
            try {
                dao.delete(id)
                if (selectedId.value == id) newChat()
            } catch (_: Exception) {
                notice = "$appName couldn’t delete this chat."
            }
        }
    }

    fun refreshModels(provider: Provider) {
        if (provider !in configured || provider in loadingModels || editingKey == provider) return
        loadingModels = loadingModels + provider
        modelErrors = modelErrors - provider
        viewModelScope.launch {
            try {
                models = models + (provider to api.listModels(provider, loadKey(provider)))
            } catch (failure: ChatFailure) {
                modelErrors = modelErrors + (provider to (failure.message ?: "Couldn’t load models."))
            } finally {
                loadingModels = loadingModels - provider
            }
        }
    }

    fun resetKeyError() {
        keyError = null
        keyCanSkipValidation = false
    }

    fun saveKey(provider: Provider, input: String, validate: Boolean, onSaved: () -> Unit) {
        val key = input.trim()
        if (editingKey != null || provider in loadingModels) return
        resetKeyError()
        if (key.isEmpty() || key.length > 4096 || key.any { it !in '!'..'~' }) {
            keyError = "Paste a valid API key without spaces."
            return
        }
        editingKey = provider
        viewModelScope.launch {
            try {
                val available = if (validate) api.connect(provider, key) else null
                withContext(Dispatchers.IO) { vault.save(provider, key) }
                configured = configured + provider
                modelErrors = modelErrors - provider
                models = if (available == null) models - provider else models + (provider to available)
                if (draftModel == null) available?.preferred(provider)?.let(::rememberModel)
                onSaved()
            } catch (failure: ChatFailure) {
                keyError = failure.message
                keyCanSkipValidation = true
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                keyError = "Android couldn’t store this key. Try again."
            } finally {
                editingKey = null
            }
        }
    }

    fun removeKey(provider: Provider) {
        if (editingKey != null || provider in loadingModels) return
        editingKey = provider
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { vault.remove(provider) }
                configured = configured - provider
                models = models - provider
                modelErrors = modelErrors - provider
                if (draftModel?.provider == provider) rememberModel(null)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                notice = "Android couldn’t remove this key."
            } finally {
                editingKey = null
            }
        }
    }

    private fun startReply(
        onPreparationFailure: () -> Unit = {},
        prepare: suspend () -> PendingReply
    ) {
        busy = true
        val previousId = selectedId.value
        replyJob = viewModelScope.launch {
            try {
                val reply = database.withTransaction { prepare() }
                if (selectedId.value == previousId) select(reply.chat.id, preserveDraft = previousId == null)
                canStop = true
                generate(reply)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                onPreparationFailure()
                notice = "$appName couldn’t save this chat. Try again."
            } finally {
                canStop = false
                busy = false
                liveReply = null
            }
        }
    }

    private suspend fun generate(reply: PendingReply) {
        val content = StringBuilder()
        var status = MessageStatus.STOPPED
        var error: String? = null
        var savedAt = android.os.SystemClock.elapsedRealtime()
        try {
            val model = checkNotNull(reply.chat.model)
            val key = loadKey(model.provider)
            val turns = reply.history.filter {
                it.role == Role.USER || it.status == MessageStatus.COMPLETE
            }.map { ChatTurn(it.role, it.text) }
            api.stream(model, key, turns).collect { delta ->
                content.append(delta)
                liveReply = LiveReply(reply.message.id, content.toString())
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - savedAt >= 500) {
                    dao.update(reply.message.copy(text = content.toString()))
                    savedAt = now
                }
            }
            status = MessageStatus.COMPLETE
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: ChatFailure) {
            status = MessageStatus.FAILED
            error = failure.message
        } catch (_: Exception) {
            status = MessageStatus.FAILED
            error = "$appName couldn’t finish this reply. You can retry."
        } finally {
            withContext(NonCancellable) {
                dao.update(reply.message.copy(text = content.toString(), status = status, error = error))
            }
        }
    }

    private suspend fun loadKey(provider: Provider): String {
        val key = try {
            withContext(Dispatchers.IO) { vault.read(provider) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            throw ChatFailure("Android couldn’t unlock your ${provider.label} key. Replace it in Settings.")
        }
        return key ?: throw ChatFailure("Add your ${provider.label} API key in Settings, then retry.")
    }

    private fun select(id: String?, preserveDraft: Boolean = false) {
        if (selectedId.value != id && !preserveDraft) draft = ""
        savedState["selectedChat"] = id
    }

    private fun canUse(model: ChatModel?): Boolean =
        model != null && model.provider in configured

    private fun rememberModel(model: ChatModel?) {
        draftModel = model
        viewModelScope.launch {
            try {
                preferences.edit { saved ->
                    if (model == null) {
                        saved.remove(defaultProviderPreference)
                        saved.remove(defaultModelPreference)
                        saved.remove(defaultLabelPreference)
                    } else {
                        saved[defaultProviderPreference] = model.provider.name
                        saved[defaultModelPreference] = model.id
                        saved[defaultLabelPreference] = model.label
                    }
                }
            } catch (_: IOException) {
                notice = "$appName couldn’t save the default model."
            }
        }
    }

    private fun List<ChatModel>.preferred(provider: Provider): ChatModel? {
        return firstOrNull { it.id.equals(provider.preferredModelId, ignoreCase = true) }
            ?: if (provider.offersUncensoredModels) firstOrNull { it.isUncensoredVariant } ?: firstOrNull()
            else firstOrNull()
    }

    private fun blankReply(chatId: String, position: Int) =
        Message(uuid(), chatId, position, Role.ASSISTANT, "", MessageStatus.STREAMING)

    private fun titleFrom(prompt: String): String {
        val line = prompt.lineSequence().first().trim()
        return if (line.length > 58) "${line.take(55).trimEnd()}…" else line
    }

    private fun uuid() = UUID.randomUUID().toString()

    private data class PendingReply(val chat: Conversation, val history: List<Message>, val message: Message)

    companion object {
        const val MAX_PROMPT_CHARS = 32_000
    }
}
