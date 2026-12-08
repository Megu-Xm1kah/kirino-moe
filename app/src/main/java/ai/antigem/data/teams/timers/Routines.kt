package ai.antigem.data.teams.timers

import ai.antigem.data.teams.ChatKind
import ai.antigem.data.teams.ChatLine
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.Routine
import ai.antigem.data.teams.TaskStatus
import ai.antigem.data.teams.TeamChat
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamTask
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.data.teams.safety.TeamNeeds
import ai.antigem.data.teams.tasks.TaskEngine
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Routines (docs/teams/04-tasks.md § Recurring): work a member does at set times. **Only the user makes them** (or
 * accepts a member's suggestion); nothing else in Teams schedules work. They run only while AntiGem runs (open, or its
 * notification service alive); a run missed while it was closed is skipped unless the user turned on catch-up. Each run
 * is a task; its final words go to the routine's chat as one message, "NOTHING NEW" posts nothing.
 */
object Routines {
    const val MAX_ROUTINES = 20
    const val MAX_RUNS_PER_DAY = 24
    const val CATCH_UP_MS = 12 * 3_600_000L
    const val FAILS_TO_TELL = 3

    private val c get() = TeamCore

    fun list(): List<Routine> = if (c.attached) c.db.routines() else emptyList()

    fun get(id: String): Routine? = if (c.attached) c.db.routine(id) else null

    // ------------------------------------------------------------------ the user's controls

    data class Draft(val memberId: String, val title: String, val schedule: String, val instructions: String, val postTo: String? = null,
                     val notify: Boolean = false, val alsoAtNight: Boolean = false)

    fun create(d: Draft): Result<Routine> = runCatching {
        val m = c.member(d.memberId) ?: error("No member")
        check(c.db.routines().size < MAX_ROUTINES) { "At most $MAX_ROUTINES routines" }
        val spec = RoutineSchedule.parse(d.schedule) ?: error("When should it run?")
        require(d.instructions.isNotBlank()) { "Say what to do" }
        val now = System.currentTimeMillis()
        val r = Routine(id = "r_" + UUID.randomUUID().toString().replace("-", "").take(10), memberId = m.id,
            title = d.title.trim().ifBlank { TaskEngine.titleOf(d.instructions) }.take(60), schedule = RoutineSchedule.format(spec),
            instructions = d.instructions.trim().take(4_000), postTo = d.postTo?.takeIf { c.db.chat(it) != null } ?: routinesChatOf(m).id,
            notify = d.notify, alsoAtNight = d.alsoAtNight, nextRunAt = RoutineSchedule.next(spec, now) ?: 0)
        c.db.putRoutine(r)
        c.db.addActivity("routine", "Routine added: \"${r.title}\" for ${m.name}, ${RoutineSchedule.describe(spec)}", memberId = m.id)
        changed()
        r
    }

    fun update(r: Routine): Result<Unit> = runCatching {
        val old = c.db.routine(r.id) ?: error("No routine")
        val spec = RoutineSchedule.parse(r.schedule) ?: error("When should it run?")
        val now = System.currentTimeMillis()
        c.db.putRoutine(r.copy(schedule = RoutineSchedule.format(spec),
            nextRunAt = if (old.schedule != r.schedule || r.nextRunAt <= 0) RoutineSchedule.next(spec, now) ?: 0 else r.nextRunAt))
        changed()
    }

    fun setPaused(id: String, paused: Boolean) {
        val r = c.db.routine(id) ?: return
        val spec = RoutineSchedule.parse(r.schedule)
        // resuming starts from now: runs that fell into the pause are not made up
        c.db.putRoutine(r.copy(paused = paused, nextRunAt = if (!paused && spec != null) RoutineSchedule.next(spec, System.currentTimeMillis()) ?: 0 else r.nextRunAt))
        changed()
    }

    fun delete(id: String) {
        val r = c.db.routine(id) ?: return
        c.db.deleteRoutine(id)
        c.db.addActivity("routine", "Routine deleted: \"${r.title}\"", memberId = r.memberId)
        changed()
    }

    /** Run now (the user tapped it): even when paused or off; the usual checks except the schedule. */
    fun runNow(id: String): Result<Unit> = runCatching {
        val r = c.db.routine(id) ?: error("No routine")
        whyNot(r, manual = true)?.let { error(it) }
        start(r)
    }

    // ------------------------------------------------------------------ the clock (every minute while AntiGem runs)

