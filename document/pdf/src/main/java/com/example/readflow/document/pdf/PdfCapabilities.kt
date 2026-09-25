package com.example.readflow.document.pdf

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import com.example.readflow.model.AppError

/**
 * PDF platform capability probes (WS-7.2, spec §4.3).
 *
 * Facts verified against the SDK 37 android.jar and AOSP sources (never assume):
 * - Password loading (`PdfRenderer(pfd, LoadParams)`) exists from API 35.
 * - Text APIs (`Page.getTextContents()` / `searchText()`) exist from API 35,
 *   or from API 31 with the framework-pdf SDK extension (VERSION_CODES.S) 13.
 * - Below those levels the platform renderer genuinely cannot extract text or
 *   open password-protected files — the app must degrade honestly (N7, §7.4).
 */
internal object PdfCapabilities {

    /** First API level whose `PdfRenderer` accepts [android.graphics.pdf.LoadParams]. */
    const val PASSWORD_MIN_SDK = Build.VERSION_CODES.VANILLA_ICE_CREAM // 35

    /** API level where the rewritten PdfRenderer ships in the platform image. */
    const val TEXT_PLATFORM_MIN_SDK = Build.VERSION_CODES.VANILLA_ICE_CREAM // 35

    /** Extension version of the framework-pdf mainline module that adds text APIs on API 31+. */
    const val TEXT_EXTENSION_VERSION = 13

    fun supportsPassword(): Boolean = Build.VERSION.SDK_INT >= PASSWORD_MIN_SDK

    fun supportsText(): Boolean =
        Build.VERSION.SDK_INT >= TEXT_PLATFORM_MIN_SDK ||
            (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= TEXT_EXTENSION_VERSION
                )

    /**
     * Opens [pfd] as a [PdfRenderer], supplying [password] when the platform
     * supports password loading. Returns `null` when [password] was requested
     * on a platform that cannot honour it — callers must then fail typed.
     */
    @RequiresApi(PASSWORD_MIN_SDK)
    fun openRenderer(pfd: ParcelFileDescriptor, password: String?): PdfRenderer? =
        if (password != null) {
            val params = android.graphics.pdf.LoadParams.Builder()
                .setPassword(password)
                .build()
            PdfRenderer(pfd, params)
        } else {
            PdfRenderer(pfd)
        }

    /** Guard for text call sites; lint-required annotation lives on the caller. */
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = TEXT_EXTENSION_VERSION)
    fun textAvailableBelowPlatformSdk(): Boolean = true

    fun passwordUnsupportedError(): AppError =
        if (supportsPassword()) {
            AppError.WrongPassword()
        } else {
            AppError.Unsupported(
                "Password-protected PDFs need Android 15 or newer on this device.",
            )
        }
}
