package ai.antigem.data.agent.fx

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ACP MCP server shaping and merge (no bridge, no config on disk). */
class FxMcpServersTest {

    private fun JsonArray.entry(name: String): JsonObject =
        mapNotNull { it as? JsonObject }.first { (it["name"] as? JsonPrimitive)?.content == name }

    private fun JsonArray.names(): Set<String> =
        mapNotNull { it as? JsonObject }.mapNotNull { (it["name"] as? JsonPrimitive)?.content }.toSet()

    @Test
    fun config_buildsStdioAndSkipsHttpAndSseEntries() {
        val servers = fxMcpServersFromConfig(
            """
            {"mcpServers":{
              "local":{"command":"/usr/bin/tool","args":["mcp","--flag"],"env":{"KEY":"value"}},
              "remote":{"serverUrl":"https://mcp.example.com/mcp","headers":{"X-Api-Key":"secret"}},
              "events":{"url":"http://127.0.0.1:8000/sse","type":"sse"}
            }}
            """.trimIndent()
        )
        assertEquals(setOf("local"), servers.names())

        val local = servers.entry("local")
        assertNull(local["type"])
        assertEquals("/usr/bin/tool", (local["command"] as JsonPrimitive).content)
        assertEquals(2, (local["args"] as JsonArray).size)
        val env = (local["env"] as JsonArray).single() as JsonObject
        assertEquals("KEY", (env["name"] as JsonPrimitive).content)
        assertEquals("value", (env["value"] as JsonPrimitive).content)
        // stdio entries carry no URL
        assertNull(local["url"])
    }

    @Test
    fun config_skipsDisabledAndBrokenEntries() {
        val servers = fxMcpServersFromConfig(
            """
            {"mcpServers":{
              "off":{"command":"/usr/bin/tool","disabled":true},
              "empty":{},
              "noCommand":{"args":["x"]},
              "ok":{"command":"/usr/bin/tool"}
            }}
            """.trimIndent()
        )
        assertEquals(1, servers.size)
        assertEquals("ok", (servers.entry("ok")["name"] as JsonPrimitive).content)
    }

    @Test
    fun config_malformedOrMissingIsEmpty() {
        assertTrue(fxMcpServersFromConfig(null).isEmpty())
        assertTrue(fxMcpServersFromConfig("").isEmpty())
        assertTrue(fxMcpServersFromConfig("not json").isEmpty())
        assertTrue(fxMcpServersFromConfig("""{"other":{}}""").isEmpty())
        // a server list that is not an object is ignored, not crashed on
        assertTrue(fxMcpServersFromConfig("""{"mcpServers":[]}""").isEmpty())
    }

    @Test
    fun config_rejectsInvalidRemoteUrls() {
        val servers = fxMcpServersFromConfig(
            """
            {"mcpServers":{
              "noScheme":{"url":"mcp.example.com/mcp"},
              "wrongScheme":{"url":"ftp://mcp.example.com/mcp"},
              "noHost":{"url":"https:///mcp"},
              "emptyHost":{"url":"http://"},
              "blank":{"url":"   "},
              "ok":{"url":"https://mcp.example.com/mcp"}
            }}
            """.trimIndent()
        )
        // all URL-based transports (even valid https) are skipped because fx ACP rejects http/sse
        assertTrue(servers.isEmpty())
    }

    @Test
    fun config_dropsEntriesWithMalformedArgs() {
        val servers = fxMcpServersFromConfig(
            """
            {"mcpServers":{
              "mixed":{"command":"/usr/bin/tool","args":["ok", 1, true]},
              "object":{"command":"/usr/bin/tool","args":{"x":1}},
              "nullArg":{"command":"/usr/bin/tool","args":["ok", null]},
              "stringArgs":{"command":"/usr/bin/tool","args":"--flag"},
              "nullArgs":{"command":"/usr/bin/tool","args":null},
              "okArgs":{"command":"/usr/bin/tool","args":["mcp","--flag"]}
            }}
            """.trimIndent()
        )
        // one bad argument rejects the whole entry: never the command with only the parsed args
        assertEquals(setOf("nullArgs", "okArgs"), servers.names())
        val args = servers.entry("okArgs")["args"] as JsonArray
        assertEquals(listOf("mcp", "--flag"), args.map { (it as JsonPrimitive).content })
        assertEquals(0, (servers.entry("nullArgs")["args"] as JsonArray).size)
    }

