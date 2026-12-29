package com.jarvis.core.notifications

import com.jarvis.core.agent.ContactNameMatcher
import com.jarvis.core.security.PackageGuard
import kotlin.math.abs

/**
 * Pure-Kotlin filtering, VIP matching, and context-aware offline reply drafting
 * (English + Hinglish) for LiliNotificationListenerService.
 * Strictly enforces PackageGuard and OTP filtering.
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

    private val GENERIC_SUGGESTION_SETS = listOf(
        listOf(
            "Got it, I'll check and get back to you soon!",
            "Seen! Little tied up right now, will reply properly in a bit.",
            "Okay, let me get back to you on this."
        ),
        listOf(
            "Hey, saw your message — I'll respond properly shortly.",
            "Thoda busy hoon abhi, thodi der mein reply karta hoon.",
            "Noted! Will update you soon."
        ),
        listOf(
            "Thanks for letting me know, I'll follow up soon.",
            "Just saw this — give me a few minutes.",
            "Haan, dekha maine — thodi der mein baat karte hain."
        )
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
     * Returns 2-3 context-aware English/Hinglish reply suggestions without needing Gemma loaded.
     */
    fun draftOfflineSuggestions(sender: String, text: String): List<String> {
        val clean = text.trim()
        val lower = clean.lowercase()
        val words = lower.split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

        fun hasAny(vararg terms: String): Boolean = terms.any { term ->
            if (term.contains(' ')) lower.contains(term) else term in words || (term.length >= 4 && lower.contains(term))
        }

        return when {
            hasAny("where are you", "where r u", "kahan", "kidhar", "location", "where you") -> listOf(
                "I'm on my way, will reach shortly!",
                "Just left — reaching in about 10–15 mins.",
                "Ghar pe hi hoon abhi, thodi der mein nikalta hoon."
            )

            hasAny("reached", "reach", "pahunch", "pohoch", "arrived", "safe") -> listOf(
                "Yes, reached safely!",
                "Almost there, just a few minutes away.",
                "Haan, pahunch gaya!"
            )

            hasAny("kab", "what time", "when", "kitni der", "kitne baje", "baje", "how long") -> listOf(
                "Give me around 15–20 minutes, I'll update you.",
                "I'll be ready shortly — let me confirm the exact time in a bit.",
                "Thodi der mein batata hoon exact time."
            )

            hasAny("khana", "food", "eat", "lunch", "dinner", "breakfast", "chai", "coffee", "kha liya", "bhookh") -> listOf(
                "Not yet, going to eat shortly!",
                "Yes, had it already. What about you?",
                "Haan kha liya, tumne khaya?"
            )

            hasAny("call", "ring", "baat", "phone") -> listOf(
                "Sure, I'll call you back in a few minutes.",
                "Give me 10 mins, free hoke call karta hoon.",
                "Can't pick up right now — please text if urgent!"
            )

            hasAny("meet", "milna", "milte", "catch up") -> listOf(
                "Sounds good! When and where should we meet?",
                "Let me check my schedule and confirm shortly.",
                "Haan milte hain — time batao!"
            )

            hasAny("send", "bhej", "photo", "pic", "video", "pdf", "notes", "file", "link", "doc", "share") -> listOf(
                "Sure, sending it in a few minutes!",
                "Got it — I'll check and share it with you shortly.",
                "Haan, abhi thodi der mein bhejta hoon."
            )

            hasAny("tomorrow", "kal", "today", "aaj", "tonight", "weekend", "party", "game", "khel", "movie", "plan") -> listOf(
                "Sounds fun! I'll confirm in a bit.",
                "I'm in — what's the timing?",
                "Let me check and get back to you soon!"
            )

            hasAny("sorry", "maaf", "late", "delay") -> listOf(
                "No worries at all!",
                "It's totally fine, take your time.",
                "Koi baat nahi, relax!"
            )

            hasAny("sick", "fever", "tabiyat", "unwell", "headache", "tired", "thak") -> listOf(
                "Take care! Get some proper rest.",
                "Oh no, hope you feel better soon. Let me know if you need anything.",
                "Dhyan rakho apna, rest karo!"
            )

            hasAny("urgent", "emergency", "help", "madad", "paise", "pay") -> listOf(
                "Saw this — I'll check right away and call you.",
                "Give me 2 minutes, looking into it now.",
                "Tell me what happened, I'll help right away."
            )

            hasAny("thank", "shukriya", "dhanyawad", "thx", "ty") -> listOf(
                "You're welcome!",
                "Anytime! Happy to help.",
                "Koi baat nahi!"
            )

            hasAny("good morning", "morning") || lower == "gm" -> listOf(
                "Good morning! Have a great day ahead.",
                "Good morning!",
                "Morning! How's your day looking?"
            )

            hasAny("good night", "night") || lower == "gn" -> listOf(
                "Good night, sleep well!",
                "Good night!",
                "Good night, talk tomorrow!"
            )

            hasAny("how are you", "kaise ho", "kya haal", "kaisa hai") -> listOf(
                "All good here! How about you?",
                "Doing great, thanks for asking. What's up?",
                "Sab badhiya, tum batao!"
            )

            lower == "hi" || lower == "hey" || lower == "hello" || lower == "hii" || lower == "yo" || lower == "namaste" -> listOf(
                "Hey! What's up?",
                "Hi! All good?",
                "Hey, tell me!"
            )

            hasAny("busy", "free") -> listOf(
                "A bit tied up right now — I'll get back to you shortly.",
                "I'll be free in about 20–30 minutes.",
                "Thoda busy hoon abhi, baad mein text karta hoon."
            )

            hasAny("ok", "okay", "thik", "theek", "done", "haan", "yes", "cool", "nice", "alright", "sure") && clean.length <= 28 -> listOf(
                "Got it, thanks!",
                "Sounds good!",
                "Great, keep me posted."
            )

            clean.endsWith("?") || hasAny("kya", "kyu", "kyun", "kaise") -> listOf(
                "Got your question — I'll check and reply in a bit.",
                "Let me confirm and get back to you shortly.",
                "Dekh ke batata hoon thodi der mein!"
            )

            else -> {
                val idx = abs((sender + ":" + clean).hashCode()) % GENERIC_SUGGESTION_SETS.size
                GENERIC_SUGGESTION_SETS[idx]
            }
        }
    }

    /**
     * Zero-latency offline reply draft used when Gemma 4 E2B isn't resident in RAM.
     */
    fun draftOfflineTemplateReply(sender: String, text: String): String {
        return draftOfflineSuggestions(sender, text).first()
    }
}
