package com.jarvis.core.security

/**
 * Hardcoded denylist for banking, UPI/payments, password managers, and test sensitive apps.
 * JarvisAccessibilityService MUST check this before reading any nodes or injecting gestures.
 */
object PackageGuard {
    private val blockedExactPackages = setOf(
        // UPI & Payment apps
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",                        // PhonePe
        "net.one97.paytm",                        // Paytm
        "in.org.npci.upiapp",                     // BHIM
        "in.amazon.mShop.android.shopping",       // Amazon Pay (checkout/UPI safety)
        "com.cred.club",                          // CRED

        // Password managers
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "keepass2android.keepass2android",
        "com.lastpass.lpandroid",
        "com.dashlane",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",

        // Verification test target (used in Safety Gate test)
        "com.jarvis.core.test.sensitive"
    )

    private val blockedPrefixes = listOf(
        "com.sbi.",
        "com.hdfcbank.",
        "com.icicibank.",
        "com.axis.",
        "com.kotak.",
        "com.pnb.",
        "com.bob.",
        "com.chase.",
        "com.bankofamerica.",
        "com.wellsfargo.",
        "com.citi.",
        "com.revolut.",
        "com.paypal."
    )

    fun isBlocked(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val normalized = packageName.trim().lowercase()
        if (normalized in blockedExactPackages) return true
        return blockedPrefixes.any { normalized.startsWith(it) }
    }

    fun blockedReason(packageName: String?): String? {
        if (!isBlocked(packageName)) return null
        return "Blocked by PackageGuard sensitive-app denylist: $packageName"
    }
}
