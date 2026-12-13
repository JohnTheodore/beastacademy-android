package com.example.beast_academy_apk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrandedContactsTest {
    @Test
    fun lateMoveAfterCleanEndCanTriggerSnapshot() {
        val contacts = StrandedContacts()
        assertFalse(contacts.observe(10.0, 15.0, "touchend", 0))
        assertTrue(contacts.observe(10.0, 16.0, "touchmove", 1))
        assertTrue(contacts.confirm(10.0, 16.0, true))
        assertFalse(contacts.observe(10.0, 17.0, "touchmove", 1))
    }

    @Test
    fun anotherFailureInSameDocumentCanTriggerSnapshotAfterARecovery() {
        val contacts = StrandedContacts()
        assertTrue(contacts.observe(10.0, 15.0, "touchend", 2))
        assertTrue(contacts.confirm(10.0, 15.0, true))
        assertFalse(contacts.confirm(10.0, 16.0, true))
        assertFalse(contacts.observe(10.0, 17.0, "touchcancel", 0))
        assertFalse(contacts.confirm(10.0, 16.0, true))
        assertTrue(contacts.observe(10.0, 18.0, "touchend", 1))
        assertTrue(contacts.confirm(10.0, 18.0, true))
    }
}
