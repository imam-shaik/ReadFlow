package com.example.readflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * RP-191: Auto Backup must carry the Room database + settings (plus the
 * annotation attachments those rows reference) and NEVER the book/converted/
 * thumbnail caches. Both rule files are read from the real merged resources —
 * the same bytes the platform evaluates — and checked for agreement, so a
 * future `<include domain="file" path="."/>` regression fails the build.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRulesTest {

    private data class Rule(val section: String, val tag: String, val domain: String, val path: String)

    private fun parse(res: Int): List<Rule> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parser = context.resources.getXml(res)
        val rules = mutableListOf<Rule>()
        var section = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "cloud-backup", "device-transfer" -> section = parser.name
                    "include", "exclude" -> rules += Rule(
                        section = section,
                        tag = parser.name,
                        domain = parser.getAttributeValue(null, "domain").orEmpty(),
                        path = parser.getAttributeValue(null, "path").orEmpty(),
                    )
                }
                XmlPullParser.END_TAG -> if (parser.name == "cloud-backup" || parser.name == "device-transfer") {
                    section = ""
                }
            }
            event = parser.next()
        }
        parser.close()
        return rules
    }

    private fun expectedIncludes(): Set<Pair<String, String>> = setOf(
        "database" to ".",
        "file" to "datastore",
        "file" to "annotations",
    )

    private fun forbiddenExcludes(): Set<Pair<String, String>> = setOf(
        "file" to "books",
        "file" to "converted",
        "file" to "thumbnails",
    )

    private fun assertRules(name: String, rules: List<Rule>) {
        val includes = rules.filter { it.tag == "include" }.map { it.domain to it.path }.toSet()
        val excludes = rules.filter { it.tag == "exclude" }.map { it.domain to it.path }.toSet()

        // DB + settings + referenced attachments — nothing else is included.
        assertEquals("$name includes", expectedIncludes(), includes)
        // Defence in depth: the bulk/derived directories are named as excludes.
        forbiddenExcludes().forEach { excluded ->
            assertTrue("$name excludes $excluded", excluded in excludes)
        }
        // No wildcard-ish include can ever smuggle files/ back in.
        rules.filter { it.tag == "include" && it.domain == "file" }
            .forEach { rule ->
                assertTrue(
                    "$name must not include file/${rule.path} wholesale",
                    rule.path in setOf("datastore", "annotations"),
                )
            }
        assertTrue(
            "$name must not include the whole app root",
            rules.none { it.tag == "include" && it.domain == "root" },
        )
    }

    @Test
    fun fullBackupContent_includesDatabaseAndSettings_neverBooks() {
        assertRules("backup_rules", parse(R.xml.backup_rules))
    }

    @Test
    fun dataExtractionRules_agreeForCloudBackup_andDeviceTransfer() {
        val rules = parse(R.xml.data_extraction_rules)
        assertRules("data_extraction_rules/cloud-backup", rules.filter { it.section == "cloud-backup" })
        assertRules("data_extraction_rules/device-transfer", rules.filter { it.section == "device-transfer" })
    }

    @Test
    fun manifest_wiresBothRuleFiles() {
        // ApplicationInfo.fullBackupContent / .dataExtractionRules are not in
        // the public SDK 37 stubs, so assert on the manifest the merger reads.
        // (Merge copies these attributes verbatim — proven for intent filters by
        // DeepLinkManifestTest, which resolves against the MERGED manifest.)
        val root = generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) {
            it.parentFile
        }.firstOrNull { File(it, "settings.gradle.kts").exists() }
        val manifest = File(root, "app/src/main/AndroidManifest.xml")
        assertTrue("manifest source not found at $manifest", manifest.isFile)

        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifest)
        val application = doc.getElementsByTagName("application").item(0)
        val androidNs = "http://schemas.android.com/apk/res/android"

        assertEquals("true", application.attributes.getNamedItemNS(androidNs, "allowBackup").nodeValue)
        assertEquals(
            "@xml/backup_rules",
            application.attributes.getNamedItemNS(androidNs, "fullBackupContent").nodeValue,
        )
        assertEquals(
            "@xml/data_extraction_rules",
            application.attributes.getNamedItemNS(androidNs, "dataExtractionRules").nodeValue,
        )
    }
}
