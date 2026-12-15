package com.example.readflow.data.files

import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.annotation.AnnotationMediaReference
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectPayloadResult
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.StickerObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * F14.1 / ADR-013: app-private media references owned by authoring groups.
 *
 * New object payloads store a relative reference, never a content URI and
 * never an exporting device's absolute path. References may be nested (for
 * example `book-id/group-id/image.webp`) but are always resolved beneath the
 * app-private annotations directory. This keeps backup/restore portable and
 * prevents a tampered payload from escaping app storage.
 */
@Singleton
class AnnotationMediaFiles @Inject constructor(
    private val fileStore: FileStore,
) {
    /** Resolves one validated relative reference, or null when it is unsafe. */
    fun resolve(mediaRef: String): File? =
        AnnotationMediaPath.resolve(fileStore.annotationsDir, mediaRef)

    /** Converts an owned absolute path back into its portable relative ref. */
    fun relativeRefFor(mediaPath: String): String? =
        AnnotationMediaPath.relativeRef(fileStore.annotationsDir, mediaPath)

    /** Supported object payload media references, normalized and de-duplicated. */
    fun refsFromPayload(objectPayloadJson: String?): Set<String> =
        AnnotationMediaReferences.fromPayload(objectPayloadJson)

    /** Every app-private media reference owned by one annotation row. */
    fun refsFor(annotation: AnnotationEntity): Set<String> = buildSet {
        annotation.mediaPath?.let { path ->
            relativeRefFor(path)?.let(::add)
        }
        addAll(refsFromPayload(annotation.objectPayloadJson))
    }

    /**
     * Deletes one validated media file and any empty directories it leaves.
     * The canonical target must remain beneath the app-private annotations
     * directory; unsafe references are ignored.
     */
    fun deleteOwned(mediaRef: String): Boolean {
        val media = resolve(mediaRef) ?: return false
        val deleted = runCatching { media.isFile && media.delete() }.getOrDefault(false)
        if (deleted) pruneEmptyParents(media.parentFile)
        return deleted
    }

    /** Removes empty owned directories up to (but never including) the media root. */
    private fun pruneEmptyParents(start: File?) {
        val root = runCatching { fileStore.annotationsDir.canonicalFile }.getOrNull() ?: return
        var parent = start
        while (parent != null) {
            val canonicalParent = runCatching { parent.canonicalFile }.getOrNull() ?: return
            if (canonicalParent == root || !canonicalParent.path.startsWith(root.path + File.separatorChar)) return
            if (!canonicalParent.listFiles().isNullOrEmpty()) return
            val next = canonicalParent.parentFile
            runCatching { canonicalParent.delete() }
            parent = next
        }
    }
}

/** Pure extraction of media references from a versioned object payload. */
object AnnotationMediaReferences {
    /**
     * Returns references only when the payload schema is supported. Unknown
     * future versions are never guessed at: preserving their raw payload is
     * safer than deleting or attaching media using an unknown layout.
     */
    fun fromPayload(objectPayloadJson: String?): Set<String> {
        val payload = objectPayloadJson ?: return emptySet()
        val decoded = AnnotationObjectCodec.decode(payload)
        val envelope = (decoded as? AnnotationObjectPayloadResult.Supported)?.envelope
            ?: return emptySet()
        return envelope.objects.mapNotNull { annotationObject ->
            when (annotationObject) {
                is ImageObject -> annotationObject.mediaRef
                is StickerObject -> annotationObject.mediaRef
                else -> null
            }
        }.mapNotNull(AnnotationMediaPath::normalize)
            .toSet()
    }
}

/**
 * Conservative ownership classification for destructive media operations.
 *
 * A supported payload exposes every media reference it owns. A malformed,
 * unsupported, oversized, or missing OBJECT payload does not: its layout may
 * reference any app-private media file. Destructive cleanup must therefore
 * retain potentially owned media until a newer build can interpret the row.
 */
object AnnotationMediaOwnership {
    /** True when this row's media ownership cannot be determined safely. */
    fun hasUnknownOwnership(annotation: AnnotationEntity): Boolean {
        val payload = annotation.objectPayloadJson
        if (payload == null) {
            return annotation.type == AnnotationType.OBJECT.name
        }
        return AnnotationObjectCodec.decode(payload) !is AnnotationObjectPayloadResult.Supported
    }

    /** True when any row's media ownership cannot be determined safely. */
    fun hasUnknownOwnership(annotations: Iterable<AnnotationEntity>): Boolean =
        annotations.any(::hasUnknownOwnership)
}

/** Pure path validation shared by media ownership, backup, and restore. */
object AnnotationMediaPath {
    /** Maximum portable path length; long names are rejected before file I/O. */
    const val MAX_RELATIVE_PATH_LENGTH: Int = AnnotationMediaReference.MAX_LENGTH

    /** Maximum directory depth for one object-media reference. */
    const val MAX_PATH_SEGMENTS: Int = AnnotationMediaReference.MAX_SEGMENTS

    /**
     * Returns the canonical relative form, or null when [value] is absolute,
     * traverses upwards, contains an unsafe segment, or exceeds the limits.
     * The model owns the portable-reference contract so persisted payloads and
     * file ownership cannot drift apart.
     */
    fun normalize(value: String): String? = AnnotationMediaReference.normalize(value)

    /** Resolves [mediaRef] beneath [root], rejecting canonical-path escapes. */
    fun resolve(root: File, mediaRef: String): File? {
        val normalized = normalize(mediaRef) ?: return null
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val target = runCatching { File(canonicalRoot, normalized).canonicalFile }.getOrNull() ?: return null
        if (!target.path.startsWith(canonicalRoot.path + File.separatorChar)) return null
        return target
    }

    /** Returns the portable ref for an absolute path owned by [root]. */
    fun relativeRef(root: File, absolutePath: String): String? {
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val candidate = runCatching { File(absolutePath).canonicalFile }.getOrNull() ?: return null
        if (!candidate.path.startsWith(canonicalRoot.path + File.separatorChar)) return null
        val relative = candidate.path.removePrefix(canonicalRoot.path + File.separatorChar)
            .replace(File.separatorChar, '/')
        return normalize(relative)
    }
}
