package ai.antigem.data.teams.chats

import ai.antigem.data.teams.ChatItem
import ai.antigem.data.teams.ChatKind
import ai.antigem.data.teams.ChatLine
import ai.antigem.data.teams.Letter
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TeamChat
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.data.teams.mail.Scheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Turn-taking in groups, team chats and side chats (docs/teams/03-conversations.md § Turn-taking): one round of answers
 * per user message, one speaker at a time, chains of @mentions (≤ 3 hops), ≤ 6 member lines per user message, the
 * user's queued messages, holds and Stop. Members act only on letters ([Scheduler] runs them).
 */
object ChatEngine {
    const val MAX_HOPS = 3
    const val MAX_LINES_PER_ROUND = 6
    /** Members answering at once in one chat (the room renders each as its own live block). */
    const val MAX_PARALLEL = 6
    /** Member lines in a side chat since the user last spoke anywhere in it. */
    const val MAX_SIDE_LINES = 6

    private val c get() = TeamCore

    private class Round(val chatId: String, val userSeq: Long, val everyone: Boolean, val addressed: Set<String>, val serial: Boolean) {
        val queue = ArrayDeque<Pair<String, String>>() // member → why
        var hops = 0
        var lines = 0
        /** Members working on this round right now; more than one once turns run in parallel. */
        val speaking = linkedSetOf<String>()
    }

    /**
     * May another member start in this round? A round of explicit `@mentions` runs strictly one turn at a time, in
     * mention order (a handoff waits for the line it answers); `@all` and single answers fill the free seats.
     */
    fun canStart(serial: Boolean, speaking: Int, max: Int = MAX_PARALLEL): Boolean =
        speaking < max && (!serial || speaking == 0)

    /** May the user's waiting messages start a new round? Only when this round has nothing left to say or queue. */
    fun canStartNextRound(speaking: Int, queued: Int, waiting: Int): Boolean =
        speaking == 0 && queued == 0 && waiting > 0

    /** The one-line presence in a turn's header: "Active right now: @Agy (working), @DS (working)." */
    fun presenceLine(names: List<String>): String =
        if (names.isEmpty()) "Active right now: nobody else."
        else "Active right now: " + names.joinToString(", ") { "@$it (working)" } + "."

    private val rounds = ConcurrentHashMap<String, Round>()
    private val _speaking = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /** Chat id → the members speaking now (the "Raj is working…" row). */
    val speaking: StateFlow<Map<String, List<String>>> = _speaking.asStateFlow()
    private val _queued = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /** Chat id → the user's messages waiting for the speaker to finish (the strip above the composer). */
    val queued: StateFlow<Map<String, List<String>>> = _queued.asStateFlow()

    private fun publish() {
        _speaking.value = rounds.mapNotNull { (k, r) -> r.speaking.takeIf { it.isNotEmpty() }?.let { k to it.toList() } }.toMap()
    }

    /** Chat id → members with a turn running there right now (the presence line the other members read). */
    private val active = ConcurrentHashMap<String, MutableSet<String>>()

    /** A member's turn in [chatId] began or ended: a seat waiting in the queue does not count as active. */
    @Synchronized
    fun setActive(chatId: String, memberId: String, on: Boolean) {
        val set = active.getOrPut(chatId) { linkedSetOf() }
        if (on) set.add(memberId) else set.remove(memberId)
        if (set.isEmpty()) active.remove(chatId)
    }

    /** Members running a turn in [chatId] now, in the order they started (the reader included). */
    @Synchronized
    fun activeIn(chatId: String): List<String> = active[chatId]?.toList().orEmpty()

    // ------------------------------------------------------------------ the user

    /** The user writes in [chatId] (a group, team chat, or a side chat they joined). */
    @Synchronized
    fun postUser(chatId: String, text: String, replyTo: Long? = null) {
        val chat0 = c.db.chat(chatId) ?: return
        val chat = if (chat0.kind == ChatKind.SIDE) chat0.copy(kind = ChatKind.GROUP, hostId = chat0.memberIds.firstOrNull()).also { c.db.putChat(it) } else chat0
        // "/task @Raj fix the login": a task for that member (or the host), its card in this chat
        if (text.trimStart().startsWith("/task ", true)) {
            val body = text.trimStart().substring(6).trim()
            val mt = ChatRouter.mentions(body, c.members.value, c.teams.value)
            val to = mt.teams.firstOrNull() ?: mt.members.firstOrNull() ?: chat.hostId ?: chat.memberIds.firstOrNull() ?: return
            c.db.addLine(ChatLine(chatId = chatId, speaker = "user", text = text))
            val brief = body.replace(Regex("(?<![\\w@])@[\\p{L}\\p{N}_-]+\\s*"), "").trim().ifBlank { body }
            ai.antigem.data.teams.tasks.TaskEngine.create(ai.antigem.data.teams.tasks.TaskEngine.NewTask(requester = "user", requesterSession = null,
                to = to, title = "", brief = brief, cardChat = chatId, userWords = text))
                .onFailure { note(chatId, "Could not make the task: ${it.message}", null) }
            c.bump()
            return
        }
        val busy = rounds[chatId]?.speaking?.isNotEmpty() == true
        if (busy) {
            _queued.value = _queued.value + (chatId to (_queued.value[chatId].orEmpty() + text))
            return
        }
        startRound(chat, text, replyTo)
    }

