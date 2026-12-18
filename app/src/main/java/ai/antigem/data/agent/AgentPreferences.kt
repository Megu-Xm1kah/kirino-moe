package ai.antigem.data.agent

import android.content.Context
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which agents the app runs. Antigravity is on and Claude Code off until the user picks on first launch; at least
 * one always stays on. The bridge is started with the matching flags (see [bridgeFlags]).
 */
class AgentPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(read(prefs))
    val enabled: StateFlow<Set<AgentKind>> = _enabled.asStateFlow()

    private val _hasChosen = MutableStateFlow(prefs.getBoolean(KEY_CHOSEN, false))
    /** The first-launch agent choice was made. */
    val hasChosen: StateFlow<Boolean> = _hasChosen.asStateFlow()

    private val _autoStartOnLaunch = MutableStateFlow(prefs.getBoolean(KEY_AUTO_START_ON_LAUNCH, true))
    /** Auto-start harnesses when opening Kirino (off = open without starting any local harness). */
    val autoStartOnLaunch: StateFlow<Boolean> = _autoStartOnLaunch.asStateFlow()

    private val _autoStartHarnesses = MutableStateFlow(readAutoStartHarnesses(prefs))
    /** Local harnesses that auto-start on launch (each on by default, so existing users see no change). */
    val autoStartHarnesses: StateFlow<Set<AgentKind>> = _autoStartHarnesses.asStateFlow()

    fun setAutoStartOnLaunch(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_START_ON_LAUNCH, enabled).apply()
        _autoStartOnLaunch.value = enabled
    }

    fun setAutoStartHarness(agent: AgentKind, enabled: Boolean) {
        if (agent !in LOCAL_LAUNCH_HARNESSES) return
        prefs.edit().putBoolean(autoStartKey(agent), enabled).apply()
        _autoStartHarnesses.value = if (enabled) _autoStartHarnesses.value + agent else _autoStartHarnesses.value - agent
    }

    /** Saves the agent selection (ignored when empty). */
    fun setEnabled(agents: Set<AgentKind>) {
        if (agents.isEmpty()) return
        prefs.edit().apply {
            AgentKind.entries.forEach { putBoolean(key(it), it in agents) }
            putBoolean(KEY_CHOSEN, true)
        }.apply()
        _enabled.value = agents
        _hasChosen.value = true
    }

    companion object {
        private const val PREFS = "agent_prefs"
        private const val KEY_CHOSEN = "agents_chosen"
        private const val KEY_AUTO_START_ON_LAUNCH = "auto_start_on_launch"

        /** Harnesses that run on this phone and can auto-start on launch (DSH is remote, LOCAL runs in-app). */
        val LOCAL_LAUNCH_HARNESSES: List<AgentKind> =
            listOf(AgentKind.AGY, AgentKind.CLAUDE, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.FX)

        private fun key(agent: AgentKind) = "enabled_" + agent.name.lowercase()

        private fun autoStartKey(agent: AgentKind) = "auto_start_" + agent.name.lowercase()

        private fun default(agent: AgentKind) = agent == AgentKind.AGY

        private fun read(prefs: android.content.SharedPreferences): Set<AgentKind> =
            AgentKind.entries.filter { prefs.getBoolean(key(it), default(it)) }.toSet().ifEmpty { setOf(AgentKind.AGY) }

        private fun readAutoStartHarnesses(prefs: android.content.SharedPreferences): Set<AgentKind> =
            LOCAL_LAUNCH_HARNESSES.filter { prefs.getBoolean(autoStartKey(it), true) }.toSet()

        /** The first-launch agent choice was made, read synchronously (the server does not start before it). */
        fun hasChosenSync(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CHOSEN, false)

        /** Enabled agents, read synchronously (bridge launch). */
        fun enabledSync(context: Context): Set<AgentKind> =
            read(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

        /** The auto-start master toggle, read synchronously (app launch). */
        fun autoStartOnLaunchSync(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_START_ON_LAUNCH, true)

        /** Local harnesses selected for auto-start, read synchronously (app launch). */
        fun autoStartHarnessesSync(context: Context): Set<AgentKind> =
            readAutoStartHarnesses(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

        /**
         * Whether fx may start implicitly: the global launch toggle is on and fx is selected.
         * An explicit Start, a sent message or an open cloud connection is not decided here.
         */
        fun fxAutoStartSelected(autoStartOnLaunch: Boolean, autoStartHarnesses: Set<AgentKind>): Boolean =
            autoStartOnLaunch && AgentKind.FX in autoStartHarnesses

        /**
         * Bridge flags that keep a disabled agent from running at all. With [forAutoStart] the launch auto-start
         * selection applies instead, so a harness the user starts manually still runs: only the automatic
         * launch leaves it out.
         */
        fun bridgeFlags(context: Context, forAutoStart: Boolean = false): String {
            val enabled = enabledSync(context)
            val effective = if (forAutoStart) enabled.intersect(autoStartHarnessesSync(context)) else enabled
            return buildString {
                if (AgentKind.AGY !in effective) append(" --no-hub")
                if (AgentKind.CLAUDE !in effective) append(" --no-claude")
                if (AgentKind.OPENCODE !in effective) append(" --no-opencode")
                if (AgentKind.CODEX !in effective) append(" --no-codex")
                // fx has no bridge flag: its route is always mounted (the standalone dsh-bridge
                // rejects unknown flags), so the app applies its launch selection itself.
            }
        }
    }
}
