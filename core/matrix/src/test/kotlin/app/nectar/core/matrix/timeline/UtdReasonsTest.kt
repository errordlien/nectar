package app.nectar.core.matrix.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.matrix_sdk_crypto.UtdCause

class UtdReasonsTest {
    @Test
    fun everyCauseHasAnExplanation() {
        UtdCause.entries.forEach { assertTrue(it.name, utdReason(it).explanation.isNotBlank()) }
    }

    @Test
    fun unverifiedHistoryOffersVerification() {
        assertTrue(utdReason(UtdCause.HISTORICAL_MESSAGE_AND_DEVICE_IS_UNVERIFIED).fixedByVerifying)
        assertTrue(utdReason(UtdCause.WITHHELD_FOR_UNVERIFIED_OR_INSECURE_DEVICE).fixedByVerifying)
    }

    @Test
    fun sentBeforeJoiningCantBeFixedByVerifying() {
        assertEquals(UtdReason.SentBeforeJoined, utdReason(UtdCause.SENT_BEFORE_WE_JOINED))
        assertFalse(UtdReason.SentBeforeJoined.fixedByVerifying)
    }
}
