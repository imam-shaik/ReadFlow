package com.example.readflow.document.pdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.model.AppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-067 (BLOCKER): a `SecurityException` from a renderer constructor used to
 * become `AppError.Io` ("something went wrong while reading this file"), so the
 * password prompt was unreachable. These cases pin the typed mapping, including
 * the deletion of the false "needs Android 15" claim.
 *
 * RP-089: the incapable-device sentence now comes from the engine's resources,
 * so this test reads it the way the factory does instead of hardcoding copy.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PdfPasswordErrorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val unsupportedMessage: String = context.getString(R.string.pdf_password_unsupported)

    @Test
    fun `no password supplied asks for one`() {
        assertTrue(passwordErrorFor(password = null, passwordCapable = true, unsupportedMessage) is AppError.PasswordRequired)
        assertTrue(passwordErrorFor(password = null, passwordCapable = false, unsupportedMessage) is AppError.PasswordRequired)
    }

    @Test
    fun `wrong password on a capable device is retryable`() {
        val error = passwordErrorFor(password = "hunter2", passwordCapable = true, unsupportedMessage)
        assertTrue(error is AppError.WrongPassword)
    }

    @Test
    fun `password on an incapable device fails unsupported instead of looping`() {
        val error = passwordErrorFor(password = "hunter2", passwordCapable = false, unsupportedMessage)
        assertTrue(error is AppError.Unsupported)
        assertEquals("the localized sentence is what the user sees", unsupportedMessage, error.userMessage)
    }

    @Test
    fun `unsupported message no longer claims Android 15 is required`() {
        assertFalse(
            "the Android-15 claim was false - extension-13 backport opens passwords",
            unsupportedMessage.contains("Android 15"),
        )
        assertTrue(unsupportedMessage.isNotBlank())
    }
}
