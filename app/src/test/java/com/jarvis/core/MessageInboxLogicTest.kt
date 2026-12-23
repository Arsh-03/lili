package com.jarvis.core

import com.jarvis.core.notifications.MessageInboxLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageInboxLogicTest {
    @Test
    fun supportsMessagingAppsAndBlocksSensitiveOrOtpMessages() {
        assertTrue(MessageInboxLogic.isSupportedMessagingApp("com.whatsapp"))
        assertTrue(MessageInboxLogic.isSupportedMessagingApp("com.whatsapp.w4b"))
        assertTrue(MessageInboxLogic.isSupportedMessagingApp("org.telegram.messenger"))
        assertTrue(MessageInboxLogic.isSupportedMessagingApp("org.thoughtcrime.securesms"))
        assertTrue(MessageInboxLogic.isSupportedMessagingApp("com.instagram.android"))
        assertTrue(MessageInboxLogic.isSupportedMessagingApp("com.google.android.apps.messaging"))

        assertFalse(MessageInboxLogic.isSupportedMessagingApp("com.phonepe.app"))
        assertFalse(MessageInboxLogic.isSupportedMessagingApp("com.google.android.apps.nbu.paisa.user"))

        // PackageGuard + OTP / banking alerts strictly skipped.
        assertTrue(MessageInboxLogic.isSensitiveOrOtp("com.phonepe.app", "PhonePe", "Payment received"))
        assertTrue(MessageInboxLogic.isSensitiveOrOtp("com.whatsapp", "Bank", "Your OTP is 482910"))
        assertTrue(MessageInboxLogic.isSensitiveOrOtp("com.google.android.apps.messaging", "VK-HDFCBK", "Rs 500 debited from a/c"))
        assertTrue(MessageInboxLogic.isSensitiveOrOtp("com.google.android.apps.messaging", "Verify", "Your login code is 9941"))
        assertFalse(MessageInboxLogic.isSensitiveOrOtp("com.whatsapp", "Mumma", "Where are you?"))
    }

    @Test
    fun matchesVipsPhoneticallyAndGeneratesOfflineTemplates() {
        val vips = listOf("Mumma", "Mars Koli")
        assertTrue(MessageInboxLogic.isVipMatch("Momma", "", vips))
        assertTrue(MessageInboxLogic.isVipMatch("Unknown", "Mars Coli", vips))
        assertFalse(MessageInboxLogic.isVipMatch("Random Shop", "Promo", vips))

        assertEquals(
            "I'm on my way, will reach shortly!",
            MessageInboxLogic.draftOfflineTemplateReply("Mumma", "Where are you?")
        )
        assertTrue(
            MessageInboxLogic.draftOfflineTemplateReply("Rahul", "Hey").contains("Hey")
        )
    }
}
