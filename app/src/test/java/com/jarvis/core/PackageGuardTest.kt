package com.jarvis.core

import com.jarvis.core.security.PackageGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageGuardTest {
    @Test
    fun blocksSensitiveApps() {
        assertTrue(PackageGuard.isBlocked("com.google.android.apps.nbu.paisa.user"))
        assertTrue(PackageGuard.isBlocked("com.phonepe.app"))
        assertTrue(PackageGuard.isBlocked("net.one97.paytm"))
        assertTrue(PackageGuard.isBlocked("com.x8bit.bitwarden"))
        assertTrue(PackageGuard.isBlocked("com.hdfcbank.mobilebanking"))
        assertTrue(PackageGuard.isBlocked("com.jarvis.core.test.sensitive"))
    }

    @Test
    fun allowsRegularApps() {
        assertFalse(PackageGuard.isBlocked("com.android.settings"))
        assertFalse(PackageGuard.isBlocked("com.android.calculator2"))
        assertFalse(PackageGuard.isBlocked(null))
        assertFalse(PackageGuard.isBlocked(""))
    }
}