    fun dropQueued(chatId: String, index: Int) {
        val list = _queued.value[chatId].orEmpty().toMutableList()
        if (index in list.indices) list.removeAt(index)
        _queued.value = _queued.value + (chatId to list)
    }

    private fun startRound(chat: TeamChat, text: String, replyTo: Long?) {
        val seq = c.db.addLine(ChatLine(chatId = chat.id, speaker = "user", text = text, replyTo = replyTo))
        c.db.putChat(chat.copy(lastReadSeq = seq, updatedAt = System.currentTimeMillis()))
        val replied = replyTo?.let { r -> c.db.line(r) }?.takeIf { it.chatId == chat.id }
        val replySpeaker = replied?.speaker
        // a reply that starts like a correction is feedback for that member (docs/teams/05-growth.md)
        if (replied != null && c.member(replied.speaker) != null) ai.antigem.data.teams.growth.Growth.onChatReply(chat, replied, text)
        val pick = ChatRouter.pick(chat, text, replySpeaker, c.members.value, c.teams.value) { id -> unavailable(id) }
        pick.notes.forEach { note(chat.id, it, seq) }
        val round = Round(chat.id, seq, pick.everyone, pick.responders.toSet(), pick.strict)
        pick.responders.forEachIndexed { i, id ->
            val why = when {
                pick.everyone -> "The user asked everyone in this chat. Say only what is new compared with what others already said; answer PASS alone if you have nothing to add."
                replySpeaker == id -> "The user replied to your line."
                id == chat.hostId && pick.responders.size == 1 && !text.contains("@") -> "You host this chat: answer the user. Pull a colleague in by writing @Name when they own the topic."
                else -> "The user mentioned you: \"${mentionExcerpt(text, c.member(id)?.name ?: "you")}\". Do the part addressed to you."
            }
            round.queue.addLast(id to why)
        }
        rounds[chat.id] = round
        c.bump()
        next(chat.id)
    }

    // ------------------------------------------------------------------ rounds

