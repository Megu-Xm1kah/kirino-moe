package ai.antigem.companion.mascot

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BundledMascotBudgetTest {

    private fun bundledPackDir(): File {
        val candidates = listOf(
            File("src/main/assets/${BundledMascot.ASSET_ROOT}/${BundledMascot.DEFAULT_PACK_ID}"),
            File("app/src/main/assets/${BundledMascot.ASSET_ROOT}/${BundledMascot.DEFAULT_PACK_ID}"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate bundled mascot directory from ${File(".").absolutePath}")
    }

    @Test
    fun bundledGeminiChanPackFitsAssetAndDecodedMemoryBudgets() {
        val dir = bundledPackDir()
        val packResult = MascotPack.load(dir)
        assertTrue(
            "Bundled mascot pack failed validation: $packResult",
            packResult is MascotPackLoadResult.Loaded,
        )
        val pack = (packResult as MascotPackLoadResult.Loaded).pack

        val manifestFile = File(dir, MascotManifest.MANIFEST_FILE)
        val uniqueSheets = pack.sheets.values.distinctBy { it.file.absolutePath }

        var totalAssetBytes = manifestFile.length()
        var totalDecodedBytes = 0L
        for (sheet in uniqueSheets) {
            val fileBytes = sheet.file.length()
            assertTrue(
                "Sheet ${sheet.file.name} ($fileBytes bytes) exceeds MAX_ASSET_BYTES_PER_FILE (${BundledMascot.MAX_ASSET_BYTES_PER_FILE})",
                fileBytes <= BundledMascot.MAX_ASSET_BYTES_PER_FILE,
            )
            totalAssetBytes += fileBytes
            totalDecodedBytes += sheet.width.toLong() * sheet.height.toLong() * MascotSpriteSet.BYTES_PER_PIXEL
        }

        assertTrue(
            "Bundled mascot asset bytes ($totalAssetBytes) exceed MAX_ASSET_BYTES_TOTAL (${BundledMascot.MAX_ASSET_BYTES_TOTAL})",
            totalAssetBytes <= BundledMascot.MAX_ASSET_BYTES_TOTAL,
        )
        assertTrue(
            "Bundled mascot decoded RGBA bytes ($totalDecodedBytes) exceed MAX_DECODED_BYTES (${BundledMascot.MAX_DECODED_BYTES})",
            totalDecodedBytes <= BundledMascot.MAX_DECODED_BYTES,
        )
    }
}
