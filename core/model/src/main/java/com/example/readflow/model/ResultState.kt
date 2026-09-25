package com.example.readflow.model

/**
 * Sealed UI/result state covering all combinations (spec §4.1, imp eng §80).
 * Never scatter isLoading/isError booleans.
 */
sealed interface ResultState<out T> {
    data object Loading : ResultState<Nothing>
    data class Success<T>(val data: T) : ResultState<T>
    data class Empty(val reason: EmptyReason) : ResultState<Nothing>
    data class Error(val error: AppError, val retryable: Boolean) : ResultState<Nothing>
    data class PermissionDenied(val permission: String) : ResultState<Nothing>
    data class Unsupported(val reason: String) : ResultState<Nothing>
}

enum class EmptyReason { NO_BOOKS, NO_RESULTS, NO_ANNOTATIONS, NO_STATS, NO_GOALS }

/** Typed errors — every failure maps to a human message (spec §4.3, §7.7, edgecase §105). */
sealed class AppError(val userMessage: String, cause: Throwable? = null) : Exception(userMessage, cause) {
    class Corrupt(userMessage: String = "This document is damaged and can't be opened.", cause: Throwable? = null) : AppError(userMessage, cause)
    class PasswordRequired : AppError("This PDF is password-protected — enter its password to open it.")
    class WrongPassword : AppError("That password didn't work. Please try again.")
    class Unsupported(userMessage: String = "ReadFlow can't open this format yet.") : AppError(userMessage)
    class Drm : AppError("This book is DRM-protected — ReadFlow can't open protected books.")
    class TooLarge(userMessage: String = "This file is larger than the import limit (1 GB).") : AppError(userMessage)
    class Io(userMessage: String = "Something went wrong while reading this file.", cause: Throwable? = null) : AppError(userMessage, cause)
    class NoSpace(userMessage: String = "Not enough storage space to import this book.") : AppError(userMessage)
    class Duplicate : AppError("This book is already in your library.")
    class NotFound : AppError("This item no longer exists.")
    class SaveFailed(userMessage: String = "Couldn't save your change. Please try again.", cause: Throwable? = null) : AppError(userMessage, cause)
}
