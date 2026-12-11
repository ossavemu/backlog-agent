package dev.ossavemu.backlog.core

import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

enum class ChatRole { ME, HAIKU, NOTE }

enum class DraftState { PROPOSED, SENDING, SENT, DISCARDED, REPLACED }

/** One bubble of the mail chat. A Haiku bubble may carry a draft card. */
data class ChatEntry(
    val id: Long,
    val role: ChatRole,
    val text: String,
    val draft: MailDraft? = null,
    val draftState: DraftState? = null,
    /** Why the last send of this draft failed. */
    val draftError: String? = null,
    /** On the user's message: the files that went with it (names and choices, never the bytes). */
    val files: List<FileNote> = emptyList(),
    /** On a draft: the files the email will carry. */
    val attachments: List<MailFile> = emptyList(),
)

data class MailChatState(
    val entries: List<ChatEntry> = emptyList(),
    val thinking: Boolean = false,
    /** What Haiku is looking at in the mailbox right now, shown instead of the typing line. */
    val activity: String? = null,
)

/**
 * The mail chatroom. Each line the user writes goes to Haiku with the whole conversation; a reply may
 * carry a draft. Sending happens only from [send], i.e. only when the user taps Enviar on a draft.
 */
class MailChat(
    private val brain: MailBrain,
    private val sender: MailSender,
    private val log: MailLogStore,
    /** Answers Haiku's mailbox tools (search, recent, read); null leaves Haiku with the known contacts only. */
    private val tools: MailTools? = null,
    /** The user's writing style, learned from their sent mail; blank until learned. */
    private val style: () -> String = { "" },
    private val from: () -> String,
    private val today: () -> String,
    /** Records every step: messages (length only), tool calls, drafts, sends, discards, resets. */
    private val audit: MailAudit = MailAudit { _, _, _, _ -> },
    /** Called after each email is stored, to push the log to the hub when it is reachable. */
    private val onSent: suspend () -> Unit = {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val _state = MutableStateFlow(MailChatState())
    val state: StateFlow<MailChatState> = _state.asStateFlow()
    private val turns = Mutex()
    private val history = mutableListOf<ApiMessage>()
    private var nextId = 1L

    /** The draft Haiku proposed last, whose tool call still needs an answer in the next user turn. */
    private var openCall: String? = null
    private var openEntry: Long? = null

    /** Files marked "adjuntar" in this conversation and not sent yet: every new draft carries them. */
    private var toAttach = listOf<MailFile>()

    /**
     * One message from the user, with any [files] picked for it. Files marked analyze are handed to
     * Haiku to read; files marked attach go on the drafts that follow, until an email carries them.
     */
    suspend fun say(raw: String, files: List<MailFile> = emptyList()) {
        val text = raw.trim()
        if (text.isEmpty() && files.isEmpty()) return
        files.firstNotNullOfOrNull { fileProblem(it) }?.let { problem ->
            add(ChatEntry(nextId++, ChatRole.NOTE, problem))
            return
        }
        turns.withLock {
            add(ChatEntry(nextId++, ChatRole.ME, text, files = files.map { it.note() }))
            val read = files.filter { it.analyze }
            val attach = files.filter { it.attach }
            audit.record(
                "chat_message",
                files.joinToString(",") { it.name.take(60) }.ifBlank { null },
                "chars=${text.length}" + if (files.isEmpty()) "" else " analyze=${read.size} attach=${attach.size} bytes=${files.sumOf { it.size }}",
                null,
            )
            val call = openCall
            val attachedBefore = toAttach
            toAttach = toAttach + attach
            val said = buildString {
                append(text.ifEmpty { "(sin mensaje, solo archivos)" })
                if (read.isNotEmpty()) append("\n\n[Documentos para leer, arriba: ${read.joinToString(", ") { it.label() }}]")
                if (toAttach.isNotEmpty()) append("\n[Irán adjuntos al correo: ${toAttach.joinToString(", ") { it.label() }}]")
            }
            val user = ApiMessage(
                "user",
                listOfNotNull(call?.let { ApiBlock.toolResult(it, outcomeOf(openEntry)) }) + read.flatMap { it.readingBlocks() } + ApiBlock.text(said),
            )
            history += user
            _state.update { it.copy(thinking = true) }
            try {
                val system = mailSystemPrompt(from(), log.contacts(), today(), style())
                var turn = brain.turn(system, history.toList())
                var rounds = 0
                // Searches and reads are answered here and handed back until Haiku drafts or speaks.
                while (turn.calls.isNotEmpty() && rounds < MAX_TOOL_ROUNDS) {
                    rounds++
                    _state.update { it.copy(activity = activityOf(turn.calls)) }
                    history += turn.assistant
                    history += ApiMessage("user", answerCalls(turn))
                    turn = brain.turn(system, history.toList())
                }
                if (turn.calls.isNotEmpty()) throw TaskSourceException("Haiku consultó el correo demasiadas veces")
                turn.draft?.let { d -> audit.record("draft_proposed", d.to.joinToString(",") { it.email }, "subject=${d.subject.take(80)} chars=${d.body.length} attachments=${toAttach.size}", null) }
                if (turn.draft == null) audit.record("haiku_reply", null, "chars=${turn.text.length}", null)
                history += turn.assistant
                if (turn.draft != null) replaceOpenDraft()
                val id = nextId++
                // Every tool call must be answered in the next user turn, even one whose draft did not parse.
                openCall = turn.toolUseId
                openEntry = id.takeIf { turn.draft != null }
                val shown = turn.text.ifBlank { if (turn.draft != null) "Aquí está el borrador." else "…" }
                add(
                    ChatEntry(
                        id, ChatRole.HAIKU, shown, turn.draft, if (turn.draft != null) DraftState.PROPOSED else null,
                        attachments = if (turn.draft != null) toAttach else emptyList(),
                    ),
                )
            } catch (e: CancellationException) {
                forgetSince(user)
                toAttach = attachedBefore
                throw e
            } catch (e: Exception) {
                // Forget the failed turn so the next message is sent as if this one never went out.
                forgetSince(user)
                toAttach = attachedBefore
                openCall = call
                audit.record("haiku_reply", null, null, e)
                add(ChatEntry(nextId++, ChatRole.NOTE, "Haiku no respondió: ${e.message ?: e.toString()}. Vuelve a escribir para reintentar."))
            } finally {
                _state.update { it.copy(thinking = false, activity = null) }
            }
        }
    }

    /** Sends the draft on [entryId]. The only path by which mail leaves the phone. */
    suspend fun send(entryId: Long) {
        val entry = _state.value.entries.firstOrNull { it.id == entryId } ?: return
        val draft = entry.draft ?: return
        if (entry.draftState != DraftState.PROPOSED) return
        val to = (draft.to + draft.cc).joinToString(",") { it.email }
        val files = entry.attachments
        (draftProblem(draft) ?: attachmentsProblem(files))?.let { problem ->
            edit(entryId) { it.copy(draftError = problem) }
            audit.record("send", to, "refused: $problem", null)
            return
        }
        edit(entryId) { it.copy(draftState = DraftState.SENDING, draftError = null) }
        try {
            sender.send(draft, files)
        } catch (e: CancellationException) {
            edit(entryId) { it.copy(draftState = DraftState.PROPOSED) }
            throw e
        } catch (e: Exception) {
            edit(entryId) { it.copy(draftState = DraftState.PROPOSED, draftError = e.message ?: e.toString()) }
            audit.record("send", to, "subject=${draft.subject.take(80)}", e)
            return
        }
        audit.record("send", to, "subject=${draft.subject.take(80)} chars=${draft.body.length} attachments=${files.size}", null)
        edit(entryId) { it.copy(draftState = DraftState.SENT) }
        val sentIds = files.map { it.id }.toSet()
        toAttach = toAttach.filterNot { it.id in sentIds }
        log.record(
            MailRecord(newTaskId(), now(), from(), draft.to.map { it.email.trim() }, draft.cc.map { it.email.trim() }, draft.subject, draft.body),
            draft.to + draft.cc,
        )
        runCatching { onSent() }
    }

    /** Takes [fileId] off the draft on [entryId], and off the drafts still to come. */
    suspend fun removeAttachment(entryId: Long, fileId: String) {
        val entry = _state.value.entries.firstOrNull { it.id == entryId } ?: return
        if (entry.draftState != DraftState.PROPOSED) return
        val file = entry.attachments.firstOrNull { it.id == fileId } ?: return
        edit(entryId) { it.copy(attachments = it.attachments - file, draftError = null) }
        toAttach = toAttach.filterNot { it.id == fileId }
        audit.record("attachment_removed", file.name.take(60), "bytes=${file.size}", null)
    }

    suspend fun discard(entryId: Long) {
        val entry = _state.value.entries.firstOrNull { it.id == entryId } ?: return
        if (entry.draftState != DraftState.PROPOSED) return
        edit(entryId) { it.copy(draftState = DraftState.DISCARDED) }
        audit.record("draft_discarded", entry.draft?.to?.joinToString(",") { it.email }, entry.draft?.subject?.take(80)?.let { "subject=$it" }, null)
    }

    /** Starts a new conversation; sent mail stays in the log. */
    suspend fun reset() {
        if (_state.value.entries.isNotEmpty()) audit.record("chat_reset", null, "entries=${_state.value.entries.size}", null)
        history.clear()
        toAttach = emptyList()
        openCall = null
        openEntry = null
        _state.value = MailChatState()
    }

    /** Drops [user] and everything after it from the history (a turn that failed halfway). */
    private fun forgetSince(user: ApiMessage) {
        val at = history.lastIndexOf(user)
        if (at >= 0) while (history.size > at) history.removeAt(history.lastIndex)
    }

    /** One tool result per tool call of [turn]: tools run; a draft sent alongside them waits. */
    private suspend fun answerCalls(turn: HaikuTurn): List<ApiBlock> =
        turn.assistant.content.filter { it.type == "tool_use" }.mapNotNull { block ->
            val id = block.id ?: return@mapNotNull null
            val call = turn.calls.firstOrNull { it.id == id }
            val result = when {
                call == null -> "Primero termina las consultas; después propón el borrador."
                tools == null -> "El correo no está disponible; pide la dirección o el contexto al usuario."
                else -> runTool(call)
            }
            ApiBlock.toolResult(id, result)
        }

    /** Runs one tool and records what was looked at (the query or the email id), never what came back. */
    private suspend fun runTool(call: ToolCall): String {
        val t = tools ?: return ""
        val target = call.input.entries.joinToString(" ") { (k, v) -> "$k=${v.toString().trim('"').take(60)}" }.ifBlank { null }
        return try {
            t.run(call.name, call.input).also { audit.record(call.name, target, "chars=${it.length}", null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record(call.name, target, null, e)
            throw e
        }
    }

    private fun activityOf(calls: List<ToolCall>): String = when (calls.first().name) {
        FIND_TOOL -> "Buscando el contacto…"
        SEARCH_TOOL -> "Revisando tu correo en el Mac…"
        else -> "Consultando…"
    }

    private fun outcomeOf(entryId: Long?): String = if (entryId == null) "El borrador llegó incompleto y no se mostró; propónlo de nuevo completo." else when (_state.value.entries.firstOrNull { it.id == entryId }?.draftState) {
        DraftState.SENT -> "El usuario envió este borrador."
        DraftState.DISCARDED -> "El usuario descartó este borrador."
        else -> "El usuario vio el borrador y no lo ha enviado; sigue su mensaje."
    }

    private fun replaceOpenDraft() {
        val id = openEntry ?: return
        edit(id) { if (it.draftState == DraftState.PROPOSED) it.copy(draftState = DraftState.REPLACED) else it }
    }

    private fun add(e: ChatEntry) = _state.update { it.copy(entries = it.entries + e) }

    private fun edit(id: Long, f: (ChatEntry) -> ChatEntry) =
        _state.update { s -> s.copy(entries = s.entries.map { if (it.id == id) f(it) else it }) }
}

private const val MAX_TOOL_ROUNDS = 6

/** Sent mail and learned contacts in the phone's database. */
class MailLogStore(private val db: TaskDb, private val io: CoroutineDispatcher) {
    private val q get() = db.mailQueries
    private val addresses = ListSerializer(String.serializer())

    suspend fun record(r: MailRecord, recipients: List<Recipient>) = withContext(io) {
        db.transaction {
            q.mailInsert(r.id, r.at, r.from, AppJson.encodeToString(addresses, r.to), AppJson.encodeToString(addresses, r.cc), r.subject, r.body)
            recipients.forEach { c ->
                val email = c.email.trim().lowercase()
                val known = q.contactByEmail(email).executeAsOneOrNull()?.name.orEmpty()
                q.contactUpsert(email, c.name.trim().ifBlank { known }, r.at)
            }
        }
    }

    suspend fun contacts(): List<Recipient> = withContext(io) { q.contactAll().executeAsList().map { Recipient(it.email, it.name) } }

    suspend fun recent(limit: Long = 50): List<MailRecord> = withContext(io) { q.mailRecent(limit).executeAsList().map { it.toRecord() } }

    suspend fun unsynced(): List<MailRecord> = withContext(io) { q.mailUnsynced().executeAsList().map { it.toRecord() } }

    suspend fun markSynced(ids: List<String>, at: Long) = withContext(io) { if (ids.isNotEmpty()) q.mailMarkSynced(at, ids) }

    private fun dev.ossavemu.backlog.db.Mail_log.toRecord() = MailRecord(
        id, at, from_addr, AppJson.decodeFromString(addresses, to_addrs), AppJson.decodeFromString(addresses, cc_addrs), subject, body,
    )
}

/** Pushes the phone's unsynced mail to the hub; quietly waits when the Mac is off. Returns how many went. */
suspend fun syncMailLog(store: MailLogStore, hub: MailHubClient, now: () -> Long = { Clock.System.now().toEpochMilliseconds() }): Int {
    val pending = store.unsynced()
    if (pending.isEmpty()) return 0
    hub.upload(pending)
    store.markSynced(pending.map { it.id }, now())
    return pending.size
}
