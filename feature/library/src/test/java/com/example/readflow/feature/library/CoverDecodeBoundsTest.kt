package com.example.readflow.feature.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-179: list covers must decode bounded — Coil resolves the decode size
 * from the composable's constraints, so a height modifier that only sets a
 * MIN leaves maxHeight unbounded and a full-resolution bitmap can be
 * decoded for a 48 dp thumbnail. Asserted against the source (the same
 * source-contract style as the RP-177 preview tests): JVM tests cannot
 * observe Coil's internal decode size.
 */
class CoverDecodeBoundsTest {

    @Test
    fun coverThumb_listPath_usesBoundedSize() {
        val text = source("src/main/java/com/example/readflow/feature/library/LibraryScreen.kt")
        assertFalse(
            "list cover must not use heightIn(min=…) — unbounded max lets Coil " +
                "decode at source size (RP-179)",
            text.contains("heightIn(min = listHeight)"),
        )
        assertTrue(
            "list cover must use an explicit bounded Modifier.size(listWidth, listHeight)",
            text.contains("Modifier.size(listWidth, listHeight)"),
        )
    }

    @Test
    fun coverImage_detailCaller_isExplicitlySized() {
        val text = source("src/main/java/com/example/readflow/feature/library/BookDetailScreen.kt")
        assertTrue(
            "detail CoverImage caller must pass bounded width (RP-179)",
            text.contains(".width(DETAIL_COVER_WIDTH_DP.dp)"),
        )
        assertTrue(
            "detail CoverImage caller must pass bounded height (RP-179)",
            text.contains(".height(DETAIL_COVER_HEIGHT_DP.dp)"),
        )
    }

    private fun source(modulePath: String): String {
        val userDir = System.getProperty("user.dir") ?: "."
        val repoAnchored = "feature/library/$modulePath"
        var dir: File? = File(userDir).canonicalFile
        while (dir != null) {
            val repo = File(dir, repoAnchored)
            if (repo.isFile) return repo.readText()
            if (dir.name == "library") {
                val local = File(dir, modulePath)
                if (local.isFile) return local.readText()
            }
            dir = dir.parentFile
        }
        throw AssertionError(
            "$modulePath not found above $userDir — the RP-179 decode-bounds " +
                "contract needs the module sources on disk",
        )
    }
}
