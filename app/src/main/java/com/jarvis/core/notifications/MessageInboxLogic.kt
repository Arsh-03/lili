package com.jarvis.core.notifications

import com.jarvis.core.agent.ContactNameMatcher
import com.jarvis.core.security.PackageGuard

/**
 * Pure-Kotlin filtering, VIP matching, and fast offline reply drafting for
 * LiliNotificationListenerService. Strictly enforces PackageGuard and OTP filtering.
 */
object MessageInboxLogic {
    val SUPPORTED_MESSAGING_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.instagram.android",
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.samsung.android.messaging",
        "com.oneplus.mms",
        "com.coloros.mms",
        "com.oplus.mms"
    )

    private val OTP_KEYWORD_REGEX = Regex(
        "\\b(otp|one[- ]time password|verification code|security code|login code|auth code|2fa|cvv|mpin|atm pin|debited|credited|account balance|a/c|txn|transaction alert)\\b",
        RegexOption.IGNORE_CASE
    )
    private val DIGIT_CODE_REGEX = Regex("\\b\\d{4,8}\\b")
    private val CODE_CONTEXT_REGEX = Regex(
        "\\b(code|verify|verification|passcode|password|pin|login|sign[- ]in|bank|upi|card)\\b",
        RegexOption.IGNORE_CASE
    )
    private val SHORT_SENDER_BLOCKLIST = setOf(
        "bank", "sbi", "hdfc", "icici", "axis", "kotak", "pnb", "paytm", "phonepe",
        "gpay", "bhim", "cred", "uidai", "aadhaar", "irctc", "otp"
    )

    fun isSupportedMessagingApp(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val pkg = packageName.trim().lowercase()
        if (PackageGuard.isBlocked(pkg)) return false
        return pkg in SUPPORTED_MESSAGING_PACKAGES
    }

    /**
     * Returns true if this notification must NEVER be stored, drafted, or sent to any LLM.
     */
    fun isSensitiveOrOtp(packageName: String?, sender: String, text: String): Boolean {
        if (PackageGuard.isBlocked(packageName)) return true
        val combined = "$sender $text"
        if (OTP_KEYWORD_REGEX.containsMatchIn(combined)) return true
        if (DIGIT_CODE_REGEX.containsMatchIn(text) && CODE_CONTEXT_REGEX.containsMatchIn(combined)) {
            return true
        }
        val senderLower = sender.trim().lowercase()
        if (SHORT_SENDER_BLOCKLIST.any { token ->
                Regex("\\b$token\\b").containsMatchIn(senderLower)
            } && DIGIT_CODE_REGEX.containsMatchIn(text)
        ) {
            return true
        }
        return false
    }

    fun isVipMatch(sender: String, groupName: String, vipContacts: Collection<String>): Boolean {
        if (vipContacts.isEmpty()) return false
        val candidates = listOf(sender, groupName).map { it.trim() }.filter { it.isNotEmpty() }
        for (vip in vipContacts) {
            val v = vip.trim()
            if (v.isEmpty()) continue
            for (candidate in candidates) {
                if (ContactNameMatcher.score(v, candidate) >= 70) return true
            }
        }
        return false
    }

    fun appLabel(packageName: String): String = when (packageName.lowercase()) {
        "com.whatsapp" -> "WhatsApp"
        "com.whatsapp.w4b" -> "WhatsApp Biz"
        "org.telegram.messenger" -> "Telegram"
        "org.thoughtcrime.securesms" -> "Signal"
        "com.instagram.android" -> "Instagram"
        "com.google.android.apps.messaging", "com.android.mms",
        "com.samsung.android.messaging", "com.oneplus.mms",
        "com.coloros.mms", "com.oplus.mms" -> "SMS"
        else -> packageName.substringAfterLast('.')
    }

    /**
     * Zero-latency offline reply draft used when Gemma 4 E2B isn't resident in RAM.
     */
    fun draftOfflineTemplateReply(sender: String, text: String): String {
        val lower = text.trim().lowercase()
        return when {
            lower.contains("where are you") || lower.contains("kahan") || lower.contains("kidhar") ->
                "I'm on my way, will reach shortly!"
            lower.contains("call") && (lower.contains("?") || lower.contains("me") || lower.contains("kar")) ->
                "Sure, I'll call you back in a few minutes."
            lower.contains("busy") || lower.contains("free") ->
                "A bit tied up right now — I'll get back to you shortly."
            lower.contains("thank") || lower.contains("shukriya") || lower.contains("dhanyawad") ->
                "You're welcome!"
            lower.contains("good morning") || lower == "gm" ->
                "Good morning!"
            lower.contains("good night") || lower == "gn" ->
                "Good night!"
            lower.endsWith("?") ->
                "Got your message — I'll check and reply in a bit."
            lower == "hi" || lower == "hey" || lower == "hello" || lower == "hii" ->
                "Hey! What's up?"
            lower.contains("ok") || lower.contains("okay") || lower.contains("thik") || lower.contains("theek") ->
                "Got it, thanks!"
            else ->
                "Got your message, I'll reply properly shortly."
        }
    }
}