    /** [runningSince]: when this AntiGem process started (a run due before that was missed while it was closed). */
    @Synchronized
    fun tick(runningSince: Long, now: Long = System.currentTimeMillis()) {
        if (!c.attached || !c.company.value.routinesOn) return
        for (r in c.db.routines()) {
            if (r.paused || r.nextRunAt <= 0 || r.nextRunAt > now) continue
            val spec = RoutineSchedule.parse(r.schedule) ?: continue
            val next = RoutineSchedule.next(spec, now) ?: 0L
            if (r.nextRunAt < runningSince) {
                // missed while AntiGem was closed: skipped unless the user asked for catch-up (only the newest, ≤ 12 h late)
                if (!c.company.value.catchUpMissed || now - r.nextRunAt > CATCH_UP_MS) {
                    save(r.copy(nextRunAt = next)) { it.put("skipped", it.optInt("skipped") + 1).put("last", "missed while Kirino was closed") }
                    continue
                }
            }
            val why = whyNot(r, manual = false)
            if (why != null) {
                save(r.copy(nextRunAt = next)) { it.put("skipped", it.optInt("skipped") + 1).put("last", "skipped: $why") }
                continue
            }
            runCatching { start(r) }.onFailure { e ->
                save(r.copy(nextRunAt = next)) { it.put("skipped", it.optInt("skipped") + 1).put("last", "skipped: ${e.message}") }
            }.onSuccess { save(c.db.routine(r.id)?.copy(nextRunAt = next) ?: return@onSuccess) {} }
        }
    }

    /** Why [r] can't run now (null: it can). */
    private fun whyNot(r: Routine, manual: Boolean): String? {
        val m = c.member(r.memberId) ?: return "its member was deleted"
        if (c.isPaused(m)) return "${m.name} is paused"
        val h = MemberHealth.check(c.vm, m)
        if (!h.ok) return "${m.name} can't work: ${h.reason}"
        c.db.tasks("routineId = ?", arrayOf(r.id)).firstOrNull { !it.settled }?.let { return "the last run (#${it.num}) is still going" }
        if (manual) return null
        if (!r.alsoAtNight && ai.antigem.data.teams.attention.TeamNotifier.isQuiet()) return "quiet hours"
        if (ai.antigem.data.teams.mail.Power.low(c.app)) return "battery saver, low battery or a hot phone"
        if (ai.antigem.data.teams.safety.Budget.exhausted()) return "today's team budget is used"
        if (runsToday(r) >= MAX_RUNS_PER_DAY) return "$MAX_RUNS_PER_DAY runs today already"
        return null
    }

    /** One run: a task for the member (the user set it up), its result goes to the routine's chat. */
    private fun start(r: Routine) {
        val m = c.member(r.memberId) ?: error("its member was deleted")
        val spec = RoutineSchedule.parse(r.schedule)
        val st = stats(r)
        val chat = r.postTo?.let { c.db.chat(it) } ?: routinesChatOf(m)
        val brief = buildString {
            appendLine("This is a run of your routine \"${r.title}\" (${spec?.let { RoutineSchedule.describe(it) } ?: r.schedule}), set up by the user.")
            appendLine("The user's instructions: ${r.instructions}")
            st.optString("result").takeIf { it.isNotBlank() }?.let { appendLine("Your result last time (${day(r.lastRunAt)}): $it") }
            append("Your final words are posted in \"${chat.title}\" as one message. If there is nothing new since last time, answer exactly " +
                "NOTHING NEW (then nothing is posted).")
        }
        TaskEngine.create(TaskEngine.NewTask(requester = "user", requesterSession = null, to = m.id, title = "⏰ ${r.title}".take(60), brief = brief,
            userWords = r.instructions, routineId = r.id)).getOrThrow()
        val now = System.currentTimeMillis()
        save(r.copy(lastRunAt = now)) {
            val today = day(now)
            if (it.optString("day") != today) it.put("day", today).put("runsToday", 0)
            it.put("runs", it.optInt("runs") + 1).put("runsToday", it.optInt("runsToday") + 1).put("last", "running")
        }
    }

    /** A run's task settled (from TaskEngine.settle): its words to the chat, "NOTHING NEW" nowhere, failures counted. */
    fun onRunSettled(t: TeamTask) {
        val r = t.routineId?.let { c.db.routine(it) } ?: return
        val m = c.member(r.memberId)
        when (t.status) {
            TaskStatus.DONE -> {
                val text = t.result.trim().removePrefix("[${m?.name}]").trim()
                if (isNothingNew(text)) {
                    save(r) { it.put("nothingNew", it.optInt("nothingNew") + 1).put("failsInRow", 0).put("last", "nothing new") }
                } else {
                    val chat = r.postTo?.let { c.db.chat(it) } ?: m?.let { routinesChatOf(it) } ?: return
                    val level = if (r.notify) 2 else 1
                    val body = "⏰ ${r.title}\n\n$text"
                    val seq = c.db.addLine(ChatLine(chatId = chat.id, speaker = r.memberId, text = body, taskRef = t.id, level = level))
                    c.db.putChat(chat.copy(updatedAt = System.currentTimeMillis()))
                    if (m != null) ai.antigem.data.teams.attention.TeamNotifier.onLine(chat, m, body, level, seq)
                    save(r) { it.put("failsInRow", 0).put("last", "posted").put("result", text.take(600)) }
                }
            }
            TaskStatus.FAILED -> {
                var tell = false
                save(r) {
                    val n = it.optInt("failsInRow") + 1
                    tell = n == FAILS_TO_TELL
                    it.put("fails", it.optInt("fails") + 1).put("failsInRow", n).put("last", "failed: ${t.note.removePrefix("failed: ").take(120)}")
                }
                if (tell) (r.postTo?.let { c.db.chat(it) })?.let { chat ->
                    c.db.addLine(ChatLine(chatId = chat.id, speaker = "core", level = 1,
                        text = "Routine \"${r.title}\" failed $FAILS_TO_TELL times in a row (last: ${t.note.take(120)}). It stays on; pause it on the Routines page."))
                }
            }
            else -> save(r) { it.put("last", "cancelled") }
        }
        c.bump()
    }

