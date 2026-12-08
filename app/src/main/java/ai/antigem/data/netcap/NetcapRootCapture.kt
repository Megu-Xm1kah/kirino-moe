package ai.antigem.data.netcap

import android.content.Context
import android.os.SystemClock
import android.util.Log
import ai.antigem.data.adb.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Root capture, "Root (no VPN)" (docs/network_interceptor/11-root-capture.md): instead of a VPN, iptables REDIRECTs
 * the chosen apps' TCP to the engine's loopback ports, one per app uid (the port tells the engine the app). No
 * VpnService, so it runs next to the user's own VPN, and the kernel does TCP. The app runs the rules as root
 * ([NetcapCert.runRoot]); the engine has no root.
 *
 * Cleanup is the main risk (rules left behind = the apps lose their network): a normal stop removes them; a root
 * watchdog removes them when the engine process is gone (checked every second); every start removes old ones first;
 * after an unclean end the next app start runs the cleanup once; a reboot clears iptables anyway.
 */
object NetcapRootCapture {
    private const val TAG = "NetcapRoot"
    private const val PREFS = "netcap_prefs"
    private const val KEY_MODE = "capture_mode"
    /** Boot time when rules were added and not yet removed cleanly (0 = none). */
    private const val KEY_RULES_BOOT = "root_rules_boot"
    private const val CHAIN = "antigem_netcap"
    /** Root-only state on tmpfs (gone at reboot, so no stale PID files): on, wd.pid, wd.sh, wd.log. */
    private const val DIR = "/dev/antigem_netcap"
    /** In the watchdog's command line: a PID is only killed when it is really our watchdog. */
    private const val WD_TAG = "antigem_netcap_wd"
    private const val MARK_ON = "root_capture_on"
    private const val MARK_OFF = "root_capture_off"
    private const val SCRIPT_FILE = "netcap-capture.sh"

    enum class Mode { VPN, ROOT }

    data class Group(val uid: Int, val apps: List<String>)

    /** Where the engine listens for a uid; [v6]: also on [::1] (used where the phone has an IPv6 nat table). */
    data class Port(val uid: Int, val port: Int, val v6: Boolean)

    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The settings page's "Clear root rules" (and the cleanup at app start): [ok] null = not run (or no result to show). */
    data class ClearState(val running: Boolean = false, val ok: Boolean? = null, val message: String? = null)

    private val _clear = MutableStateFlow(ClearState())
    val clear: StateFlow<ClearState> = _clear.asStateFlow()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(c: Context): Mode = if (prefs(c).getString(KEY_MODE, "vpn") == "root") Mode.ROOT else Mode.VPN

    fun setMode(c: Context, m: Mode) = prefs(c).edit().putString(KEY_MODE, if (m == Mode.ROOT) "root" else "vpn").apply()

    /** Root is there (root was granted before, or an su binary is visible): the Root option is offered. */
    fun rootOffered(c: Context): Boolean {
        if (mode(c) == Mode.ROOT) return true
        RootShell.init(c)
        if (RootShell.state.value.check == RootShell.Check.GRANTED) return true
        val dirs = System.getenv("PATH").orEmpty().split(':') +
            listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/debug_ramdisk", "/data/adb/ksu/bin", "/data/adb/ap/bin")
        return dirs.distinct().any { it.isNotBlank() && runCatching { File(it, "su").exists() }.getOrDefault(false) }
    }

    /**
     * The chosen packages by uid. Refuses AntiGem itself and Android's system uids (below 10000: root, system, phone…),
     * whose traffic is too risky to redirect; VPN mode still takes those.
     */
    fun groups(c: Context, apps: List<String>): List<Group> {
        val pm = c.packageManager
        val self = android.os.Process.myUid()
        val byUid = LinkedHashMap<Int, MutableList<String>>()
        for (pkg in apps) {
            val uid = runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrElse { throw IOException("not installed: $pkg") }
            if (uid == self) throw IOException("Kirino can't capture its own traffic")
            if (uid % 100_000 < android.os.Process.FIRST_APPLICATION_UID) {
                throw IOException("$pkg runs as one of Android's system users (uid $uid): root mode doesn't redirect " +
                    "system traffic. Use VPN mode for it (Settings → Network Interceptor → Capture method).")
            }
            byUid.getOrPut(uid) { mutableListOf() }.add(pkg)
        }
        if (byUid.isEmpty()) throw IOException("name the apps to capture (package names)")
        return byUid.map { (uid, pkgs) -> Group(uid, pkgs) }
    }

