package com.eggman.backstage.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.agent.api.TaskSnapshot
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.ui.chat.ChatTasks
import com.eggman.backstage.ui.chat.Transcript
import com.eggman.backstage.ui.settings.SettingsStores
import com.eggman.backstage.voice.ReplySpeaker
import com.eggman.backstage.voice.Speaker
import com.eggman.backstage.voice.SpeechCapture
import com.eggman.backstage.voice.SpeechResult
import com.eggman.backstage.voice.VoiceSession
import com.eggman.backstage.files.MessageFiles
import com.eggman.backstage.files.SharedFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AgentViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, SavedStateHandle())

    val settings = SettingsStores.get(app)
    /** The composer's draft, shared with the other chat surface and persisted ([ComposerDraft]). */
    private val drafts = ComposerDrafts.get(app)
    /** Chat threads: the in-app chat and the popup chat show and continue the same current thread. */
    val threads: com.eggman.backstage.data.ChatThreadStore = com.eggman.backstage.data.ChatThreads.get(app)
    val threadId: StateFlow<String> get() = threads.currentId
    /** The chat history list is shown instead of the transcript. */
    val showThreads = MutableStateFlow(false)
    /** Bumped when the composer should take focus (a thread is reopened: type to continue it). */
    val composerFocus = MutableStateFlow(0)

    private val _agent = MutableStateFlow(AgentState())
    val agent: StateFlow<AgentState> = _agent.asStateFlow()

    private val _transcript = MutableStateFlow(Transcript())
    val transcript: StateFlow<Transcript> = _transcript.asStateFlow()

    private val _draft = MutableStateFlow("")
    /** The composer text; change it with [updateDraft]. */
    val draft: StateFlow<String> = _draft.asStateFlow()
    /** The chips: the ONE current target shared by every chat surface and the notification ([CurrentTarget]). */
    val target = MutableStateFlow(settings.defaultTarget)
    /** What the last send did (the popup chat shows it under its field), e.g. "Task started.". */
    val lastSent = MutableStateFlow<String?>(null)
    /** Source of messages typed here (the popup chat: [Source.POPUP_CHAT]); null = chat/voice. */
    var defaultSource: Source? = null
    /** Text sent while a task runs becomes an instruction for it (the popup chat), instead of a queued task. */
    var instructWhileRunning = false
    /** Why nothing may be sent (e.g. the phone is locked), or null. */
    var sendGuard: () -> String? = { null }
    /** Why the agent may not be stopped from here (the popup chat: the phone is locked), or null. */
    var stopGuard: () -> String? = { null }
    private val _planOverride = MutableStateFlow<Boolean?>(null)
    /** null = use the Plan Mode setting; change it with [setPlanOverride]. Part of the shared draft. */
    val planOverride: StateFlow<Boolean?> = _planOverride.asStateFlow()
    val listening = MutableStateFlow(false)
    val partial = MutableStateFlow<String?>(null)
    val snackbar = MutableStateFlow<String?>(null)
    /** Files of the unsent message, shown as removable chips. */
    val draftFiles = MutableStateFlow<List<String>>(emptyList())
    private val files: DraftFiles
    /** Shared files are being copied, or the message with its pictures is being prepared. */
    val filesBusy: StateFlow<Boolean> get() = files.busy
    /** Shared files are being copied for this view; [stopAddingFiles] ends it. */
    val addingFiles = MutableStateFlow(false)
    private val adding = mutableSetOf<Job>()
    val coreInstalled = MutableStateFlow(AgentAccess.controller() != null)
    val screen = MutableStateFlow(EntryRouter.Screen.CHAT)
    /** The group [EntryRouter.Screen.SETTINGS] shows. */
    internal val settingsGroup = MutableStateFlow(com.eggman.backstage.ui.settings.SettingsGroup.MODEL)
    val revealMcpTools = MutableStateFlow(false)
    /** Source of the next submission when it is started by an entry point (assist, share, tile). */
    private var entrySource: Source? = null
    private var micJob: Job? = null
    /** The composer text came from speech since the last send: the replies are read aloud (ReplySpeaker). */
    private var draftFromVoice = false
    /** A voice entry waiting for the microphone permission (survives rotation with the ViewModel). */
    private var pendingVoice: EntryRouter.Action? = null

    private var loadedThread: String? = null

    init {
        // An activity's saved state wins when it is newer than the stored draft (a write lost with the process).
        ComposerDraft.decode(saved.get<String>(SAVED_DRAFT))?.let(drafts::restore)
        files = DraftFiles.get(app)
        files.takeMissing().takeIf { it.isNotEmpty() }?.let { tell("No longer there: " + it.joinToString(", ") + ". Share the files again.") }
        applyDraft(drafts.state.value)
        loadThread(threads.currentId.value)
        viewModelScope.launch { drafts.state.collect { applyDraft(it) } }
        viewModelScope.launch {
            threads.currentId.collect { id -> if (id != loadedThread) loadThread(id) }
        }
        viewModelScope.launch {
            while (AgentAccess.controller() == null) delay(500)
            coreInstalled.value = true
            AgentAccess.state().collect { st ->
                _agent.value = st
                if (belongsToThread(st.current)) _transcript.update { it.onSnapshot(st.current) }
            }
        }
    }

    private fun applyDraft(d: ComposerDraft) {
        _draft.value = d.text
        _planOverride.value = d.planOverride
        draftFiles.value = d.files
        saved[SAVED_DRAFT] = d.encode()
    }

    /** Shows [id]'s stored transcript plus the live task when it belongs to that thread. */
    private fun loadThread(id: String) {
        loadedThread = id
        var t = Transcript.fromThread(threads.get(id))
        _agent.value.current?.takeIf { belongsToThread(it) }?.let { t = t.onSnapshot(it) }
        _transcript.value = t
    }

    private fun belongsToThread(s: TaskSnapshot?): Boolean = s != null && ChatTasks.belongs(s, threads.currentId.value)

    /** The current task when it belongs to the chat on the screen: the only one the composer answers, steers and stops. */
    private fun shownTask(): TaskSnapshot? = ChatTasks.shown(_agent.value, threads.currentId.value)

    /** The composer text changed (typing, a chip, speech). An emptied field drops text another app put there. */
    fun updateDraft(text: String) {
        drafts.update { d -> if (text.isBlank()) d.copy(text = text, prefilled = null, attachments = emptyMap()) else d.copy(text = text) }
    }

    /** The user cleared the field. */
    fun clearDraft() = updateDraft("")

    fun setPlanOverride(value: Boolean?) {
        drafts.update { it.copy(planOverride = value) }
    }

    /** [sent] went out; what the user changed since then stays in the composer. */
    private fun sentDraft(sent: ComposerDraft, keepFiles: Boolean = false) {
        drafts.update { it.without(sent, keepFiles) }
    }

    /** A notice for the in-app chat and for the popup chat. */
    private fun tell(text: String) {
        snackbar.value = text
        lastSent.value = text
    }

    // ---- files of the message ----------------------------------------------------------------------

    /** Copies shared files next to the unsent message, out of reach of every task. Nothing is sent. */
    private fun addFiles(action: EntryRouter.Action.Files) {
        // The text is there at once: a long copy must not change what the user types meanwhile.
        action.text?.let { drafts.update { d -> d.withForeign(it.text, it.attachment) } }
        val job = viewModelScope.launch {
            try {
                files.work { unsent ->
                    val room = EntryRouter.MAX_FILES - drafts.state.value.files.size
                    val copied = SharedFiles.copy(getApplication(), action.uris.take(room), unsent)
                    drafts.update { d ->
                        val more = d.copy(files = d.files + copied.names)
                        // An empty field gets a start that is not taken for the user's own words.
                        if (d.text.isNotBlank() || copied.names.isEmpty()) more
                        else more.withForeign(if (copied.names.size == 1) "Help me with this file: " else "Help me with these files: ", null)
                    }
                    val left = action.refused + maxOf(0, action.uris.size - room)
                    val problems = copied.problems + if (left > 0) listOf("$left files were left out (at most ${EntryRouter.MAX_FILES}, and only files that other apps hand over)") else emptyList()
                    // Without problems the chips say enough; a message at the bottom would cover the Send button.
                    if (problems.isNotEmpty()) tell("Not added: " + problems.take(3).joinToString("; ") + if (problems.size > 3) "; …" else "")
                }
            } finally {
                adding -= coroutineContext.job
                addingFiles.value = adding.isNotEmpty()
            }
        }
        if (job.isActive) { adding += job; addingFiles.value = true }
    }

    /** Ends the copying of shared files; files of earlier shares stay with the message. */
    fun stopAddingFiles() {
        adding.toList().forEach { it.cancel() }
        tell("Stopped. The files were not added.")
    }

    /** A chip's remove button: the copy goes too. */
    fun removeDraftFile(name: String) = files.remove(name)

    // ---- chat threads ------------------------------------------------------------------------------

    /** "New chat": a new, empty thread; the old one stays in the chat history. */
    fun newChat() {
        threads.newThread()
        showThreads.value = false
    }

    /** Reopens a thread: its transcript is shown and the next message continues it. */
    fun openThread(id: String) {
        if (!threads.select(id)) return
        showThreads.value = false
        screen.value = EntryRouter.Screen.CHAT
        composerFocus.value += 1
    }

    fun renameThread(id: String, title: String) = threads.rename(id, title)

    fun deleteThread(id: String) = threads.delete(id)

    /** Remember a voice entry until the microphone permission is answered. */
    fun awaitMicPermission(action: EntryRouter.Action, source: Source?) {
        pendingVoice = action
        handle(EntryRouter.Action.Open(EntryRouter.Screen.CHAT), source)
    }

    /**
     * The permission dialog is answered. Granting it is not consent to run what the microphone hears: only our
     * own tile/widget entry ([EntryRouter.Action.Voice]) auto-submits, as it would have without the dialog.
   */
    fun onMicPermission(granted: Boolean) {
        val action = pendingVoice ?: return
        pendingVoice = null
        if (granted) startVoice(autoSubmit = EntryRouter.autoSubmits(action))
    }

    fun handle(action: EntryRouter.Action, source: Source? = null) {
        entrySource = source
        when (action) {
            EntryRouter.Action.None -> Unit
            EntryRouter.Action.Voice -> {
                screen.value = EntryRouter.Screen.CHAT
                startVoice(autoSubmit = true)
            }
            EntryRouter.Action.VoiceDraft -> {
                // Started by another app or a link: never run what the microphone hears without a tap on Send.
                screen.value = EntryRouter.Screen.CHAT
                startVoice(autoSubmit = false)
            }
            is EntryRouter.Action.Open -> screen.value = action.screen
            is EntryRouter.Action.Prefill -> {
                screen.value = EntryRouter.Screen.CHAT
                drafts.update { it.withForeign(action.text, action.attachment) }
                snackbar.value = "Review the text, then press send"
            }
            is EntryRouter.Action.Files -> {
                screen.value = EntryRouter.Screen.CHAT
                addFiles(action)
            }
        }
    }

    fun send(fromVoice: Boolean = false) = send(fromVoice, shownTask = null)

    /** The composer passes its rendered snapshot when its text could answer an approval. */
    fun send(fromVoice: Boolean, shownTask: TaskSnapshot?) {
        val text = draft.value.trim()
        if (text.isEmpty()) return
        val d = drafts.state.value
        sendGuard()?.let { lastSent.value = it; return }
        val spoken = fromVoice || draftFromVoice
        val current = shownTask()
        val mode = Composer.mode(current)
        if (mode == Composer.Mode.ANSWER) {
            draftFromVoice = false
            if (current?.question?.confirm == true) {
                val shown = shownTask?.question?.takeIf { shownTask.status == TaskStatus.WAITING_FOR_USER && it.confirm }
                if (shown == null) {
                    snackbar.value = "Review the current question in Backstage before approving it."
                    return
                }
                answer(text, shownTask.id, shown.text)
            } else answer(text)
            return
        }
        if (filesBusy.value) { tell("The files are still being prepared. Send the message when they are there."); return }
        draftFromVoice = false
        if (current != null && mode == Composer.Mode.RESUME) {
            val told = tellTask(current, d) { AgentAccess.resume(current.id, it, ownWords(text, d.prefilled)) }
            if (told == Told.GONE) tell("The task is no longer paused")
            if (told == Told.DONE) lastSent.value = "Instruction added; the task continues."
            return
        }
        if (instructWhileRunning && current != null && current.status == TaskStatus.RUNNING) {
            val told = tellTask(current, d) { AgentAccess.instruct(current.id, it, ownWords(text, d.prefilled)) }
            if (told == Told.DONE) lastSent.value = "Instruction added to the running task."
            if (told != Told.GONE) return
        }
        val thread = threads.currentId.value
        val request = TaskRequest(
            prompt = text,
            source = entrySource ?: defaultSource ?: if (fromVoice) Source.VOICE else Source.CHAT,
            // The chips' target, unless the message itself names the other screen ("on my phone", "on DeX").
            target = com.eggman.backstage.entry.CurrentTarget.forMessage(target.value, text),
            planMode = planOverride.value,
            // The thread this message continues: the agent picks up that conversation.
            attachments = d.attachments + (AgentControllerImpl.THREAD_KEY to thread),
            timeoutMs = settings.taskTimeLimitMin.takeIf { it > 0 }?.let { it * 60_000L },
            waiverText = ownWords(text, d.prefilled),
        )
        if (d.files.isEmpty()) { submit(request, spoken, d); return }
        viewModelScope.launch {
            files.work {
                // An empty chat stays, with the files it gets here, when the user opens another one meanwhile.
                threads.hold(thread)
                try { sendWithFiles(request, spoken, d, thread) } finally { threads.release(thread) }
            }
        }
    }

    private suspend fun sendWithFiles(request: TaskRequest, spoken: Boolean, d: ComposerDraft, thread: String) {
        val published = files.publish(d.files, thread).getOrElse { tell(it.message.orEmpty()); return }
        var sent = false
        try {
            val attachments = withContext(Dispatchers.IO) { MessageFiles.attachments(published.files) }
            val blocked = sendGuard()
            if (blocked != null) lastSent.value = blocked
            else sent = submit(request.copy(attachments = request.attachments + attachments), spoken, d)
        } finally {
            if (!sent) published.undo()
        }
    }

    private enum class Told { DONE, FAILED, GONE }

    /** Gives the message [d] to the active [task] with [give]. Its files get into the task's chat, where it opens them by name. */
    private fun tellTask(task: TaskSnapshot, d: ComposerDraft, give: (String) -> Boolean): Told {
        val text = d.text.trim()
        val published = files.publish(d.files, ChatTasks.thread(task) ?: threads.currentId.value).getOrElse { tell(it.message.orEmpty()); return Told.FAILED }
        val names = published.files.joinToString(", ") { it.name }
        if (!give(if (names.isEmpty()) text else "$text\n\nAdded to this chat's files: $names")) {
            published.undo()
            return Told.GONE
        }
        _transcript.update { it.onAnswer(text) }
        sentDraft(d)
        return Told.DONE
    }

    /** False when nothing was sent: the message [d] stays in the composer. */
    private fun submit(request: TaskRequest, spoken: Boolean, d: ComposerDraft): Boolean {
        val handle = AgentAccess.submit(request)
        if (handle == null) {
            tell("The agent core is not installed in this build")
            return false
        }
        if (spoken) ReplySpeaker.markVoice(handle.id)
        lastSent.value = "Task started."
        sentDraft(d)
        entrySource = null
        return true
    }

    fun answer(text: String) {
        val current = shownTask() ?: return
        val question = current.question?.takeIf { current.status == TaskStatus.WAITING_FOR_USER } ?: return
        if (question.confirm) {
            snackbar.value = "Review the current question in Backstage before approving it."
            return
        }
        answer(text, current.id, question.text)
    }

    /** Buttons pass the snapshot they rendered, so a stale view cannot approve a newer question. */
    fun answer(text: String, taskId: String, completeQuestionText: String) {
        sendGuard()?.let { lastSent.value = it; return }
        val d = drafts.state.value
        // A button's answer is the user's choice; a typed one can hold text another app put into the field.
        val own = if (text == d.text.trim()) ownWords(text, d.prefilled) else text
        if (!AgentAccess.answerFromUi(text, taskId, completeQuestionText, own)) {
            snackbar.value = "This question is no longer current. Review the current question before answering."
            return
        }
        if (shownTask()?.id == taskId) _transcript.update { it.onAnswer(text) }
        // A button answers without the text field: what is typed there stays.
        if (text == d.text.trim()) sentDraft(d, keepFiles = true)
        lastSent.value = "Answer sent."
    }

    fun stop() { shownTask()?.let { stopTask(it.id) } }

    /** Stops one task, also one of another chat. */
    fun stopTask(id: String) = AgentAccess.cancel(id)

    /** The popup chat's Stop: the running task and the queue; the desktop keeps running. */
    fun stopAgent() {
        stopGuard()?.let { lastSent.value = it; return }
        com.eggman.backstage.agent.SessionStop.stopAgent(AgentAccess.controller())
        lastSent.value = com.eggman.backstage.ui.minichat.MiniChatModel.STOPPED_NOTICE
    }


    /** Picks up a target chosen on another surface (the chips are one shared setting). */
    fun refreshTarget() {
        target.value = settings.defaultTarget
    }

    /** Pause a running task between steps, or let a paused one continue. */
    fun togglePause() {
        val s = shownTask() ?: return
        if (s.paused) AgentAccess.resume(s.id) else AgentAccess.pause(s.id)
    }


    fun startVoice(autoSubmit: Boolean) {
        if (micJob?.isActive == true) {
            micJob?.cancel()
            return
        }
        micJob = viewModelScope.launch {
            Speaker.stop()
            VoiceSession.active.value = true
            try {
                val r = SpeechCapture.listenOnce(
                    getApplication(), settings.preferOnDeviceStt,
                    onPartial = { partial.value = it }, onListening = { listening.value = it },
                )
                when (r) {
                    is SpeechResult.Text -> onSpeech(r.text, autoSubmit)
                    is SpeechResult.Error -> snackbar.value = r.message
                    SpeechResult.NoMatch -> snackbar.value = "Didn't catch that — try again"
                }
            } finally {
                partial.value = null
                listening.value = false
                VoiceSession.active.value = false
            }
        }
    }

    /** Speech goes below what the user already typed. What waits there (text, shared files) is never sent by voice alone. */
    internal fun onSpeech(heard: String, autoSubmit: Boolean) {
        val before = drafts.state.value
        val waiting = !before.isEmpty || filesBusy.value
        updateDraft(if (before.text.isBlank()) heard else before.text.trimEnd() + " " + heard)
        draftFromVoice = true
        if (autoSubmit && !waiting) send(fromVoice = true)
        else if (autoSubmit) tell("Review the message, then press send")
    }

    suspend fun history(): List<TaskSnapshot> = runCatching { AgentAccess.controller()?.history(100) }.getOrNull().orEmpty()

    fun rerun(s: TaskSnapshot) {
        // The prompt can hold text of another app; only what is known to be the user's own counts as that.
        val prompt = s.request.prompt
        drafts.update { it.copy(text = prompt, prefilled = prompt.takeIf { s.request.waiverText?.trim() != prompt.trim() }, attachments = emptyMap()) }
        target.value = s.request.target
        screen.value = EntryRouter.Screen.CHAT
    }

    /** A chip: the current target for every surface (persisted, [CurrentTarget]). */
    fun setTarget(t: Target) {
        target.value = t
        settings.defaultTarget = t
        com.eggman.backstage.shell.ShellLifecycle.onTargetChosen(t)
    }

    companion object {
        private const val SAVED_DRAFT = "composer_draft"
        /**
         * The part of [text] the user typed or spoke: without the [prefilled] text another app or a link supplied.
         * null (no waiver) when that text is edited and cannot be told apart from the user's own.
       */
        fun ownWords(text: String, prefilled: String?): String? {
            val p = prefilled?.trim()?.takeIf { it.isNotEmpty() } ?: return text
            val at = text.indexOf(p)
            if (at < 0) return null
            return text.removeRange(at, at + p.length).trim()
        }
    }
}
