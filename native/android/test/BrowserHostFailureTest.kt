package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserHostFailureTest {
    @Test fun finalOverrideAndMissingMemberFailuresRemainDistinguishable() {
        val errors = listOf(
            VerifyError() to "VerifyError",
            IllegalAccessError() to "IllegalAccessError",
            NoSuchMethodError() to "NoSuchMethodError",
            NoSuchFieldError() to "NoSuchFieldError",
            AbstractMethodError() to "AbstractMethodError",
            NoClassDefFoundError() to "NoClassDefFoundError",
            UnsupportedClassVersionError() to "UnsupportedClassVersionError",
            ClassFormatError() to "ClassFormatError",
            ExceptionInInitializerError() to "ExceptionInInitializerError",
            IncompatibleClassChangeError() to "IncompatibleClassChangeError",
            LinkageError() to "LinkageError",
        )
        for ((error, type) in errors) {
            assertEquals("浏览器接口不兼容（$type），请更新 Core 或回退 ZIP",
                browserLinkageFailureMessage(error))
        }
    }

    @Test fun diagnosticsExcludeModuleMessagesAndNestedPayloads() {
        val privateText = "https://private.example/search?q=private-user-text"
        val errors = listOf(
            VerifyError(privateText),
            NoClassDefFoundError(privateText).apply { initCause(IllegalStateException(privateText)) },
            ExceptionInInitializerError(IllegalStateException(privateText)),
            object : LinkageError(privateText) {},
        )
        for (error in errors) {
            val message = browserLinkageFailureMessage(error)
            assertTrue(message.contains("浏览器接口不兼容"))
            assertFalse(message.contains(privateText))
            assertFalse(message.contains("private-user-text"))
        }
    }
}
