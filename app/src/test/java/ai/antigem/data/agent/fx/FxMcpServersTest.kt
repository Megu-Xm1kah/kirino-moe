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
    fun config_buildsStdioHttpAndSseEntries() {
        val servers = fxMcpServersFromConfig(
            """
            {"mcpServers":{
              "local":{"command":"/usr/bin/tool","args":["mcp","--flag"],"env":{"KEY":"value"}},
              "remote":{"serverUrl":"https://mcp.example.com/mcp","headers":{"X-Api-Key":"secret"}},
              "events":{"url":"http://127.0.0.1:8000/sse","type":"sse"}
            }}
            """.trimIndent()
        )
        assertEquals(3, servers.size)

        val local = servers.entry("local")
        assertEquals("stdio", (local["type"] as JsonPrimitive).content)
        assertEquals("/usr/bin/tool", (local["command"] as JsonPrimitive).content)
        assertEquals(2, (local["args"] as JsonArray).size)
        val env = (local["env"] as JsonArray).single() as JsonObject
        assertEquals("KEY", (env["name"] as JsonPrimitive).content)
        assertEquals("value", (env["value"] as JsonPrimitive).content)
        // stdio entries carry no URL
        assertNull(local["url"])

        val remote = servers.entry("remote")
        assertEquals("http", (remote["type"] as JsonPrimitive).content)
        assertEquals("https://mcp.example.com/mcp", (remote["url"] as JsonPrimitive).content)
        val header = (remote["headers"] as JsonArray).single() as JsonObject
        assertEquals("X-Api-Key", (header["name"] as JsonPrimitive).content)

        assertEquals("sse", (servers.entry("events")["type"] as JsonPrimitive).content)
    }

    @Test
    fun config_skipsDisabledAndBrokenEntries() {
        val servers = fxMcpServersFromConfig(
            """
            {"mcpServers":{
              "off":{"command":"tool","disabled":true},
              "empty":{},
              "noCommand":{"args":["x"]},
              "ok":{"command":"tool"}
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
        assertEquals(setOf("ok"), servers.names())
        assertEquals("https://mcp.example.com/mcp", (servers.entry("ok")["url"] as JsonPrimitive).content)
    }

    @Test
    fun config_dropsEntriesWithMalformedArgs() {
        val servers = fxMcpServersFromConfig(
            """
            {"mcpServers":{
              "mixed":{"command":"tool","args":["ok", 1, true]},
              "object":{"command":"tool","args":{"x":1}},
              "nullArg":{"command":"tool","args":["ok", null]},
              "stringArgs":{"command":"tool","args":"--flag"},
              "nullArgs":{"command":"tool","args":null},
              "okArgs":{"command":"tool","args":["mcp","--flag"]}
            }}
            """.trimIndent()
        )
        // one bad argument rejects the whole entry: never the command with only the parsed args
        assertEquals(setOf("nullArgs", "okArgs"), servers.names())
        val args = servers.entry("okArgs")["args"] as JsonArray
        assertEquals(listOf("mcp", "--flag"), args.map { (it as JsonPrimitive).content })
        assertNull(servers.entry("nullArgs")["args"])
    }

    @Test
    fun merge_teamEntryWinsByName() {
        val normal = fxMcpServersFromConfig("""{"mcpServers":{"team":{"command":"normal-team"},"web":{"command":"web"}}}""")
        val team = JsonArray(listOf(buildJsonObject {
            put("type", "http")
            put("name", "team")
            put("url", "http://127.0.0.1/team")
        }))
        val merged = fxMergeMcpServers(normal, team)
        assertEquals(2, merged.size)
        assertEquals("http://127.0.0.1/team", (merged.entry("team")["url"] as JsonPrimitive).content)
        assertNull(merged.entry("team")["command"])
        assertEquals("web", (merged.entry("web")["command"] as JsonPrimitive).content)
    }

    @Test
    fun merge_emptySidesAndUnnamedEntries() {
        val team = JsonArray(listOf(buildJsonObject { put("name", "team"); put("url", "u") }))
        assertEquals(team, fxMergeMcpServers(JsonArray(emptyList()), team))
        val normal = JsonArray(listOf(buildJsonObject { put("name", "web"); put("url", "w") }))
        assertEquals(normal, fxMergeMcpServers(normal, JsonArray(emptyList())))

        val unnamed = JsonArray(listOf(buildJsonObject { put("command", "a") }, buildJsonObject { put("command", "b") }))
        // two unnamed entries plus the team's named one
        assertEquals(3, fxMergeMcpServers(unnamed, team).size)
        // duplicates by name collapse to the last entry
        val twice = JsonArray(listOf(
            buildJsonObject { put("name", "x"); put("url", "first") },
            buildJsonObject { put("name", "x"); put("url", "second") }
        ))
        assertEquals(1, fxMergeMcpServers(twice, JsonArray(emptyList())).size)
        assertEquals("second", (fxMergeMcpServers(twice, JsonArray(emptyList())).entry("x")["url"] as JsonPrimitive).content)
    }
}
