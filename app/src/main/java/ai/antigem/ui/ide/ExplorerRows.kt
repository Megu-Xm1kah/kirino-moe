package ai.antigem.ui.ide

import java.io.File
import java.io.IOException

// Only read small, regular Git metadata files. Never follow a gitdir to an unknown project.
private fun File.gitLine(): String? {
    if (!isFile || length() !in 1L..8192L || oneDataForm(canonicalPath) != oneDataForm(absolutePath)) return null
    return bufferedReader().use { it.readLine() }
}

// Resolve the original path first. In particular, link/.. can leave the apparent parent.
private fun checkedGitPath(base: File, value: String, directory: Boolean): File? {
    val original = if (value.startsWith('/')) File(value) else File(base, value)
    if (if (directory) !original.isDirectory else !original.isFile) return null
    val actual = oneDataForm(original.canonicalPath)
    if (actual != oneDataForm(original.normalize().absolutePath)) return null
    return File(actual)
}

internal fun verifiedWorktrees(paths: Collection<String>): Map<String, String> {
    val candidates = paths.filter { it.startsWith('/') }.associateBy { oneDataForm(it.trimEnd('/')) }
    val links = mutableMapOf<String, String>()
    for ((path, original) in candidates) {
        try {
            val git = File(path, ".git")
            val line = git.gitLine()?.takeIf { it.startsWith("gitdir: ") } ?: continue
            val admin = checkedGitPath(git.parentFile ?: continue, line.removePrefix("gitdir: "), true) ?: continue
            val registry = admin.parentFile?.takeIf { it.name == "worktrees" } ?: continue
            val common = registry.parentFile?.takeIf { it.name == ".git" } ?: continue
            val main = candidates[oneDataForm(common.parent ?: continue)] ?: continue
            if (main == original || checkedGitPath(common, "HEAD", false) == null) continue
            if (checkedGitPath(admin, File(admin, "commondir").gitLine() ?: continue, true) != common) continue
            val back = checkedGitPath(admin, File(admin, "gitdir").gitLine() ?: continue, false) ?: continue
            if (back.path == path + "/.git" && back.path == oneDataForm(git.canonicalPath)) links[original] = main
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
