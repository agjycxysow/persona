package persona.core.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldAgentMessageContractTest {
    @Test fun decodesLogicalUndeliveredFieldsFromPr17436() {
        val raw = """
            {
              "machine_id": "m1",
              "session_id": "s1",
              "assistant": true,
              "undelivered": [
                {
                  "id": "msg-await",
                  "text": "First prompt",
                  "images": 1,
                  "at": "2026-11-28T10:00:00Z",
                  "state": "waiting",
                  "error": "Sent; waiting for receipt",
                  "reason": "awaiting_receipt",
                  "since": "2026-11-28T10:00:01Z",
                  "deadline": "2026-11-28T10:02:31Z",
                  "behind": 2
                },
                {
                  "id": "msg-behind",
                  "text": "Second prompt",
                  "at": "2026-11-28T10:00:05Z",
                  "state": "waiting",
                  "error": "Waits behind unconfirmed",
                  "reason": "behind_unconfirmed",
                  "since": "2026-11-28T10:00:05Z",
                  "ahead": 1,
                  "blocked_by": "msg-await"
                },
                {
                  "id": "msg-expired",
                  "text": "Timed out prompt",
                  "at": "2026-11-28T09:55:00Z",
                  "state": "failed",
                  "error": "No confirmation came in time",
                  "reason": "receipt_expired",
                  "since": "2026-11-28T09:57:30Z"
                }
              ]
            }
        """.trimIndent()
        val session = JsonCodec.decodeFromString<Session>(raw)
        val rows = session.undelivered!!
        assertEquals(3, rows.size)

        val awaiting = rows[0]
        assertEquals("msg-await", awaiting.id)
        assertEquals(UndeliveredReason.AWAITING_RECEIPT, awaiting.reason)
        assertEquals("2026-11-28T10:00:01Z", awaiting.since)
        assertEquals("2026-11-28T10:02:31Z", awaiting.deadline)
        assertEquals(0, awaiting.ahead)
        assertEquals(2, awaiting.behind)
        assertNull(awaiting.blockedBy)
        assertTrue(awaiting.hasDeliveryReason)
        assertTrue(awaiting.isAwaitingReceipt)
        assertFalse(awaiting.isReceiptExpired)
        assertFalse(awaiting.canDelete)
        assertFalse(awaiting.canRetry)

        val behind = rows[1]
        assertEquals(UndeliveredReason.BEHIND_UNCONFIRMED, behind.reason)
        assertEquals(1, behind.ahead)
        assertEquals("msg-await", behind.blockedBy)
        assertFalse(behind.canDelete)
        assertFalse(behind.canRetry)

        val expired = rows[2]
        assertEquals(UndeliveredReason.RECEIPT_EXPIRED, expired.reason)
        assertTrue(expired.gaveUp)
        assertTrue(expired.isReceiptExpired)
        assertTrue(expired.canDelete)
        assertTrue(expired.canRetry)
    }

    @Test fun legacyKeptAndHeldMessagesRetainExistingDefaults() {
        val kept = JsonCodec.decodeFromString<UndeliveredMessage>(
            """{"id":"k1","text":"hi","at":"2026-11-28T10:00:00Z","state":"waiting","error":"offline"}""",
        )
        assertNull(kept.reason)
        assertFalse(kept.hasDeliveryReason)
        assertTrue(kept.canDelete)
        assertFalse(kept.canRetry)

        val deleteOnly = JsonCodec.decodeFromString<UndeliveredMessage>(
            """{"id":"k2","text":"hi","at":"2026-11-28T10:00:00Z","state":"failed","delete_only":true}""",
        )
        assertTrue(deleteOnly.canDelete)
        assertFalse(deleteOnly.canRetry)
    }

    @Test fun mergeUndeliveredMessagesDeduplicatesCaseInsensitivelyAndSkipsBlankIds() {
        val existing = UndeliveredMessage("Msg-1", "first", state = "waiting", reason = UndeliveredReason.QUEUED)
        val duplicateCase = UndeliveredMessage("msg-1", "first-dup", state = "waiting", reason = UndeliveredReason.QUEUED)
        val second = UndeliveredMessage("msg-2", "second", images = 1, state = "waiting", reason = UndeliveredReason.QUEUED)
        val blank = UndeliveredMessage("   ", "ignored", state = "waiting")

        val merged = mergeUndeliveredMessages(listOf(existing), listOf(duplicateCase, blank, second))
        assertEquals(listOf(existing, second), merged)

        assertNull(mergeUndeliveredMessages(null, listOf(blank)))
        assertNull(mergeUndeliveredMessages(emptyList(), emptyList()))
        assertEquals(listOf(second), mergeUndeliveredMessages(null, listOf(second, second.copy(id = "MSG-2"))))
    }
}
