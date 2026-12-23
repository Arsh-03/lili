package com.jarvis.core.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class CommitmentDetectorTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    // Fixed Wednesday, 2026-12-23 10:00 IST
    private val fixedClock = Clock.fixed(
        ZonedDateTime.of(2026, 12, 23, 10, 0, 0, 0, zone).toInstant(),
        zone
    )

    @Test
    fun ignoresShortUtterancesAndNonCommitments() {
        assertNull(CommitmentDetector.detect("call him", fixedClock))
        assertNull(CommitmentDetector.detect("hi okay thanks bro", fixedClock))
        assertNull(CommitmentDetector.detect("the weather is really nice today", fixedClock))
    }

    @Test
    fun parsesEnglishTomorrowWithTimeDeterministically() {
        val hit = CommitmentDetector.detect("I will send the report tomorrow at 5:30 pm", fixedClock)
        assertNotNull(hit)
        assertTrue(hit!!.hasExplicitDateOrTime)
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(hit.dueEpochMs!!), zone)
        assertEquals(24, zdt.dayOfMonth)
        assertEquals(17, zdt.hour)
        assertEquals(30, zdt.minute)
    }

    @Test
    fun parsesHinglishKalAndBaje() {
        val hit = CommitmentDetector.detect("yaar kal shaam 6 baje milte hai", fixedClock)
        assertNotNull(hit)
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(hit!!.dueEpochMs!!), zone)
        assertEquals(24, zdt.dayOfMonth)
        assertEquals(18, zdt.hour)
        assertEquals(0, zdt.minute)
    }

    @Test
    fun parsesParsoAndWeekday() {
        val parso = CommitmentDetector.parseRelativeDateTime("parso subah 9 baje", fixedClock)
        val zdtParso = ZonedDateTime.ofInstant(Instant.ofEpochMilli(parso.first!!), zone)
        assertEquals(25, zdtParso.dayOfMonth)
        assertEquals(9, zdtParso.hour)

        val monday = CommitmentDetector.parseRelativeDateTime("meeting on monday at 11:00", fixedClock)
        val zdtMon = ZonedDateTime.ofInstant(Instant.ofEpochMilli(monday.first!!), zone)
        assertEquals(28, zdtMon.dayOfMonth)
        assertEquals(11, zdtMon.hour)
    }
}