    @Test
    fun merge_teamEntryWinsByName() {
        val normal = fxMcpServersFromConfig("""{"mcpServers":{"team":{"command":"/usr/bin/normal-team"},"web":{"command":"/usr/bin/web"}}}""")
        val team = JsonArray(listOf(buildJsonObject {
            put("type", "stdio")
            put("name", "team")
            put("command", "/usr/bin/scoped-team")
        }))
        val merged = fxMergeMcpServers(normal, team)
        assertEquals(2, merged.size)
        assertEquals("/usr/bin/scoped-team", (merged.entry("team")["command"] as JsonPrimitive).content)
        assertNull(merged.entry("team")["type"])
        assertEquals("/usr/bin/web", (merged.entry("web")["command"] as JsonPrimitive).content)
    }

    @Test
    fun merge_emptySidesAndUnnamedEntries() {
        val team = JsonArray(listOf(buildJsonObject { put("name", "team"); put("command", "/bin/u"); put("args", JsonArray(emptyList())); put("env", JsonArray(emptyList())) }))
        assertEquals(team, fxMergeMcpServers(JsonArray(emptyList()), team))
        val normal = JsonArray(listOf(buildJsonObject { put("name", "web"); put("command", "/bin/w"); put("args", JsonArray(emptyList())); put("env", JsonArray(emptyList())) }))
        assertEquals(normal, fxMergeMcpServers(normal, JsonArray(emptyList())))

        val unnamed = JsonArray(listOf(buildJsonObject { put("command", "/bin/a") }, buildJsonObject { put("command", "/bin/b") }))
        // two unnamed entries plus the team's named one
        assertEquals(3, fxMergeMcpServers(unnamed, team).size)
        // duplicates by name collapse to the last entry
        val twice = JsonArray(listOf(
            buildJsonObject { put("name", "x"); put("command", "/bin/first") },
            buildJsonObject { put("name", "x"); put("command", "/bin/second") }
        ))
        assertEquals(1, fxMergeMcpServers(twice, JsonArray(emptyList())).size)
        assertEquals("/bin/second", (fxMergeMcpServers(twice, JsonArray(emptyList())).entry("x")["command"] as JsonPrimitive).content)
    }

    @Test
    fun merge_filtersUnsupportedTeamHttpAndSseEntries() {
        val normal = JsonArray(listOf(buildJsonObject {
            put("type", "stdio")
            put("name", "local")
            put("command", "/usr/bin/local")
        }))
        val team = JsonArray(listOf(
            buildJsonObject {
                put("type", "http")
                put("name", "team-http")
                put("url", "https://mcp.example.com/team")
            },
            buildJsonObject {
                put("type", "sse")
                put("name", "team-sse")
                put("url", "https://mcp.example.com/sse")
            },
            buildJsonObject {
                put("type", "stdio")
                put("name", "team-stdio")
                put("command", "/usr/bin/team")
            }
        ))
        val merged = fxMergeMcpServers(normal, team)
        assertEquals(setOf("local", "team-stdio"), merged.names())
    }

    @Test
    fun merge_trimsCommandAndRejectsMalformedArgsOrEnv() {
        val team = JsonArray(listOf(
            buildJsonObject {
                put("name", "trimmed")
                put("command", "  /usr/bin/ok  ")
            },
            buildJsonObject {
                put("name", "nullArgs")
                put("command", "/usr/bin/bad")
                put("args", kotlinx.serialization.json.JsonNull)
            },
            buildJsonObject {
                put("name", "strEnv")
                put("command", "/usr/bin/bad")
                put("env", "A=B")
            }
        ))
        val merged = fxMergeMcpServers(JsonArray(emptyList()), team)
        assertEquals(setOf("trimmed"), merged.names())
        val ok = merged.entry("trimmed")
        assertEquals("/usr/bin/ok", (ok["command"] as JsonPrimitive).content)
        assertEquals(0, (ok["args"] as JsonArray).size)
        assertEquals(0, (ok["env"] as JsonArray).size)
    }
}
