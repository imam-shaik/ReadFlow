package com.example.readflow.document.pdf

import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import com.example.readflow.model.AppError

/**
 * PDF platform capability probes (WS-7.2, spec §4.3).
 *
 * Facts verified against the SDK 37 android.jar + api-versions.xml (AGENTS
 * rule 3 — never invent APIs):
 * - `PdfRenderer` text APIs (`Page.getTextContents()` / `searchText()`) exist
 *   from API 35; `render` also gained a `RenderParams` overload there.
 * - The SAME surface ships for API 31/33/34 as `PdfRendererPreV` (framework-pdf
 *   module, SDK extension 13) — separate class, separate file descriptor.
 *   `PdfRendererPreV.Page.render` takes a `RenderParams`, never an int.
 * - The extension presence is probed at runtime with
 *   `SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13`, exactly
 *   the pattern the official PDF-viewer docs use; lint's `@RequiresExtension`
 *   honours that call, and every preV call site is additionally annotated.
 * - Password loading (`PdfRenderer(pfd, LoadParams)`) exists from API 35, and
 *   the SAME constructor ships on `PdfRendererPreV` at S extension 13 — so
 *   API 31–34 devices with the extension open passwords too (RP-067).
 */
internal object PdfCapabilities {

    /** First API level whose `PdfRenderer` accepts [android.graphics.pdf.LoadParams]. */
    const val PASSWORD_MIN_SDK = Build.VERSION_CODES.VANILLA_ICE_CREAM // 35

    /** API level where `PdfRenderer` itself gains text APIs. */
    const val TEXT_PLATFORM_MIN_SDK = Build.VERSION_CODES.VANILLA_ICE_CREAM // 35

    /** Extension version that adds text APIs via `PdfRendererPreV` (API 31+). */
    const val TEXT_EXTENSION_VERSION = 13

    /** Extension API level constant (`Build.VERSION_CODES.S`) the extension hangs on. */
    const val EXTENSION_API_LEVEL = Build.VERSION_CODES.S // 31

    /** User-facing text when no renderer on this device accepts a password (RP-067). */
    const val PASSWORD_UNSUPPORTED_MESSAGE =
        "This Android version can't open password-protected PDFs."

    @ChecksSdkIntAtLeast(api = PASSWORD_MIN_SDK)
    fun supportsPassword(): Boolean = Build.VERSION.SDK_INT >= PASSWORD_MIN_SDK

    /** True when SOME platform renderer on this device can extract text. */
    fun supportsText(): Boolean = textOnPlatformRenderer() || textOnPreVRenderer()

    /** True when the platform's text APIs live on the main renderer (API 35+). */
    @ChecksSdkIntAtLeast(api = TEXT_PLATFORM_MIN_SDK)
    fun textOnPlatformRenderer(): Boolean = Build.VERSION.SDK_INT >= TEXT_PLATFORM_MIN_SDK

    /**
     * True when the extension-13 backport renderer is usable. Runtime-probed via
     * `SdkExtensions` — the API 31+ device decides, not a compile-time constant.
     */
    @ChecksSdkIntAtLeast(extension = Build.VERSION_CODES.S, api = TEXT_EXTENSION_VERSION)
    fun textOnPreVRenderer(): Boolean =
        Build.VERSION.SDK_INT >= EXTENSION_API_LEVEL &&
            SdkExtensions.getExtensionVersion(EXTENSION_API_LEVEL) >= TEXT_EXTENSION_VERSION

    /**
     * True when this device can honour a password at all. API 35+ supplies it on
     * the platform renderer; API 31–34 supply it on the extension-13 backport
     * (`PdfRendererPreV(pfd, LoadParams)` is "Added in API level 35 Also in
     * S Extensions 13"). Below that there is no `LoadParams` on any renderer and
     * a protected file genuinely cannot be opened (RP-067).
     */
    fun passwordCapable(): Boolean = supportsPassword() || textOnPreVRenderer()