    @Synchronized
    private fun next(chatId: String, finished: String? = null) {
        val round = rounds[chatId] ?: return
        if (finished != null) round.speaking.remove(finished)
        // the user wrote meanwhile: their messages go out together once this round is fully done (the strict
        // @mention queue is finished first, never skipped)
        val waiting = _queued.value[chatId].orEmpty()
        if (canStartNextRound(round.speaking.size, round.queue.size, waiting.size)) {
            _queued.value = _queued.value - chatId
            rounds.remove(chatId)
            publish()
            c.db.chat(chatId)?.let { startRound(it, waiting.joinToString("\n\n"), null) }
            return
        }
        if (round.lines >= MAX_LINES_PER_ROUND && round.queue.isNotEmpty()) {
            round.queue.clear()
            note(chatId, "The team is waiting for you.", round.userSeq, level = 1)
        }
        // fill the free seats: several members can work on the same round at once, one at a time for @mentions
        var started = false
        while (canStart(round.serial, round.speaking.size) && round.queue.isNotEmpty()) {
            val (memberId, why) = round.queue.removeFirst()
            round.speaking.add(memberId)
            c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = memberId, kind = "message", chatId = chatId,
                from = "core", text = why, priority = 2, rootId = round.userSeq.toString()))
            started = true
        }
        publish()
        if (round.speaking.isEmpty() && round.queue.isEmpty()) {
            rounds.remove(chatId)
            c.bump()
            return
        }
        if (started) Scheduler.kick()
    }

    /**
     * A member's turn in [chatId] ended with [text] (null: it failed with [error]). Posts its line, follows its
     * @mentions, and moves the round on; a side-chat answer goes back to whoever asked.
     */
    @Synchronized
    fun onMemberSpoke(chatId: String, m: Member, text: String?, digest: String?, letters: List<Letter>, error: String?,
                      items: List<ChatItem> = emptyList(), durationMs: Long? = null) {
        val chat = c.db.chat(chatId)
        if (chat == null) {
            // the chat was deleted mid-turn: still clear the speaking member so the round does not leak
            next(chatId, finished = m.id)
            c.bump()
            return
        }
        val round = rounds[chatId]
        val pass = text != null && ChatRouter.isPass(text)
        if (text != null && text.isNotBlank() && !pass) {
            val level = when {
                chat.kind == ChatKind.SIDE -> 0
                // the outcome of work handed out for the user: the one message they hear about
                letters.any { it.kind == "report" } -> 2
                round == null -> 1
                round.everyone -> if (round.lines == 0) 2 else 1
                m.id in round.addressed && round.hops == 0 -> 2
                else -> 1
            }
            val mentions = ChatRouter.mentions(text, c.members.value, c.teams.value).members
            val seq = c.db.addReply(ChatLine(chatId = chatId, speaker = m.id, text = text, mentions = mentions, digest = digest,
                level = level, round = round?.userSeq, durationMs = durationMs,
                createdAt = c.liveItems.value[chatId]?.get(m.id)?.firstSeen ?: System.currentTimeMillis()), items)
            c.db.putChat(chat.copy(updatedAt = System.currentTimeMillis()))
            c.bump()
            ai.antigem.data.teams.attention.TeamNotifier.onLine(chat, m, text, level, seq)
            if (round != null) {
                round.lines++
                // @all already addressed everyone: mentions among the answers do not start more turns
                if (chat.kind != ChatKind.SIDE && !round.everyone && round.hops < MAX_HOPS) {
                    val pulled = ChatRouter.chained(chat, m.id, text, c.members.value, c.teams.value)
                        .filter { id -> round.queue.none { it.first == id } && unavailable(id) == null }
                    if (pulled.isNotEmpty()) {
                        round.hops++
                        pulled.forEach { id ->
                            val name = c.member(id)?.name ?: "a colleague"
                            round.queue.addLast(id to "${m.name} mentioned you: \"${mentionExcerpt(text, name)}\".")
                        }
                    }
                }
            }
        } else if (error != null) {
            note(chatId, "${m.name} could not answer: ${error.take(160)}", round?.userSeq)
        } else if (pass) {
            // a quiet line, so a pinged member does not just vanish
            note(chatId, "${m.name} had nothing to add.", round?.userSeq)
        }
        // a side-chat question: the answer resumes the asker where it asked
        for (l in letters) {
            val back = l.replyToSession ?: continue
            if (l.from == "user" || l.from == "core") continue
            val asker = c.member(l.from) ?: continue
            val answer = when {
                text == null -> "${m.name} could not answer (${error?.take(100)})."
                pass -> "${m.name} had nothing to add."
                else -> "${m.name} answered in your side chat: \"$text\""
            }
            c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = asker.id, kind = "answer", from = m.id,
                text = answer, replyToSession = back, priority = 3))
        }
        if (round != null && m.id in round.speaking) next(chatId, finished = m.id) else c.bump()
        Scheduler.kick()
    }

    /** Stop: the speaker stops, nobody else answers this message, the queue is cleared. */
    @Synchronized
    fun stop(chatId: String) {
        val round = rounds.remove(chatId)
        _queued.value = _queued.value - chatId
        c.db.pendingLetters().filter { it.chatId == chatId }.let { list -> c.db.markDelivered(list.map { it.id }) }
        round?.speaking?.forEach { memberId -> Scheduler.stopTurn(memberId, chatId) }
        publish()
        c.bump()
    }

    fun hold(chatId: String, memberId: String, on: Boolean) {
        val chat = c.db.chat(chatId) ?: return
        c.db.putChat(chat.copy(holds = if (on) chat.holds + memberId else chat.holds - memberId))
        c.bump()
    }

    // ------------------------------------------------------------------ members writing (team_message)

    /**
     * [from] writes [text] to [toWho] from its session [sessionId] (docs/teams/03-conversations.md § Side chats): a
     * colleague (side chat, the answer comes back as a turn where it asked), a team (its chat, the lead answers), or a chat
     * it is in. Returns what the tool tells the member.
     */
    fun memberWrites(from: Member, sessionId: String, toWho: String, text: String): String {
        val members = c.members.value
        val target = members.firstOrNull { it.name.equals(toWho.removePrefix("@").trim(), true) || it.id == toWho }
        if (target != null) {
            if (target.id == from.id) return "That's you."
            val side = sideChatOf(from.id, target.id)
            val since = c.db.lines(side.id, side.lastReadSeq, 50).count { it.speaker != "user" }
            if (since >= MAX_SIDE_LINES) return "You and ${target.name} already wrote $since lines without the user. Stop here and tell your requester what you agreed."
            unavailable(target.id)?.let { return "${target.name} can't answer now ($it). Ask your lead, or go on without them." }
            c.db.addLine(ChatLine(chatId = side.id, speaker = from.id, text = text, level = 0))
            c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = target.id, kind = "message", chatId = side.id,
                from = from.id, text = "${from.name} wrote to you in your side chat.", replyToSession = sessionId, priority = 4))
            c.db.addActivity("side", "${from.name} → ${target.name}: ${text.take(100)}", memberId = from.id, chatId = side.id)
            Scheduler.kick()
            return "Sent to ${target.name}. The answer comes back as your next turn here. End your turn now if you need it to go on."
        }
        val team = c.teams.value.firstOrNull { it.name.replace(" ", "").equals(toWho.removePrefix("@").replace(" ", ""), true) }
        val chat = team?.let { t -> c.db.chats().firstOrNull { it.kind == ChatKind.TEAM && it.teamId == t.id } }
            ?: c.db.chats().firstOrNull { (it.id == toWho || it.title.equals(toWho, true)) && from.id in it.memberIds }
        if (chat != null) {
            val lead = team?.lead
            val withLead = if (lead != null && lead != from.id && !text.contains("@")) "@${members.firstOrNull { it.id == lead }?.name} $text" else text
            c.db.addLine(ChatLine(chatId = chat.id, speaker = from.id, text = withLead, level = 1,
                mentions = ChatRouter.mentions(withLead, members, c.teams.value).members))
            val pulled = ChatRouter.chained(chat, from.id, withLead, members, c.teams.value).filter { unavailable(it) == null }
            pulled.forEach { id ->
                c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = id, kind = "message", chatId = chat.id, from = from.id,
                    text = "${from.name} mentioned you in this chat.", replyToSession = sessionId, priority = 4))
            }
            c.bump()
            Scheduler.kick()
            return if (pulled.isEmpty()) "Posted in ${chat.title}." else "Posted in ${chat.title}; ${pulled.joinToString { id -> members.first { it.id == id }.name }} will answer. The answer comes back as your next turn here."
        }
        return "Nobody, no team and no chat of yours is called \"$toWho\". Colleagues: ${members.filter { it.id != from.id }.joinToString { it.name }}."
    }

    /** The side chat of exactly these two members (made the first time). */
    fun sideChatOf(a: String, b: String): TeamChat {
        val ids = listOf(a, b).sorted()
        c.db.chats().firstOrNull { (it.kind == ChatKind.SIDE || it.kind == ChatKind.GROUP) && it.memberIds.sorted() == ids && it.title.startsWith("◇") }
            ?.let { return it }
        val names = ids.map { id -> c.member(id)?.name ?: id }
        val chat = TeamChat(id = "c_" + UUID.randomUUID().toString().replace("-", "").take(10), kind = ChatKind.SIDE,
            title = "◇ ${names.joinToString(" & ")}", memberIds = ids)
        c.db.putChat(chat)
        return chat
    }

    /** Why [memberId] can't answer now (null: it can; busy elsewhere still can, it answers when free). */
    fun unavailable(memberId: String): String? {
        val m = c.member(memberId) ?: return "deleted"
        if (c.isPaused(m)) return "paused"
        val h = MemberHealth.check(c.vm, m)
        return if (h.ok) null else h.reason
    }

    /** The sentence around @Name in [text], for the ping letter (capped when the line has no sentence break). */
    private fun mentionExcerpt(text: String, name: String): String {
        val flat = text.replace('\n', ' ').trim()
        val at = flat.indexOf("@$name", ignoreCase = true)
        if (at < 0) return flat.take(280)
        var start = at
        while (start > 0 && flat[start - 1] !in ".!?") start--
        var end = (at + name.length + 1).coerceAtMost(flat.length)
        while (end < flat.length && flat[end] !in ".!?") end++
        return flat.substring(start, end).trim().take(280)
    }

    private fun note(chatId: String, text: String, round: Long?, level: Int = 0) {
        c.db.addLine(ChatLine(chatId = chatId, speaker = "core", text = text, level = level, round = round))
        c.bump()
    }
}
