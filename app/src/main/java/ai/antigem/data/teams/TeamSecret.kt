package ai.antigem.data.teams

import android.content.Context
import ai.antigem.data.preferences.SecretAtRest
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Who is calling `team_mcp` (docs/teams/02-runtime.md § Engine adapters): a member session's token is
 * `<sessionId>.<HMAC(secret, sessionId)>`. The secret stays in app-private storage, never in `~/.antigem` where members
 * could read it.
 */
object TeamSecret {
    private const val PREFS = "teams_secret"
    private const val KEY = "secret"

    @Volatile
    private var secret: ByteArray? = null

    fun init(context: Context) {
        if (secret != null) return
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = SecretAtRest.read(sp, KEY)
        secret = if (saved.length == 64) hexToBytes(saved) else {
            val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
            sp.edit().putString(KEY, SecretAtRest.encrypt(b.toHex())).apply()
            b
        }
    }

    fun token(sessionId: String): String = "$sessionId.${mac(sessionId)}"

    /** The session id of a valid token, or null. */
    fun verify(token: String?): String? {
        val t = token?.trim().orEmpty()
        val dot = t.lastIndexOf('.')
        if (dot <= 0) return null
        val id = t.substring(0, dot)
        val given = t.substring(dot + 1)
        val want = mac(id)
        return if (MessageDigest.isEqual(given.toByteArray(), want.toByteArray())) id else null
    }

    private fun mac(id: String): String {
        val key = secret ?: error("TeamSecret.init was not called")
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(id.toByteArray()).toHex().take(32)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun hexToBytes(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
