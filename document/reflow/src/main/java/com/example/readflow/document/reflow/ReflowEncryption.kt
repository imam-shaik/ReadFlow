package com.example.readflow.document.reflow

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * RP-083 (N10 / spec §…): does this EPUB protect *readable* content?
 *
 * EPUB stores every encrypted resource as an `EncryptedData` entry in
 * `META-INF/encryption.xml`. That same file is also how a perfectly readable
 * book declares **font obfuscation** (EPUB 3 §3.1), so the mere presence of the
 * manifest proves nothing — refusing on it would lock users out of ordinary
 * books. The distinguishing fact is what the `CipherReference` points at: font
 * obfuscation only ever targets fonts, DRM targets chapters, the package
 * document and images.
 *
 * Both functions are deliberately conservative in opposite directions:
 * [declaresContentEncryption] only says "protected" for a path it recognises as
 * a readable resource, and the file probe only ever reads a bounded slice of the
 * manifest, so a hostile archive cannot turn the check into the crash it is
 * meant to prevent.
 */
internal fun declaresContentEncryption(encryptionXml: String): Boolean {
    val parser = newEncryptionParser(encryptionXml) ?: return false
    return runCatching {
        var protectedContent = false
        while (!protectedContent) {
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG ->
                    if (parser.elementName == CIPHER_REFERENCE) {
                        val uri = parser.uriAttribute().orEmpty()
                        if (uri.isNotEmpty() && isReadableResource(uri)) protectedContent = true
                    }
                else -> Unit
            }
        }
        protectedContent
    }.getOrDefault(false)
}

/**
 * File probe used by the engine: reads `META-INF/encryption.xml` out of [file]
 * under a hard byte cap and defers to [declaresContentEncryption]. Anything that
 * goes wrong (not a zip, no manifest, unparseable manifest) reports `false` and
 * leaves the open to fail the way it always did.
 *
 * An oversized manifest reports `true`: only DRM ever grows one past the cap,
 * and refusing it is the graceful answer N10 asks for.
 */
internal fun epubProtectsContent(file: File): Boolean = runCatching {
    ZipFile(file).use { zip ->
        val entry = zip.getEntry(ENCRYPTION_PATH) ?: return@use false
        val buffer = ByteArrayOutputStream()
        zip.getInputStream(entry).use { stream ->
            val chunk = ByteArray(COPY_CHUNK_BYTES)
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) break
                if (buffer.size() + read > MAX_ENCRYPTION_BYTES) return@use true
                buffer.write(chunk, 0, read)
            }
        }
        declaresContentEncryption(buffer.toString(Charsets.UTF_8.name()))
    }
}.getOrDefault(false)

/** §7.3 XXE hardening: never process DTDs or external entities. */
private fun newEncryptionParser(encryptionXml: String): XmlPullParser? = runCatching {
    XmlPullParserFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    }.newPullParser().also { it.setInput(encryptionXml.reader()) }
}.getOrNull()

/** Local name, so a `xenc:` prefix is not mistaken for an unknown element. */
private val XmlPullParser.elementName: String
    get() = name.orEmpty().substringAfterLast(':')

private fun XmlPullParser.uriAttribute(): String? {
    for (index in 0 until attributeCount) {
        if (getAttributeName(index)?.substringAfterLast(':') == URI_ATTRIBUTE) {
            return getAttributeValue(index)
        }
    }
    return null
}

/**
 * `true` only for a path ReadFlow would actually render. A path with no
 * extension is not recognised and therefore not refused — a false "protected"
 * costs a readable book, a false "readable" costs one clearer error message.
 */
private fun isReadableResource(uri: String): Boolean {
    val extension = uri.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    return extension.isNotEmpty() && extension !in FONT_EXTENSIONS
}

private const val ENCRYPTION_PATH = "META-INF/encryption.xml"
private const val CIPHER_REFERENCE = "CipherReference"
private const val URI_ATTRIBUTE = "URI"
private const val COPY_CHUNK_BYTES = 8 * 1024
private const val MAX_ENCRYPTION_BYTES = 1024 * 1024
private val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc", "woff", "woff2")
