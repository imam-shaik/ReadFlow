package com.example.readflow.data.worker

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.model.NormRect
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.ObjectTransform
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F14.1 / ADR-013: annotation purge owns nested media safely. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationPurgeWorkerTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var repository: AnnotationRepository
    private lateinit var fileStore: FileStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fileStore = FileStore(context)
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AnnotationRepository(db.annotationDao())
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @After
    fun tearDown() {
        db.close()
        WorkManagerTestInitHelper.closeWorkDatabase()
        fileStore.annotationsDir.deleteRecursively()
    }

    @Test
    fun `expired object annotation is purged and nested media deleted`() = runTest {
        val ref = "book-1/group-1/image.webp"
        val media = ownedFile(ref)
        db.annotationDao().insert(
            objectAnnotation(
                id = "expired",
                bookId = "book-1",
                mediaRef = ref,
                deletedAt = expiredTimestamp(),
            ),
        )

        val result = buildWorker().doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertNull("expired annotation row purged", db.annotationDao().getById("expired"))
        assertFalse("owned nested media deleted", media.exists())
    }

    @Test
    fun `media shared with a live annotation survives purge`() = runTest {
        val ref = "shared/group-1/image.webp"
        val media = ownedFile(ref)
        db.annotationDao().insert(
            objectAnnotation(
                id = "expired",
                bookId = "book-1",
                mediaRef = ref,
                deletedAt = expiredTimestamp(),
            ),
        )
        db.annotationDao().insert(
            objectAnnotation(
                id = "live",
                bookId = "book-2",
                mediaRef = ref,
                deletedAt = null,
            ),
        )

        buildWorker().doWork()

        assertNull(db.annotationDao().getById("expired"))
        assertTrue("live owner's media remains", media.exists())
    }

    @Test
    fun `media owned by an unknown future payload survives purge`() = runTest {
        val ref = "shared/group-1/image.webp"
        val media = ownedFile(ref)
        db.annotationDao().insert(
            objectAnnotation(
                id = "expired",
                bookId = "book-1",
                mediaRef = ref,
                deletedAt = expiredTimestamp(),
            ),
        )
        db.annotationDao().insert(
            unsupportedObjectAnnotation(
                id = "future",
                bookId = "book-2",
                mediaRef = ref,
            ),
        )

        buildWorker().doWork()

        assertNull(db.annotationDao().getById("expired"))
        assertTrue(
            "unknown future ownership prevents destructive media cleanup",
            media.exists(),
        )
    }

    @Test
    fun `media path outside app private annotations directory is never deleted`() = runTest {
        val outside = File.createTempFile("readflow-outside-media", ".png").apply {
            writeText("outside")
        }
        db.annotationDao().insert(
            annotation(
                id = "expired",
                bookId = "book-1",
                mediaPath = outside.absolutePath,
                deletedAt = expiredTimestamp(),
            ),
        )

        buildWorker().doWork()

        assertTrue("outside file survives (N3)", outside.exists())
        outside.delete()
    }

    private fun buildWorker(): AnnotationPurgeWorker {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = AnnotationPurgeWorker(
                appContext,
                workerParameters,
                repository,
                fileStore,
            )
        }
        return TestListenableWorkerBuilder.from(context, AnnotationPurgeWorker::class.java)
            .setWorkerFactory(factory)
            .build()
    }

    private fun ownedFile(relativePath: String): File =
        fileStore.annotationsDir.resolve(relativePath).apply {
            parentFile?.mkdirs()
            writeText("media")
        }

    private fun expiredTimestamp(): Long =
        System.currentTimeMillis() - AnnotationPurgeWorker.PURGE_DELAY_MS - EXPIRY_MARGIN_MS

    private fun annotation(
        id: String,
        bookId: String,
        mediaPath: String?,
        deletedAt: Long?,
    ) = AnnotationEntity(
        id = id,
        bookId = bookId,
        type = "IMAGE",
        anchorJson = "{}",
        sortKey = 1.0,
        quote = null,
        noteText = null,
        color = null,
        mediaPath = mediaPath,
        label = null,
        createdAt = 1L,
        updatedAt = 1L,
        deletedAt = deletedAt,
    )

    private fun objectAnnotation(
        id: String,
        bookId: String,
        mediaRef: String,
        deletedAt: Long?,
    ): AnnotationEntity {
        val payload = AnnotationObjectCodec.encode(
            AnnotationObjectEnvelope(
                objects = listOf(
                    ImageObject(
                        id = "image",
                        transform = ObjectTransform.IDENTITY,
                        zIndex = 0,
                        bounds = NormRect(0f, 0f, 0.2f, 0.2f),
                        mediaRef = mediaRef,
                        opacity = 1f,
                    ),
                ),
            ),
        )
        return annotation(id, bookId, mediaPath = null, deletedAt = deletedAt).copy(
            type = "OBJECT",
            objectPayloadJson = payload,
        )
    }

    private fun unsupportedObjectAnnotation(
        id: String,
        bookId: String,
        mediaRef: String,
    ): AnnotationEntity = annotation(
        id = id,
        bookId = bookId,
        mediaPath = null,
        deletedAt = null,
    ).copy(
        type = "OBJECT",
        objectPayloadJson = """{"schemaVersion":99,"objects":[{"mediaRef":"$mediaRef"}]}""",
    )

    private companion object {
        /** Keeps a purge fixture safely older than the worker cutoff. */
        const val EXPIRY_MARGIN_MS = 1_000L
    }
}
