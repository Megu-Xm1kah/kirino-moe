package ai.antigem.ui.components.pet.pack

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/*
 * The Pet Store: pets published in GitHub repositories (antigem/antigem_pets built in, plus any the user adds by
 * link). Each repository has an index.json (tools/build.py in antigem_pets writes it) listing every pet with its store
 * picture and its zip; downloads are pinned to the commit that holds them and checked against their SHA-256, then go
 * through the normal pack import. A pet shows Update when the store's zip differs from the one installed from it.
 * Lists are fetched only when the store opens (or Refresh), and kept for offline viewing.
 */
object PetStore {
    const val DEFAULT_REPO = "antigem/antigem_pets"
    /** The built-in store's name before it moved to the antigem organization: pets installed then saved this one. */
    private const val OLD_DEFAULT_REPO = "SantoshKurmi/antigem_pets"
    private const val INDEX_FORMAT = "antigem-pet-index"
    private const val MAX_INDEX = 4L * 1024 * 1024
    private val COMMIT = Regex("^[0-9a-f]{40}$")
    private val REPO = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}$")
    /** A file path in a community pet's repository: plain URL-safe names, no "..". */
    private val COMMUNITY_PATH = Regex("^[A-Za-z0-9_-][A-Za-z0-9._-]*(/[A-Za-z0-9_-][A-Za-z0-9._-]*)*$")

    /** One place pets come from: a GitHub repository (and branch / folder) or an index.json link. */
    data class Source(
        /** Stable key: "owner/repo", "owner/repo@branch/path" or the index URL. */
        val key: String,
        val name: String,
        /** Raw files base without the ref ("https://raw.githubusercontent.com/o/r"), null for a plain index URL. */
        val rawRepo: String?,
        val ref: String,
        /** Folder inside the repository ("" = root), ending in "/" when set. */
        val path: String,
        /** For a plain index URL: its folder. */
        val baseUrl: String?,
        val page: String,
        val builtIn: Boolean
    ) {
        val indexUrl: String get() = if (rawRepo != null) "$rawRepo/$ref/${path}index.json" else baseUrl + "index.json"
        fun fileUrl(file: String, commit: String): String =
            if (rawRepo != null) "$rawRepo/${commit.ifBlank { ref }}/$path$file" else baseUrl + file
    }

    data class Entry(
        val source: Source,
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val authors: List<String>,
        val license: String,
        val tags: List<String>,
        val emoji: String,
        val pixelArt: Boolean,
        val animations: Int,
        val frames: Int,
        val states: List<String>,
        val previewUrl: String,
        val zipUrl: String,
        /** The same file from the branch, when the pinned commit fails. */
        val zipFallbackUrl: String,
        val size: Long,
        val sha256: String,
        val link: String,
        val minApp: String
    ) {
        val key: String get() = source.key + "#" + id
    }

    class Catalog(val entries: List<Entry>, val error: String?, val fetchedAt: Long, val loading: Boolean)

    enum class State { GET, INSTALLED, UPDATE, OTHER }

    private var app: Context? = null
    private val client by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    private val _sources = MutableStateFlow<List<Source>>(emptyList())
    val sources: StateFlow<List<Source>> = _sources.asStateFlow()
    private val _catalogs = MutableStateFlow<Map<String, Catalog>>(emptyMap())
    val catalogs: StateFlow<Map<String, Catalog>> = _catalogs.asStateFlow()
    /** Entry key → download progress 0..1 (installing now). */
    private val _busy = MutableStateFlow<Map<String, Float>>(emptyMap())
    val busy: StateFlow<Map<String, Float>> = _busy.asStateFlow()

    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        _sources.value = listOf(builtIn()) + loadCustom()
        // the last lists, for the store offline
        val cached = HashMap<String, Catalog>()
        for (s in _sources.value) cacheFile(s)?.takeIf { it.isFile }?.let { f ->
            runCatching { cached[s.key] = Catalog(parse(s, f.readText()), null, f.lastModified(), false) }
        }
        _catalogs.value = cached
    }

    private fun builtIn() = github(DEFAULT_REPO.substringBefore('/'), DEFAULT_REPO.substringAfter('/'), "HEAD", "", builtIn = true)!!

    private fun github(owner: String, repo: String, ref: String, path: String, builtIn: Boolean = false): Source? {
        val r = repo.removeSuffix(".git")
        if (!REPO.matches("$owner/$r")) return null
        val p = path.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        val key = "$owner/$r" + (if (ref != "HEAD" || p.isNotEmpty()) "@$ref/$p".trimEnd('/') else "")
        return Source(
            key = key, name = if (builtIn) "AntiGem Pets" else "$owner/$r",
            rawRepo = "https://raw.githubusercontent.com/$owner/$r", ref = ref, path = p, baseUrl = null,
            page = "https://github.com/$owner/$r" + if (ref != "HEAD" || p.isNotEmpty()) "/tree/$ref/$p".trimEnd('/') else "",
            builtIn = builtIn
        )
    }

    /**
     * A source from what the user typed: "owner/repo", a GitHub link (…/tree/branch/folder too), a raw.githubusercontent
     * link, or any https link to an index.json. Null when it is none of these.
     */
    fun parseLink(text: String): Source? {
        val t = text.trim().removeSuffix("/")
        if (REPO.matches(t)) return github(t.substringBefore('/'), t.substringAfter('/'), "HEAD", "")
        val gh = Regex("^https?://(?:www\\.)?github\\.com/([^/]+)/([^/?#]+)(?:/(?:tree|blob)/([^/?#]+)((?:/[^?#]*)?))?").find(t)
        if (gh != null) {
            val (o, r, ref, path) = gh.destructured
            return github(o, r, ref.ifBlank { "HEAD" }, path.removeSuffix("/index.json"))
        }
        val raw = Regex("^https://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)((?:/[^?#]*)?)$").find(t)
        if (raw != null) {
            val (o, r, ref, path) = raw.destructured
            return github(o, r, ref, path.removeSuffix("index.json").trimEnd('/'))
        }
        // https anywhere; plain http only on this phone (a store served from a computer over adb reverse, for testing)
        val local = t.startsWith("http://127.0.0.1") || t.startsWith("http://localhost")
        if ((t.startsWith("https://") || local) && t.endsWith(".json")) {
            val base = t.substringBeforeLast('/') + "/"
            return Source(t, t.substringAfter("://").substringBefore('/'), null, "", "", base, t, false)
        }
        return null
    }

    // ------------------------------------------------------------------------------------------------ sources

    private fun sourcesFile(): File? = app?.filesDir?.let { File(it, "pets/store_sources.json") }
    private fun cacheFile(s: Source): File? = app?.cacheDir?.let { File(it, "pet-store/" + s.key.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json") }

    private fun loadCustom(): List<Source> = runCatching {
        val a = JSONArray(sourcesFile()!!.readText())
        (0 until a.length()).mapNotNull { parseLink(a.optString(it)) }
    }.getOrDefault(emptyList())

    private fun saveCustom() {
        val a = JSONArray()
        _sources.value.filter { !it.builtIn }.forEach { a.put(it.page) }
        sourcesFile()?.let { f -> f.parentFile?.mkdirs(); f.writeText(a.toString()) }
    }

    /** Adds a source after reading its list once (so a wrong link is caught now). */
    suspend fun addSource(text: String): Result<Source> = withContext(Dispatchers.IO) {
        val s = parseLink(text) ?: return@withContext Result.failure(IllegalArgumentException("not a GitHub repository link or an index.json link"))
        if (_sources.value.any { it.key == s.key }) return@withContext Result.failure(IllegalArgumentException("already added"))
        val r = refreshOne(s)
        if (r.error != null) return@withContext Result.failure(IllegalStateException(r.error))
        _sources.value = _sources.value + s
        saveCustom()
        Result.success(s)
    }

    fun removeSource(key: String) {
        val s = _sources.value.firstOrNull { it.key == key && !it.builtIn } ?: return
        _sources.value = _sources.value - s
        _catalogs.value = _catalogs.value - key
        cacheFile(s)?.delete()
        saveCustom()
    }

    // ------------------------------------------------------------------------------------------------ lists

    /** Fetches every source's list (all at once). */
    suspend fun refresh() {
        withContext(Dispatchers.IO) {
            kotlinx.coroutines.coroutineScope {
                _sources.value.map { s -> async { refreshOne(s) } }.awaitAll()
            }
        }
    }

    private fun refreshOne(s: Source): Catalog {
        val old = _catalogs.value[s.key]
        _catalogs.value = _catalogs.value + (s.key to Catalog(old?.entries.orEmpty(), null, old?.fetchedAt ?: 0L, true))
        val result = try {
            val req = Request.Builder().url(s.indexUrl).header("Cache-Control", "no-cache").header("User-Agent", "Kirino").build()
            val text = client.newCall(req).execute().use { r ->
                if (r.code == 404) throw IllegalStateException("no index.json there")
                if (!r.isSuccessful) throw IllegalStateException("the server answered ${r.code}")
                val body = r.body ?: throw IllegalStateException("empty answer")
                if (body.contentLength() > MAX_INDEX) throw IllegalStateException("the list is too big")
                body.string()
            }
            val entries = parse(s, text)
            cacheFile(s)?.let { f -> f.parentFile?.mkdirs(); f.writeText(text) }
            Catalog(entries, null, System.currentTimeMillis(), false)
        } catch (e: Exception) {
            Catalog(old?.entries.orEmpty(), e.message ?: e.javaClass.simpleName, old?.fetchedAt ?: 0L, false)
        }
        _catalogs.value = _catalogs.value + (s.key to result)
        return result
    }

    private fun parse(s: Source, text: String): List<Entry> {
        val o = JSONObject(text)
        if (o.optString("format") != INDEX_FORMAT) throw IllegalStateException("not a pet list (format must be $INDEX_FORMAT)")
        if (o.optInt("format_version", 1) > 1) throw IllegalStateException("this list needs a newer Kirino")
        val arr = o.optJSONArray("pets") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { p -> runCatching { entry(s, p) }.getOrNull() }
            .distinctBy { it.id }
    }

    private fun entry(s: Source, p: JSONObject): Entry? {
        val id = p.getString("id")
        if (!Regex("^[a-z0-9]+(-[a-z0-9]+)*$").matches(id)) return null
        val zip = p.getString("zip")
        val sha = p.getString("sha256").lowercase()
        if (zip.contains("..") || zip.startsWith("/") || !Regex("^[0-9a-f]{64}$").matches(sha)) return null
        val commit = p.optString("commit").lowercase().takeIf { COMMIT.matches(it) }.orEmpty()
        val preview = p.optString("preview")
        val previewCommit = p.optString("preview_commit").lowercase().takeIf { COMMIT.matches(it) }.orEmpty()
        // A community pet (antigem_pets community/<id>.json): its files are in its maker's repository, always read at
        // the reviewed commit (never a branch), and the zip is still checked against sha256 before it is imported.
        val upstream = p.optString("repo").takeIf { it.isNotEmpty() }
        if (upstream != null && (!REPO.matches(upstream) || commit.isEmpty() || !COMMUNITY_PATH.matches(zip))) return null
        fun upstreamUrl(file: String) = "https://raw.githubusercontent.com/$upstream/$commit/$file"
        fun strings(k: String) = p.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
        val authors = p.optJSONArray("authors")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } } }.orEmpty()
        return Entry(
            source = s, id = id,
            name = p.optString("name", id).take(40),
            version = p.optString("version").take(40),
            description = p.optString("description").take(400),
            authors = authors,
            license = p.optString("license").take(40),
            tags = strings("tags").take(8),
            emoji = p.optString("emoji").take(8),
            pixelArt = p.optBoolean("pixel_art", false),
            animations = p.optInt("animations"),
            frames = p.optInt("frames"),
            states = strings("states"),
            previewUrl = when {
                preview.isBlank() || preview.contains("..") -> ""
                upstream != null -> if (COMMUNITY_PATH.matches(preview)) upstreamUrl(preview) else ""
                else -> s.fileUrl(preview, previewCommit)
            },
            zipUrl = if (upstream != null) upstreamUrl(zip) else s.fileUrl(zip, commit),
            zipFallbackUrl = if (upstream != null) upstreamUrl(zip) else s.fileUrl(zip, ""),
            size = p.optLong("size"),
            sha256 = sha,
            link = p.optString("source").takeIf { it.startsWith("https://") } ?: s.page,
            minApp = p.optString("min_app")
        )
    }

    /** Every entry of every source (the built-in one first). */
    fun all(cats: Map<String, Catalog>, sources: List<Source>): List<Entry> = sources.flatMap { cats[it.key]?.entries.orEmpty() }

    fun stateOf(e: Entry, packs: List<PackInfo>): State {
        val p = packs.firstOrNull { it.id == e.id } ?: return State.GET
        val sameSource = p.storeSource == e.source.key || (e.source.builtIn && p.storeSource.equals(OLD_DEFAULT_REPO, ignoreCase = true))
        if (!sameSource) return State.OTHER
        return if (p.storeSha == e.sha256) State.INSTALLED else State.UPDATE
    }

    // ------------------------------------------------------------------------------------------------ install

    /** Downloads [e], checks size and SHA-256, imports it and remembers where it came from (for updates). */
    suspend fun install(e: Entry): Result<PetPacks.ImportResult> = withContext(Dispatchers.IO) {
        val ctx = app ?: return@withContext Result.failure(IllegalStateException("the app is not ready yet"))
        if (_busy.value.containsKey(e.key)) return@withContext Result.failure(IllegalStateException("already downloading"))
        _busy.value = _busy.value + (e.key to 0f)
        val tmp = File(ctx.cacheDir, "pet-store-${System.nanoTime()}.zip")
        try {
            if (e.size > PackLimits.ZIP_BYTES) throw PackError("pack-size", "${e.name} is over 64 MB")
            var ok = download(e.zipUrl, tmp, e) && sha(tmp) == e.sha256
            // the pinned commit can lag a fresh push; the branch copy must match the list too
            if (!ok && e.zipFallbackUrl != e.zipUrl) ok = download(e.zipFallbackUrl, tmp, e) && sha(tmp) == e.sha256
            if (!ok) throw PackError("store-changed", "${e.name} changed on the store while the list was loading: refresh and try again")
            val store = JSONObject().put("source", e.source.key).put("entry", e.id).put("version", e.version).put("sha256", e.sha256)
            Result.success(PetPacks.importZip(tmp, origin = "store", store = store))
        } catch (x: Exception) {
            Result.failure(x)
        } finally {
            tmp.delete()
            _busy.value = _busy.value - e.key
        }
    }

    private fun download(url: String, to: File, e: Entry): Boolean {
        val req = Request.Builder().url(url).header("User-Agent", "Kirino").build()
        return client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return false
            val body = r.body ?: return false
            val total = body.contentLength().takeIf { it > 0 } ?: e.size
            body.byteStream().use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var n = 0L
                    while (true) {
                        val k = input.read(buf)
                        if (k < 0) break
                        n += k
                        if (n > PackLimits.ZIP_BYTES) throw PackError("pack-size", "${e.name} is over 64 MB")
                        out.write(buf, 0, k)
                        if (total > 0) _busy.value = _busy.value + (e.key to (n.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            true
        }
    }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val k = s.read(buf)
                if (k < 0) break
                d.update(buf, 0, k)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}
