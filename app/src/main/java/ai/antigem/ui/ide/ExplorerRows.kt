package ai.antigem.ui.ide

import java.io.File
import java.io.IOException

// Only read small, regular Git metadata files. Never follow a gitdir to an unknown project.
private fun File.gitLine(): String? {
    if (!isFile || length() !in 1L..8192L || canonicalFile != absoluteFile) return null
    return bufferedReader().use { it.readLine() }
}

internal fun verifiedWorktrees(paths: Collection<String>): Map<String, String> {
    val candidates = paths.filter { it.startsWith('/') }.associateBy { oneDataForm(it.trimEnd('/')) }
    val links = mutableMapOf<String, String>()
    for ((path, original) in candidates) {
        try {
            val git = File(path, ".git")
            val line = git.gitLine()?.takeIf { it.startsWith("gitdir: ") } ?: continue
            fun resolve(base: File, value: String): File =
                (if (value.startsWith('/')) File(value) else File(base, value)).normalize()
            val admin = resolve(git.parentFile ?: continue, line.removePrefix("gitdir: "))
            val registry = admin.parentFile?.takeIf { it.name == "worktrees" } ?: continue
            val common = registry.parentFile?.takeIf { it.name == ".git" } ?: continue
            val main = candidates[oneDataForm(common.parent ?: continue)] ?: continue
            if (main == original || !File(common, "HEAD").isFile) continue
            if (resolve(admin, File(admin, "commondir").gitLine() ?: continue) != common) continue
            val back = resolve(admin, File(admin, "gitdir").gitLine() ?: continue)
            if (oneDataForm(back.path) == git.path) links[original] = main
        } catch (_: IOException) {
            // Missing, moved or unreadable checkouts stay independent.
        } catch (_: SecurityException) {
            // Outside the Android sandbox.
        }
    }
    return links
}

/** Keep matching visible entries and their ancestors, without loading closed directories. */
internal fun filterExplorerRows(rows: List<TreeRow>, query: String): List<TreeRow> {
    val needle = query.trim()
    if (needle.isEmpty()) return rows
    val result = ArrayList<TreeRow>()
    var ancestor = -1
    for (index in rows.indices.reversed()) {
        val row = rows[index]
        if (row.depth == ancestor || row is TreeRow.Item && row.node.name.contains(needle, ignoreCase = true)) {
            result.add(row)
            ancestor = row.depth - 1
        }
    }
    result.reverse()
    return result
}