    fun isNothingNew(text: String) = text.trim().trim('*', '_', '`', '.', '!', ' ', '"').uppercase() == "NOTHING NEW"

    // ------------------------------------------------------------------ members suggest, the user decides

    /** `team_later`: a member suggests a routine; it exists only if the user accepts it (a quiet Needs-you item). */
    fun suggest(m: Member, sessionId: String?, whenWords: String, title: String, instructions: String, postTo: String?, notify: Boolean): Pair<Boolean, String> {
        if (instructions.isBlank()) return false to "Give instructions: what to do on each run, complete on its own."
        val spec = RoutineSchedule.fromWords(whenWords) ?: return false to
            "I can't read \"$whenWords\". Use e.g. \"every weekday 9:00\", \"every monday 9:00\", \"every 3 hours\", \"tomorrow 9:00\", \"in 2 hours\"."
        if (TeamNeeds.items.value.count { it.kind == "routine" && it.memberId == m.id } >= 3) return false to "You already have 3 suggestions waiting for the user."
        if (c.db.routines().size >= MAX_ROUTINES) return false to "The company has $MAX_ROUTINES routines already."
        val here = sessionId?.let { c.db.session(it) }?.chatId
        val chat = postTo?.let { p -> c.chats().firstOrNull { (it.id == p || it.title.equals(p, true)) && m.id in it.memberIds } }?.id
            ?: here?.takeIf { id -> c.db.chat(id)?.let { it.kind != ChatKind.SIDE } == true }
        val t = title.trim().ifBlank { TaskEngine.titleOf(instructions) }.take(60)
        val draft = JSONObject().put("schedule", spec).put("title", t).put("instructions", instructions.trim().take(4_000))
            .put("postTo", chat ?: JSONObject.NULL).put("notify", notify)
        val sentence = RoutineSchedule.parse(spec)?.let { RoutineSchedule.describe(it) } ?: spec
        TeamNeeds.add(id = "routine-" + UUID.randomUUID().toString().take(10), kind = "routine", memberId = m.id, taskId = null, chatId = chat,
            itemId = draft.toString(), text = "\"$t\" · $sentence\n${instructions.trim().take(600)}", tool = "routine", why = "a routine for ${m.name}", quiet = true)
        c.db.addActivity("routine", "${m.name} suggested a routine: \"$t\", $sentence", memberId = m.id)
        return true to "Suggested to the user. Nothing is scheduled unless they accept it in the app; don't promise it will run."
    }

    /** The user's answer to a suggestion: Accept → a routine (exactly as suggested; the user can edit it after). */
    fun answerSuggestion(item: TeamNeeds.Item, accept: Boolean) {
        if (!accept) return
        val m = c.member(item.memberId) ?: return
        val d = runCatching { JSONObject(item.itemId) }.getOrNull() ?: return
        create(Draft(memberId = m.id, title = d.optString("title"), schedule = d.optString("schedule"), instructions = d.optString("instructions"),
            postTo = d.optString("postTo").takeIf { it.isNotBlank() && it != "null" }, notify = d.optBoolean("notify")))
    }

    // ------------------------------------------------------------------ helpers

    /** The member's own chat for routine results ("⏰ Raj · Routines"), made the first time. */
    fun routinesChatOf(m: Member): TeamChat {
        c.db.chats().firstOrNull { it.kind == ChatKind.GROUP && it.memberIds == listOf(m.id) && it.title.startsWith("⏰") }?.let { return it }
        val chat = TeamChat(id = "c_" + UUID.randomUUID().toString().replace("-", "").take(10), kind = ChatKind.GROUP,
            title = "⏰ ${m.name} · Routines", memberIds = listOf(m.id), hostId = m.id)
        c.db.putChat(chat)
        return chat
    }

    fun stats(r: Routine): JSONObject = runCatching { JSONObject(r.stats) }.getOrDefault(JSONObject())

    private fun runsToday(r: Routine): Int = stats(r).let { if (it.optString("day") == day(System.currentTimeMillis())) it.optInt("runsToday") else 0 }

    private fun save(r: Routine, change: (JSONObject) -> Unit) {
        val st = stats(r)
        change(st)
        c.db.putRoutine(r.copy(stats = st.toString()))
        changed()
    }

    private fun changed() {
        c.bump()
        RoutineAlarm.schedule(c.app)
    }

    private fun day(t: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))
}
