package com.example.readflow.document.pdf

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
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

    /**
     * API level where `PdfRenderer` itself gains text APIs (getTextContents /
     * searchText). The extension-13 backport lives on the SEPARATE
     * PdfRendererPreV class, not on PdfRenderer — lint caught this exactly;
     * supporting that backport belongs to the WS-1/ADR-001 engine decision.
     */
    const val TEXT_PLATFORM_MIN_SDK = Build.VERSION_CODES.VANILLA_ICE_CREAM // 35

    /** Extension version that WOULD add text APIs via PdfRendererPreV (API 31+). */
    const val TEXT_EXTENSION_VERSION = 13

    fun supportsPassword(): Boolean = Build.VERSION.SDK_INT >= PASSWORD_MIN_SDK

    fun supportsText(): Boolean = Build.VERSION.SDK_INT >= TEXT_PLATFORM_MIN_SDK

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

    fun passwordUnsupportedError(): AppError =
        if (supportsPassword()) {
            AppError.WrongPassword()
        } else {
            AppError.Unsupported(
                "Password-protected PDFs need Android 15 or newer on this device.",
            )
        }
}
