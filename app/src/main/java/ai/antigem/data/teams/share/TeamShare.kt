package ai.antigem.data.teams.share

import ai.antigem.data.teams.Access
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.MemberLook
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamJson
import ai.antigem.data.teams.mcp.TeamTools
import ai.antigem.domain.model.AgentKind
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Templates, export and import (docs/teams/10-storage-and-tools.md § Export / import). A [TeamPlan] is what a template or
 * an exported file proposes; the user reviews every member (agent, model, name) and nothing exists until they tap Create.
 * Files are Markdown: front matter `antigem-team: 1`, a readable body, and the data in one ```json antigem-team block.
 * Never chats, letters, life log or secrets; memory and growth only when the user ticks "include memory".
 */
@Serializable
data class TeamPlan(
    val version: Int = 1,
    val teams: List<PlanTeam> = emptyList(),
    val members: List<PlanMember> = emptyList(),
    /** Imported routines arrive paused: the user turns each on (nothing runs that the user didn't set). */
    val routines: List<PlanRoutine> = emptyList()
)

@Serializable
data class PlanTeam(val name: String, val purpose: String = "", val lead: String? = null, val members: List<String> = emptyList(), val notes: String = "")

@Serializable
data class PlanMember(
    val name: String,
    val role: String = "",
    val about: String = "",
    val soul: String = "",
    val look: MemberLook = MemberLook(),
    /** A suggestion: the review screen keeps it only when that agent is on, else picks the user's new-chat agent. */
    val agent: String = "",
    val model: String = "",
    val effort: String = "",
    val workModel: String = "",
    val workEffort: String = "",
    val access: String = Access.EDIT,
    val self: String = "",
    val people: String = "",
    val memory: String = ""
)

@Serializable
data class PlanRoutine(val member: String, val title: String, val schedule: String, val instructions: String, val notify: Boolean = false,
                       val alsoAtNight: Boolean = false)

object TeamShare {
    private const val BLOCK = "```json antigem-team"

    // ------------------------------------------------------------------ export

    /** The plan of [teamIds] (empty = everyone: all teams and members in none). */
    fun planOf(teamIds: List<String>, includeMemory: Boolean): TeamPlan {
        val c = TeamCore
        val teams = c.teams.value.filter { teamIds.isEmpty() || it.id in teamIds }
        val ids = if (teamIds.isEmpty()) c.members.value.map { it.id } else teams.flatMap { it.members }.distinct()
        val members = ids.mapNotNull { c.member(it) }
        fun redact(s: String) = TeamTools.redact(s.trim())
        return TeamPlan(
            teams = teams.map { t ->
                PlanTeam(t.name, t.purpose, c.member(t.lead)?.name, t.members.mapNotNull { c.member(it)?.name }, redact(c.files.readTeamNotes(t.id)))
            },
            members = members.map { m -> planMember(m, includeMemory) },
            routines = c.db.routines().filter { it.memberId in ids }.mapNotNull { r ->
                c.member(r.memberId)?.let { PlanRoutine(it.name, r.title, r.schedule, redact(r.instructions), r.notify, r.alsoAtNight) }
            }
        )
    }

    private fun planMember(m: Member, includeMemory: Boolean): PlanMember {
        val f = TeamCore.files
        fun read(n: String) = if (includeMemory) TeamTools.redact(f.readMemberFile(m.id, n).trim()) else ""
        return PlanMember(name = m.name, role = m.role, about = m.about, soul = TeamTools.redact(f.readMemberFile(m.id, "SOUL.md").trim()),
            look = m.look, agent = m.agent, model = m.talk.model, effort = m.talk.effort, workModel = m.work?.model.orEmpty(),
            workEffort = m.work?.effort.orEmpty(), access = m.access, self = read("SELF.md"), people = read("PEOPLE.md"), memory = read("MEMORY.md"))
    }

    /** The file: front matter, a readable body, and the data block. */
    fun toMarkdown(title: String, plan: TeamPlan): String = buildString {
        appendLine("---")
        appendLine("antigem-team: ${plan.version}")
        appendLine("name: ${title.replace('\n', ' ')}")
        appendLine("exported: ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}")
        appendLine("---")
        appendLine()
        appendLine("# $title")
        appendLine()
        appendLine("A Kirino team. Open Kirino → Teams → ⋮ → Import a team to add it; you pick each member's agent and model before anything is made.")
        for (t in plan.teams) {
            appendLine()
            appendLine("## Team ${t.name}")
            if (t.purpose.isNotBlank()) appendLine(t.purpose)
            t.lead?.let { appendLine("Lead: $it") }
            appendLine("Members: ${t.members.joinToString()}")
        }
        appendLine()
        appendLine("## Members")
        for (m in plan.members) {
            appendLine()
            appendLine("### ${m.name}${if (m.role.isNotBlank()) " · ${m.role}" else ""}")
            if (m.about.isNotBlank()) appendLine(m.about)
            if (m.soul.isNotBlank()) { appendLine(); appendLine(m.soul) }
        }
        if (plan.routines.isNotEmpty()) {
            appendLine()
            appendLine("## Routines (arrive paused)")
            plan.routines.forEach { appendLine("- ${it.member}: ${it.title} (${it.schedule})") }
        }
        appendLine()
        appendLine(BLOCK)
        appendLine(TeamJson.encodeToString(TeamPlan.serializer(), plan))
        appendLine("```")
    }

    // ------------------------------------------------------------------ import

    /** Reads a file made by [toMarkdown] (or just its JSON). */
    fun parse(text: String): Result<TeamPlan> = runCatching {
        val t = text.replace("\r\n", "\n")
        val json = when {
            t.contains(BLOCK) -> t.substringAfter(BLOCK).substringBefore("\n```").trim()
            t.trimStart().startsWith("{") -> t.trim()
            else -> error("This is not a Kirino team file (no antigem-team data in it).")
        }
        val front = t.substringAfter("antigem-team:", "").substringBefore('\n').trim().toIntOrNull()
        val plan = TeamJson.decodeFromString(TeamPlan.serializer(), json)
        check((front ?: plan.version) <= 1) { "This team file is from a newer Kirino. Update the app first." }
        require(plan.members.isNotEmpty()) { "The file has no members." }
        plan
    }

    // ------------------------------------------------------------------ create (after the user's review)

    /** One member as the user left it on the review screen. */
    data class Pick(val plan: PlanMember, val include: Boolean, val name: String, val agent: AgentKind, val model: String, val effort: String)

    /**
     * Makes the members, then the teams, then the routines (paused). Names are checked first, so nothing is made when one
     * is taken. Access is capped at Edit. Returns the made member ids.
     */
    fun create(plan: TeamPlan, picks: List<Pick>, includeMemory: Boolean): Result<List<String>> = runCatching {
        val c = TeamCore
        val chosen = picks.filter { it.include }
        require(chosen.isNotEmpty()) { "Pick at least one member" }
        val names = chosen.map { c.cleanName(it.name) }
        names.forEach { n ->
            require(n.isNotEmpty()) { "Every member needs a one-word name" }
            require(c.members.value.none { it.name.equals(n, true) }) { "There is already a member called $n" }
        }
        require(names.map { it.lowercase() }.toSet().size == names.size) { "Two members have the same name" }
        val made = HashMap<String, String>() // plan name (lower) → new member id
        chosen.zip(names).forEach { (p, name) ->
            val m = c.createMember(ai.antigem.data.teams.TeamCore.NewMember(
                name = name, agent = p.agent, role = p.plan.role, about = p.plan.about, model = p.model, effort = p.effort,
                soul = p.plan.soul, access = if (Access.rank(p.plan.access) > Access.rank(Access.EDIT)) Access.EDIT else p.plan.access,
                look = p.plan.look,
                workModel = if (p.agent.name == p.plan.agent) p.plan.workModel else "", workEffort = if (p.agent.name == p.plan.agent) p.plan.workEffort else ""
            )).getOrThrow()
            made[p.plan.name.lowercase()] = m.id
            if (includeMemory) {
                if (p.plan.self.isNotBlank()) c.files.writeMemberFile(m.id, "SELF.md", p.plan.self + "\n")
                if (p.plan.people.isNotBlank()) c.files.writeMemberFile(m.id, "PEOPLE.md", p.plan.people + "\n")
                if (p.plan.memory.isNotBlank()) c.files.writeMemberFile(m.id, "MEMORY.md", p.plan.memory + "\n")
            }
        }
        for (t in plan.teams) {
            val ids = t.members.mapNotNull { made[it.lowercase()] }
            if (ids.isEmpty()) continue
            var teamName = t.name.trim().ifBlank { "Team" }
            var n = 2
            while (c.teams.value.any { it.name.equals(teamName, true) }) teamName = "${t.name.trim()} ${n++}"
            val team = c.createTeam(teamName, t.purpose, t.lead?.let { made[it.lowercase()] }, ids).getOrThrow()
            if (t.notes.isNotBlank()) c.writeTeamNotes(team.id, t.notes + "\n")
        }
        for (r in plan.routines) {
            val id = made[r.member.lowercase()] ?: continue
            ai.antigem.data.teams.timers.Routines.create(ai.antigem.data.teams.timers.Routines.Draft(id, r.title, r.schedule, r.instructions,
                notify = r.notify, alsoAtNight = r.alsoAtNight)).onSuccess { ai.antigem.data.teams.timers.Routines.setPaused(it.id, true) }
        }
        made.values.toList()
    }

    /** A free name like [base] ("Maya", "Maya2", …) among the existing members and [taken]. */
    fun freeName(base: String, taken: Collection<String>): String {
        val all = TeamCore.members.value.map { it.name.lowercase() }.toSet() + taken.map { it.lowercase() }
        if (base.lowercase() !in all) return base
        var n = 2
        while ("$base$n".lowercase() in all) n++
        return "$base$n"
    }
}
