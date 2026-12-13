package com.backup.mobile.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseTest {
    @Test
    fun onlySavedAndAlreadyBackedUpCountAsBackedUp() {
        val backedUp = Phase.entries.filter { it.isBackedUp }
        assertEquals(listOf(Phase.SAVED, Phase.ALREADY_BACKED_UP), backedUp)
    }

    @Test
    fun uploadAndCheckingAreNeverBackedUp() {
        assertFalse(Phase.UPLOADING.isBackedUp)
        assertFalse(Phase.CHECKING_SAVED_FILE.isBackedUp)
        assertFalse(Phase.COMMITTING.isBackedUp)
    }

    @Test
    fun happyPathEndsAtSaved() {
        var p: Phase? = Phase.QUEUED
        val seen = mutableListOf<Phase>()
        while (p != null) { seen += p; p = p.next() }
        assertEquals(
            listOf(Phase.QUEUED, Phase.UPLOADING, Phase.CHECKING_SAVED_FILE, Phase.COMMITTING, Phase.SAVED),
            seen,
        )
        assertTrue(Phase.SAVED.terminal)
        assertNull(Phase.FAILED.next())
    }
}
