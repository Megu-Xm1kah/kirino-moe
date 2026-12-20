package ai.antigem.data.local.chroot

import ai.antigem.i18n.L
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream

/**
 * Writes a chroot to a document the user picked (SAF): the backup archive plus its sha256 file, and the clean
 * prebuilt image. The rootfs is read as root through [ChrootExec]; this object only owns the destination side.
 */
object ChrootBackup {
    /** Counts and hashes what is written (the file's size and sha256). */
    private class CountingOutputStream(out: OutputStream, private val digest: java.security.MessageDigest) : java.io.FilterOutputStream(out) {
        @Volatile var count = 0L
        override fun write(b: Int) { out.write(b); digest.update(b.toByte()); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); digest.update(b, off, len); count += len }
    }

    /**
     * Backs [install] up into [dest] (a document the user picked): chrootctl streams a tar of the rootfs (owners kept,
     * without /proc, /sdcard, shared folders …), compressed here. [clean]: a shareable image without homes and logins.
     * [shaDest] gets "<sha256>  <name>". A failed backup's file is removed.
     */
    suspend fun backup(context: Context, install: ChrootInstall, dest: Uri, format: ChrootManager.BackupFormat, clean: Boolean,
                       totalKbHint: Long?, shaDest: Uri? = null, shaName: String? = null, onLine: (String) -> Unit): ChrootManager.SuResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val raw = try { resolver.openOutputStream(dest, "w") } catch (e: Exception) { null }
            ?: return@withContext ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.cannotWriteTheChosenFile)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val counting = CountingOutputStream(java.io.BufferedOutputStream(raw, 1 shl 20), digest)
        var read = 0L
        val started = System.currentTimeMillis()
        onLine(if (clean) L.local.chrootManager.readingPathCleanImageNoHomes(install.path) else L.local.chrootManager.readingPath(install.path))
        val args = listOf("backup", "--root", install.path) + if (clean) listOf("--clean") else emptyList()
        val r = ChrootExec.runCtlStreaming(context, args, onLine) { input ->
            val compressor: OutputStream = when (format) {
                ChrootManager.BackupFormat.GZIP -> java.util.zip.GZIPOutputStream(counting, 1 shl 16)
                ChrootManager.BackupFormat.XZ -> org.tukaani.xz.XZOutputStream(counting, org.tukaani.xz.LZMA2Options(6))
            }
            compressor.use { c ->
                val buf = ByteArray(1 shl 18)
                var last = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    c.write(buf, 0, n)
                    read += n
                    val now = System.currentTimeMillis()
                    if (now - last > 3000) {
                        last = now
                        val pct = totalKbHint?.takeIf { it > 0 }?.let { " (~${(read * 100 / (it * 1024)).coerceAtMost(99)}%)" }.orEmpty()
                        onLine(L.local.chrootManager.valueMbReadPctValue2Mb(read / (1 shl 20), pct, counting.count / (1 shl 20)))
                    }
                }
            }
        }
        if (!r.ok || read == 0L) {
            // never delete the document the user picked (it may be an existing file): clear only what was partial
            runCatching { resolver.openOutputStream(dest, "wt")?.use { } }
            return@withContext if (r.ok) ChrootManager.SuResult(1, emptyList(), L.local.chrootManager.nothingWasReadFromTheRootfs) else r
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (shaDest != null) {
            runCatching { resolver.openOutputStream(shaDest, "w")?.use { it.write("$sha  ${shaName ?: "rootfs"}\n".toByteArray()) } }
                .onFailure { onLine(L.local.chrootManager.couldNotWriteTheSha256File(it.message)) }
        }
        val secs = (System.currentTimeMillis() - started) / 1000
        onLine(L.local.chrootManager.doneInValueMinValue2S(secs / 60, secs % 60, counting.count / (1 shl 20), read / (1 shl 20), sha))
        r
    }

    /**
     * A clean image for the "Kirino Ubuntu (prebuilt)" source: [ChrootInstaller.prebuiltAsset] plus its .sha256,
     * created in the folder [treeUri] the user picked.
     */
    suspend fun exportCleanImage(context: Context, install: ChrootInstall, treeUri: Uri, totalKbHint: Long?, onLine: (String) -> Unit): ChrootManager.SuResult {
        val resolver = context.contentResolver
        val name = ChrootInstaller.prebuiltAsset()
        val dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, android.provider.DocumentsContract.getTreeDocumentId(treeUri))
        val archive = runCatching { android.provider.DocumentsContract.createDocument(resolver, dir, "application/octet-stream", name) }.getOrNull()
            ?: return ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.cannotCreateNameInThatFolder(name))
        val sha = runCatching { android.provider.DocumentsContract.createDocument(resolver, dir, "application/octet-stream", "$name.sha256") }.getOrNull()
        onLine(L.local.chrootManager.writingNameAndNameSha256Upload(name, ChrootInstaller.PREBUILT_TAG))
        if (!install.os.contains("24.04")) onLine(L.local.chrootManager.thePrebuiltSourceIsNamedFor(install.os))
        val r = backup(context, install, archive, ChrootManager.BackupFormat.XZ, clean = true, totalKbHint = totalKbHint, shaDest = sha, shaName = name, onLine = onLine)
        if (!r.ok) sha?.let { runCatching { android.provider.DocumentsContract.deleteDocument(resolver, it) } }
        return r
    }
}
