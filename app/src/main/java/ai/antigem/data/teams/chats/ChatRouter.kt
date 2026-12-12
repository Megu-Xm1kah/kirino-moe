package ai.antigem.data.teams.chats

import ai.antigem.data.teams.Member
import ai.antigem.data.teams.Team
import ai.antigem.data.teams.TeamChat

/**
 * Who answers a line in a group or team chat (docs/teams/03-conversations.md § Who answers): a reply → that member;
 * `@Name` / `@Team` / `@all`; else the host (the team's lead). No AI router: the host pulls colleagues in by naming them.
 * Pure code, unit-tested (TeamsPhase2Test).
 */
object ChatRouter {

    data class Mentions(
        /** Members named, in the order named (ids). */
        val members: List<String>,
        /** Teams named (ids). */
        val teams: List<String>,
        val all: Boolean,
        /** Names that fit several members ("@R" with Raj and Rio): refused with a note. */
        val ambiguous: List<String>,
        /** Names that fit nobody. */
        val unknown: List<String>,
        /** Members and team leads in the order written (a team stands for its lead). */
        val targets: List<String> = emptyList()
    )

    data class Pick(
        /** Members to answer, in order. */
        val responders: List<String>,
        /** `@all`: everyone answers in turn, each may PASS. */
        val everyone: Boolean,
        /** Lines the chat shows about who was skipped and why. */
        val notes: List<String>,
        /** The user named specific members: only they answer, one at a time, in the order named. */
        val strict: Boolean = false
    )

    private val mentionRe = Regex("(?<![\\w@])@([\\p{L}\\p{N}_-]{1,40})")
    private val allWords = setOf("all", "everyone", "here", "team")

    fun mentions(text: String, roster: List<Member>, teams: List<Team>): Mentions {
        val members = ArrayList<String>()
        val teamIds = ArrayList<String>()
        val ambiguous = ArrayList<String>()
        val unknown = ArrayList<String>()
        // members and team leads as written, so "@Backend @Raj" stays in that order
        val targets = ArrayList<String>()
        var all = false
        for (m in mentionRe.findAll(text)) {
            val word = m.groupValues[1].trimEnd('-', '_')
            val w = word.lowercase()
            if (w in allWords) { all = true; continue }
            val exact = roster.filter { it.name.equals(word, true) }
            val team = teams.firstOrNull { t -> t.name.replace(" ", "").equals(word, true) }
            when {
                exact.size == 1 -> exact[0].id.let {
                    if (it !in members) members += it
                    if (it !in targets) targets += it
                }
                team != null -> {
                    if (team.id !in teamIds) teamIds += team.id
                    team.lead?.let { if (it !in targets) targets += it }
                }
                else -> {
                    val prefix = if (w.length >= 2) roster.filter { it.name.lowercase().startsWith(w) } else emptyList()
                    when (prefix.size) {
                        1 -> prefix[0].id.let {
                            if (it !in members) members += it
                            if (it !in targets) targets += it
                        }
                        0 -> unknown += word
                        else -> ambiguous += word
                    }
                }
            }
        }
        return Mentions(members, teamIds, all, ambiguous, unknown, targets)
    }

    /**
     * The answerers of the user's [text] in [chat]. [replyToSpeaker]: the speaker of the line the user replied to.
     * [unavailable]: why a member can't answer now (paused, can't work), or null.
     */
    fun pick(
        chat: TeamChat, text: String, replyToSpeaker: String?, roster: List<Member>, teams: List<Team>,
        unavailable: (String) -> String? = { null }
    ): Pick {
        val inChat = chat.memberIds.filter { id -> roster.any { it.id == id } }
        val nameOf = { id: String -> roster.firstOrNull { it.id == id }?.name ?: id }
        val notes = ArrayList<String>()
        val mt = mentions(text, roster, teams)
        mt.ambiguous.forEach { notes += "\"@$it\" fits more than one member: write more of the name." }
        var everyone = false
        var strict = false
        val wanted: List<String> = when {
            // the reply only stands in when nothing was named: a team mention counts too
            replyToSpeaker != null && replyToSpeaker in inChat && mt.targets.isEmpty() && !mt.all -> listOf(replyToSpeaker)
            mt.all -> { everyone = true; ordered(inChat, chat.hostId) }
            mt.members.isNotEmpty() || mt.teams.isNotEmpty() -> {
                strict = true
                mt.targets.distinct().filter { id ->
                    (id in inChat).also { if (!it) notes += "${nameOf(id)} isn't in this chat." }
                }
            }
            else -> listOfNotNull(chat.hostId?.takeIf { it in inChat } ?: inChat.firstOrNull())
        }
        val responders = wanted.filter { id ->
            when {
                id in chat.holds -> { notes += "${nameOf(id)} is on hold here."; false }
                else -> unavailable(id)?.let { why -> notes += "${nameOf(id)} can't answer: $why."; false } ?: true
            }
        }
        return Pick(responders, everyone, notes, strict)
    }

    /** Colleagues a member's line pulls in (named members in the chat, not the speaker, not held). */
    fun chained(chat: TeamChat, speaker: String, text: String, roster: List<Member>, teams: List<Team>): List<String> {
        val mt = mentions(text, roster, teams)
        return mt.targets.distinct().filter { it != speaker && it in chat.memberIds && it !in chat.holds }
    }

    /** The host first, then the others in the chat's order. */
    fun ordered(ids: List<String>, hostId: String?): List<String> =
        if (hostId != null && hostId in ids) listOf(hostId) + ids.filter { it != hostId } else ids

    /** A member's whole answer is "PASS": it stays silent. */
    fun isPass(text: String): Boolean {
        val t = text.trim().trim('.', '!', '*', '`', '"').trim()
        return t.equals("PASS", true) || (t.length < 40 && t.uppercase().startsWith("PASS") && t.drop(4).trim().startsWith("("))
    }
}