    /**
     * Opens [pfd] as a [PdfRenderer], supplying [password] when the platform
     * supports password loading. Throws [SecurityException] when the file needs
     * a password or [password] is wrong — callers map that to a typed error.
     */
    @RequiresApi(PASSWORD_MIN_SDK)
    fun openRenderer(pfd: ParcelFileDescriptor, password: String?): PdfRenderer =
        if (password != null) {
            val params = android.graphics.pdf.LoadParams.Builder()
                .setPassword(password)
                .build()
            PdfRenderer(pfd, params)
        } else {
            PdfRenderer(pfd)
        }

    /**
     * RP-067: honest typed failure for the only genuinely incapable case — a
     * device with neither API 35 nor the extension-13 backport. The previous
     * message claimed "Android 15 or newer", which was false: every API 31+
     * device with S extension 13 opens passwords through [PdfRendererPreV].
     */
    fun passwordUnsupportedError(): AppError = AppError.Unsupported(PASSWORD_UNSUPPORTED_MESSAGE)

    /**
     * Adapter over one open page of either renderer for the text APIs. Method
     * names are identical between `PdfRenderer.Page` and `PdfRendererPreV.Page`
     * but the types are unrelated, hence this wrapper. The engine needs no
     * direct platform page type anywhere else.
     */
    interface TextPage {
        val width: Int
        val height: Int

        /** Text blocks with per-line bounds (may disagree with '\n' counts). */
        val textContents: List<PdfTextContent>
        fun searchText(query: String): List<PdfMatchBounds>

        /** In-document goto links (real outline fallback, API 35+ only). */
        fun gotoLinks(): List<PdfGotoLink>
        fun close()
    }

    /** Minimal mirrored shapes so the engine never imports platform content types. */
    data class PdfTextContent(val text: String, val bounds: List<android.graphics.RectF>)
    data class PdfMatchBounds(val bounds: List<android.graphics.RectF>, val textStartIndex: Int)
    data class PdfGotoLink(val bounds: List<android.graphics.RectF>, val pageNumber: Int)

    /** Adapter over the main renderer's page (API 35+ device). */
    @RequiresApi(TEXT_PLATFORM_MIN_SDK)
    fun platformPage(page: PdfRenderer.Page): TextPage = object : TextPage {
        override val width: Int = page.width
        override val height: Int = page.height
        override val textContents: List<PdfTextContent> =
            page.textContents.map { PdfTextContent(it.text, it.bounds) }
        override fun searchText(query: String): List<PdfMatchBounds> =
            page.searchText(query).map { PdfMatchBounds(it.bounds, it.textStartIndex) }
        override fun gotoLinks(): List<PdfGotoLink> = page.gotoLinks.map { link ->
            PdfGotoLink(link.bounds, link.destination.pageNumber)
        }
        override fun close() = page.close()
    }

    /** Adapter over the extension-13 backport's page (API 31–34 device). */
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = TEXT_EXTENSION_VERSION)
    fun preVPage(page: PdfRendererPreV.Page): TextPage = object : TextPage {
        override val width: Int = page.width
        override val height: Int = page.height
        override val textContents: List<PdfTextContent> =
            page.textContents.map { PdfTextContent(it.text, it.bounds) }
        override fun searchText(query: String): List<PdfMatchBounds> =
            page.searchText(query).map { PdfMatchBounds(it.bounds, it.textStartIndex) }

        // The engine's runtime guard is the SdkExtensions probe; goto links are
        // a genuine API-35 addition even on the backport, so this adapter keeps
        // them empty — the raw-bytes outline scan covers TOC below API 35.
        override fun gotoLinks(): List<PdfGotoLink> = emptyList()
        override fun close() = page.close()
    }

    /** A page wrapper for render-only devices/paths (no text APIs available). */
    fun dimsOnlyPage(width: Int, height: Int): TextPage = object : TextPage {
        override val width: Int = width
        override val height: Int = height
        override val textContents: List<PdfTextContent> = emptyList()
        override fun searchText(query: String): List<PdfMatchBounds> = emptyList()
        override fun gotoLinks(): List<PdfGotoLink> = emptyList()
        override fun close() = Unit
    }
}