    /**
     * Starts root capture for [apps]: the engine opens the ports, then one root script adds the rules and the watchdog
     * and checks them. A failed step leaves nothing behind. [log] gets the script's lines (main thread).
     */
    suspend fun start(c: Context, apps: List<String>, log: (String) -> Unit = {}): Result<Unit> = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val groups = groups(c, apps)
                val ports = NetcapManager.startTransparent(groups)
                val pid = NetcapManager.enginePid
                if (pid <= 0) throw IOException("the engine is not running")
                // first: if anything below dies halfway, the next app start cleans up
                prefs(c).edit().putLong(KEY_RULES_BOOT, bootTime()).apply()
                val (code, out) = NetcapCert.runRoot(c, startScript(groups, ports, pid.toString()), log, MARK_ON, SCRIPT_FILE)
                if (out.lines().none { it.trim() == MARK_ON }) {
                    // root ran (part of) it: make sure no rule is left, then close the ports
                    if (out.lines().any { it.trim() == NetcapCert.GRANTED }) runStop(c, log) else clearMark(c)
                    NetcapManager.rootStopped()
                    throw IOException(NetcapCert.rootFailure(code, out))
                }
                Log.i(TAG, "root capture on: " + groups.joinToString { "${it.uid}=${it.apps.joinToString("+")}" })
                Unit
            }
        }
    }

    /** Removes the rules and the watchdog (also when none are there). */
    suspend fun stop(c: Context, log: (String) -> Unit = {}): Result<Unit> = lock.withLock {
        withContext(Dispatchers.IO) { runStop(c, log) }
    }

    /** [stop] on its own scope (the capture service may be gone before it ends); [then] runs after it. */
    fun stopAsync(c: Context, then: () -> Unit = {}) {
        val a = c.applicationContext
        // shown as running, so the settings page doesn't call the rules "left behind" while they are being removed
        _clear.value = ClearState(running = true)
        scope.launch {
            val r = stop(a)
            r.onFailure { Log.w(TAG, "removing the root capture rules failed: ${it.message}") }
            _clear.value = if (r.isSuccess) ClearState() else ClearState(ok = false, message = r.exceptionOrNull()?.message)
            then()
        }
    }

    /** App start: when rules may still be on from a capture that didn't end cleanly this boot, remove them once. */
    fun cleanupIfStale(c: Context) {
        val a = c.applicationContext
        if (!rulesMaybeOn(a) || NetcapVpnService.running || _clear.value.running) return
        _clear.value = ClearState(running = true)
        scope.launch {
            val r = lock.withLock {
                if (NetcapVpnService.running || !rulesMaybeOn(a)) return@withLock Result.success(Unit)
                Log.i(TAG, "root capture didn't end cleanly: removing its rules")
                withContext(Dispatchers.IO) { runStop(a) {} }
            }
            r.onFailure { Log.w(TAG, "stale cleanup failed: ${it.message}") }
            // done by itself: nothing to say on success; a failure shows on the settings page (with the button)
            _clear.value = if (r.isSuccess) ClearState() else ClearState(ok = false, message = r.exceptionOrNull()?.message)
        }
    }

    /**
     * Rules may still be on from a root capture that didn't end cleanly this boot (its watchdog was killed too, and the
     * cleanup at app start could not run or failed). Only meaningful while no capture runs.
     */
    fun mayBeLeft(c: Context): Boolean = !NetcapVpnService.running && rulesMaybeOn(c.applicationContext)

    /**
     * "Clear root rules": runs the stop script whatever the app thinks is left (also after the app's data was cleared or
     * it was reinstalled), so the picked apps get their network back. Not while a capture runs (Stop does it then).
     */
    fun clearNow(c: Context) {
        if (_clear.value.running) return
        val a = c.applicationContext
        _clear.value = ClearState(running = true)
        scope.launch {
            val r = lock.withLock {
                if (NetcapVpnService.running) Result.failure(IOException("a capture is running: stop it instead"))
                else withContext(Dispatchers.IO) { runStop(a) {} }
            }
            if (r.isSuccess) NetcapManager.rootStopped() // an engine that still runs closes ports left open
            _clear.value = ClearState(ok = r.isSuccess, message = r.exceptionOrNull()?.message)
        }
    }

    private suspend fun runStop(c: Context, log: (String) -> Unit = {}): Result<Unit> = runCatching {
        val (code, out) = NetcapCert.runRoot(c, stopScript(), log, MARK_OFF, SCRIPT_FILE)
        if (out.lines().none { it.trim() == MARK_OFF }) throw IOException(NetcapCert.rootFailure(code, out))
        clearMark(c)
    }

    private fun rulesMaybeOn(c: Context): Boolean {
        val at = prefs(c).getLong(KEY_RULES_BOOT, 0L)
        if (at == 0L) return false
        if (kotlin.math.abs(at - bootTime()) < 120_000) return true
        clearMark(c) // from an earlier boot: iptables rules don't survive a reboot
        return false
    }

    private fun clearMark(c: Context) = prefs(c).edit().remove(KEY_RULES_BOOT).apply()

    private fun bootTime() = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    /** The start script with placeholders, for "Show the commands". */
    fun startPreview(c: Context, apps: List<String>): String {
        val groups = runCatching { groups(c, apps) }.getOrElse { listOf(Group(10234, listOf("com.example.app"))) }
        val ports = groups.map { Port(it.uid, 0, true) }
        return "# su --mount-master -c \"sh $SCRIPT_FILE\"   (ports and the engine's process id are filled in at the start)\n\n" +
            startScript(groups, ports, "<engine pid>", preview = true)
    }

    fun stopPreview(): String = "# su --mount-master -c \"sh $SCRIPT_FILE\"\n\n" + stopScript()

    // ---- the scripts (Android's sh). In the texts below § stands for the shell's $ (Kotlin uses $ itself). ----

    /** Every line trimmed: the shell doesn't need indentation, and the heredoc's end marker must start its line. */
    private fun sh(text: String) = text.replace('§', '$').lines().map { it.trim() }.dropWhile { it.isEmpty() }
        .joinToString("\n").trimEnd() + "\n"

    /** Shell functions both scripts use: remove every rule and chain of ours, stop the watchdog. */
    private val common = """
        W=$DIR
        CH=$CHAIN
        cleanup() {
          for T in "iptables -w -t nat" "iptables -w -t filter" "ip6tables -w -t filter" "ip6tables -w -t nat"; do
            while §T -D OUTPUT -j §CH 2>/dev/null; do :; done
            §T -F §CH 2>/dev/null
            §T -X §CH 2>/dev/null
          done
        }
        stop_watchdog() {
          P=§(cat §W/wd.pid 2>/dev/null)
          if [ -n "§P" ] && tr '\0' ' ' < /proc/§P/cmdline 2>/dev/null | grep -q $WD_TAG; then
            kill §P 2>/dev/null
            i=0
            while [ -d /proc/§P ] && [ §i -lt 30 ]; do sleep 0.1; i=§((i+1)); done
            [ -d /proc/§P ] && kill -9 §P 2>/dev/null
          fi
          rm -f §W/wd.pid
        }
    """

    /**
     * Runs detached as root (setsid, out of the app's cgroup so force-stop doesn't take it along, not killed for
     * memory): every second, the engine must still be the same process (PID and start time) and the marker must exist,
     * else it removes everything and ends. Every 5 s it puts our OUTPUT jumps back if netd rewrote the chain.
     */
    private val watchdog = """
        $common
        PID=§2
        START=§3
        V6NAT=§4
        echo §§ > §W/wd.pid
        for G in /sys/fs/cgroup/cgroup.procs /acct/cgroup.procs; do [ -f §G ] && echo §§ > §G 2>/dev/null; done
        echo -1000 > /proc/§§/oom_score_adj 2>/dev/null
        quit() {
          cleanup
          rm -f §W/on
          [ "§(cat §W/wd.pid 2>/dev/null)" = "§§" ] && rm -f §W/wd.pid
          echo "§(date) rules removed: §1"
          exit 0
        }
        trap 'quit "stopped by a signal"' TERM HUP INT
        echo "§(date) watching the engine, pid §PID"
        N=0
        while :; do
          [ -f §W/on ] || quit "the capture was stopped"
          S=§(sed 's/^.*) //' /proc/§PID/stat 2>/dev/null | cut -d' ' -f20)
          [ "§S" = "§START" ] || quit "the engine (pid §PID) is gone"
          N=§((N+1))
          if [ §((N % 5)) -eq 0 ]; then
            for T in "iptables -w -t nat" "iptables -w -t filter" "ip6tables -w -t filter"; do
              §T -C OUTPUT -j §CH 2>/dev/null || { §T -I OUTPUT 1 -j §CH 2>/dev/null && echo "§(date) put the jump back: §T"; }
            done
            if [ "§V6NAT" = 1 ]; then
              ip6tables -w -t nat -C OUTPUT -j §CH 2>/dev/null || ip6tables -w -t nat -I OUTPUT 1 -j §CH 2>/dev/null
            fi
          fi
          sleep 1
        done
    """

    private fun startScript(groups: List<Group>, ports: List<Port>, pid: String, preview: Boolean = false): String {
        val self = android.os.Process.myUid()
        val perApp = groups.joinToString("\n") { g ->
            val p = ports.firstOrNull { it.uid == g.uid } ?: throw IOException("the engine opened no port for uid ${g.uid}")
            val port = if (preview) "<port for ${g.uid}>" else p.port.toString()
            val v6ok = if (p.v6) 1 else 0
            """
            # ${g.apps.joinToString(", ")}
            iptables -w -t nat -A §CH -p tcp -m owner --uid-owner ${g.uid} -j REDIRECT --to-ports $port || fail "iptables: REDIRECT failed for uid ${g.uid}"
            iptables -w -A §CH -p udp --dport 443 -m owner --uid-owner ${g.uid} -j REJECT --reject-with icmp-port-unreachable || fail "iptables: the QUIC rule failed for uid ${g.uid}"
            if [ §V6NAT = 1 ] && [ $v6ok = 1 ]; then
              ip6tables -w -t nat -A §CH -p tcp -m owner --uid-owner ${g.uid} -j REDIRECT --to-ports $port || fail "ip6tables: REDIRECT failed for uid ${g.uid}"
            else
              ip6tables -w -A §CH -p tcp -m owner --uid-owner ${g.uid} -j REJECT --reject-with tcp-reset || fail "ip6tables: the IPv6 rule failed for uid ${g.uid}"
            fi
            ip6tables -w -A §CH -p udp --dport 443 -m owner --uid-owner ${g.uid} -j REJECT --reject-with icmp6-port-unreachable || fail "ip6tables: the QUIC rule failed for uid ${g.uid}"
            """
        }
        return sh("""
            echo ${NetcapCert.GRANTED}
            echo "Root access granted"
            $common
            fail() { echo "§1"; cleanup; rm -f §W/on; exit 4; }
            mkdir -p §W && chmod 700 §W || { echo "cannot make §W"; exit 3; }
            # whatever an earlier capture left: its watchdog, rules and chains
            rm -f §W/on
            stop_watchdog
            cleanup
            PID=$pid
            SELF=$self
            START=§(sed 's/^.*) //' /proc/§PID/stat 2>/dev/null | cut -d' ' -f20)
            [ -n "§START" ] || fail "the engine (pid §PID) is not running"
            [ "§(stat -c %u /proc/§PID)" = "§SELF" ] || fail "pid §PID is not Kirino's engine"
            if ip6tables -w -t nat -S OUTPUT >/dev/null 2>&1; then V6NAT=1; else V6NAT=0; fi
            echo "Adding the rules (chain §CH)"
            # loopback and the engine itself (AntiGem's uid) are never redirected: no loops
            iptables -w -t nat -N §CH || fail "iptables: cannot make the chain (nat table)"
            iptables -w -t nat -A §CH -o lo -j RETURN || fail "iptables failed"
            iptables -w -t nat -A §CH -d 127.0.0.0/8 -j RETURN || fail "iptables failed"
            iptables -w -t nat -A §CH -m owner --uid-owner §SELF -j RETURN || fail "iptables failed"
            iptables -w -N §CH || fail "iptables: cannot make the chain (filter table)"
            ip6tables -w -N §CH || fail "ip6tables: cannot make the chain (filter table)"
            ip6tables -w -A §CH -o lo -j RETURN || fail "ip6tables failed"
            if [ §V6NAT = 1 ]; then
              ip6tables -w -t nat -N §CH || fail "ip6tables: cannot make the chain (nat table)"
              ip6tables -w -t nat -A §CH -o lo -j RETURN || fail "ip6tables failed"
              ip6tables -w -t nat -A §CH -d ::1/128 -j RETURN || fail "ip6tables failed"
              ip6tables -w -t nat -A §CH -m owner --uid-owner §SELF -j RETURN || fail "ip6tables failed"
            fi
            # each app: TCP to its engine port; QUIC (UDP 443) refused so it uses TCP + TLS; IPv6 redirected or refused
            $perApp
            iptables -w -t nat -I OUTPUT 1 -j §CH || fail "iptables: cannot hook the chain into OUTPUT (nat)"
            iptables -w -I OUTPUT 1 -j §CH || fail "iptables: cannot hook the chain into OUTPUT (filter)"
            ip6tables -w -I OUTPUT 1 -j §CH || fail "ip6tables: cannot hook the chain into OUTPUT (filter)"
            if [ §V6NAT = 1 ]; then ip6tables -w -t nat -I OUTPUT 1 -j §CH || fail "ip6tables: cannot hook the chain into OUTPUT (nat)"; fi
            # the watchdog: no watchdog, no rules
            touch §W/on
            cat > §W/wd.sh <<'ANTIGEM_WD_EOF'
            $watchdog
            ANTIGEM_WD_EOF
            chmod 700 §W/wd.sh
            if command -v setsid >/dev/null 2>&1; then
              setsid sh §W/wd.sh $WD_TAG "§PID" "§START" "§V6NAT" </dev/null >§W/wd.log 2>&1 &
            else
              nohup sh §W/wd.sh $WD_TAG "§PID" "§START" "§V6NAT" </dev/null >§W/wd.log 2>&1 &
            fi
            i=0
            while [ ! -s §W/wd.pid ] && [ §i -lt 30 ]; do sleep 0.1; i=§((i+1)); done
            WD=§(cat §W/wd.pid 2>/dev/null)
            { [ -n "§WD" ] && [ -d /proc/§WD ]; } || fail "the watchdog did not start, so the rules were removed again"
            if [ §V6NAT = 1 ]; then echo "IPv6 is redirected too"; else echo "This phone can't redirect IPv6, so the apps' IPv6 connections are refused (they use IPv4)"; fi
            echo "Watchdog running (pid §WD): it removes the rules if the engine stops"
            echo $MARK_ON
        """)
    }

    private fun stopScript(): String = sh("""
        echo ${NetcapCert.GRANTED}
        echo "Root access granted"
        $common
        rm -f §W/on
        stop_watchdog
        cleanup
        echo "Removed the root capture rules"
        echo $MARK_OFF
    """)
}
