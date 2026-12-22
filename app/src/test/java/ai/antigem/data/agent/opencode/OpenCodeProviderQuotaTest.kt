package ai.antigem.data.agent.opencode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class OpenCodeProviderQuotaTest {

    @Test
    fun readGeminiWebEndpointResolvesFileKeyAndPreservesUrls() {
        val home = createTempDirectory("oc-quota-home").toFile()
        try {
            val secrets = File(home, ".secrets").apply { mkdirs() }
            File(secrets, "gemini-web.key").writeText("secret-token-123\n")
            val cfgDir = File(home, ".config/opencode").apply { mkdirs() }
            File(cfgDir, "opencode.jsonc").writeText(
                """
                {
                  // top-level comment
                  "providers": {
                    "gemini-web": {
                      "name": "Gemini Web (kirino-lab)",
                      /* block comment */
                      "settings": {
                        "baseURL": "https://8100-example.instabox.tech/v1",
                        "apiKey": "{file:~/.secrets/gemini-web.key}"
                      }
                    }
                  }
                }
                """.trimIndent()
            )

            val endpoint = OpenCodeProviderQuota.readGeminiWebEndpoint(home)
            assertNotNull(endpoint)
            assertEquals("gemini-web", endpoint!!.providerId)
            assertEquals("https://8100-example.instabox.tech/v1/quota", endpoint.quotaUrl)
            assertEquals("secret-token-123", endpoint.apiKey)
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun parseQuotaResponseMapsWindowsAndModelQuotaPill() {
        val json = """
            {
              "tier": "PRO",
              "five_hour": {
                "remaining_fraction": 0.7837,
                "used_percentage": 21.63,
                "remaining_credits": 1881,
                "reset_at": "2026-12-22T09:12:06+00:00"
              },
              "weekly": {
                "remaining_fraction": 0.9935,
                "used_percentage": 0.65,
                "remaining_credits": 19074,
                "reset_at": "2026-12-29T07:12:06+00:00"
              },
              "updated_at": 1797931202
            }
        """.trimIndent()

        val snap = OpenCodeProviderQuota.parseQuotaResponse("gemini-web", json)
        assertNotNull(snap)
        assertEquals("PRO", snap!!.tier)
        assertEquals(2, snap.windows.size)
        assertEquals("5h", snap.windows[0].label)
        assertEquals("7d", snap.windows[1].label)

        val modelQuota = snap.toModelQuota("gemini-web/gemini-helium")
        assertNotNull(modelQuota)
        assertEquals("gemini-web/gemini-helium", modelQuota!!.modelId)
        assertEquals("78.4%", modelQuota.pillText)
        assertEquals(false, modelQuota.pillIsWeekly)
        assertEquals(0.9935f, modelQuota.weeklyRemainingFraction!!, 0.0001f)
    }

    @Test
    fun parseQuotaResponseReturnsNullWhenBothWindowsMissing() {
        assertNull(OpenCodeProviderQuota.parseQuotaResponse("gemini-web", """{"tier":"PRO"}"""))
    }
}
