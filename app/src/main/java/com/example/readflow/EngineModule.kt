package com.example.readflow

import android.content.Context
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.pdf.PdfEngineFactory
import com.example.readflow.document.reflow.ReflowEngineFactory
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Format dispatch for the engine abstraction (spec §4.3, N6): features depend only
 * on the DocumentEngineFactory interface from :document:api; this is the only place
 * that knows which engine handles which format.
 */
class FormatAwareEngineFactory(
    private val pdf: PdfEngineFactory,
    private val reflow: ReflowEngineFactory,
) : DocumentEngineFactory {

    override suspend fun open(book: Book, password: String?): Result<DocumentSession> =
        when (book.format) {
            BookFormat.PDF -> pdf.open(book, password)
            BookFormat.EPUB -> reflow.open(book, password)
            BookFormat.DOC,
            BookFormat.DOCX,
            -> Result.failure(AppError.Unsupported())
        }
}

@Module
@InstallIn(SingletonComponent::class)
object EngineModule {
    @Provides
    fun providePdfEngineFactory(): PdfEngineFactory = PdfEngineFactory()

    @Provides
    fun provideReflowEngineFactory(
        @ApplicationContext context: Context,
    ): ReflowEngineFactory = ReflowEngineFactory(context)

    @Provides
    @Singleton
    fun provideEngineFactory(
        pdf: PdfEngineFactory,
        reflow: ReflowEngineFactory,
    ): DocumentEngineFactory = FormatAwareEngineFactory(pdf, reflow)

    @Provides
    @Singleton
    fun provideBookIndexer(
        indexer: DocumentBookIndexer,
    ): com.example.readflow.data.worker.BookIndexer = indexer
}
