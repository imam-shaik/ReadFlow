package com.example.readflow.document.pdf

import com.example.readflow.model.AppError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-067 (BLOCKER): a `SecurityException` from a renderer constructor used to
 * become `AppError.Io` ("something went wrong while reading this file"), so the
 * password prompt was unreachable. These cases pin the typed mapping, including
 * the deletion of the false "needs Android 15" claim.
 */
class PdfPasswordErrorTest {

    @Test
    fun `no password supplied asks for one`() {
        assertTrue(passwordErrorFor(password = null, passwordCapable = true) is AppError.PasswordRequired)
        assertTrue(passwordErrorFor(password = null, passwordCapable = false) is AppError.PasswordRequired)
    }

    @Test
    fun `wrong password on a capable device is retryable`() {
        val error = passwordErrorFor(password = "hunter2", passwordCapable = true)
        assertTrue(error is AppError.WrongPassword)
    }

    @Test
    fun `password on an incapable device fails unsupported instead of looping`() {
        val error = passwordErrorFor(password = "hunter2", passwordCapable = false)
        assertTrue(error is AppError.Unsupported)
    }

    @Test
    fun `unsupported message no longer claims Android 15 is required`() {
        val message = PdfCapabilities.passwordUnsupportedError().userMessage
        assertFalse(
            "the Android-15 claim was false — extension-13 backport opens passwords",
            message.contains("Android 15"),
        )
        assertTrue(message.isNotBlank())
    }
}
