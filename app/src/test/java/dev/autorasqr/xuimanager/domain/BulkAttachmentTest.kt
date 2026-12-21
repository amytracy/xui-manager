package dev.autorasqr.xuimanager.domain

import dev.autorasqr.xuimanager.domain.model.BulkAttachment
import dev.autorasqr.xuimanager.domain.model.Client
import org.junit.Assert.*
import org.junit.Test

class BulkAttachmentTest {
    private fun client(name: String, vararg ids: Int) =
        Client(name, name != "off", "sub-$name", 0, 0, 0, 0, false, ids.toList(), "")

    private val clients = listOf(client("a", 1, 3), client("b", 3, 5), client("off"))
    private val plan = BulkAttachment(clients, setOf(3, 5))

    @Test fun onlyMissingPairsIncludingDisabled() {
        assertEquals(2, plan.affected)
        assertEquals(3, plan.additions)
        assertEquals(mapOf("a" to setOf(5), "off" to setOf(3, 5)), plan.missing(clients))
        assertTrue(BulkAttachment(clients, emptySet()).missing(clients).isEmpty())
    }

    @Test fun retryAndVerify() {
        val partial = listOf(client("a", 1, 3, 5), clients[1], client("off", 3), client("new"))
        assertEquals(mapOf("off" to setOf(5)), plan.missing(partial))
        assertEquals(listOf("off"), plan.unconfirmed(partial))
        val complete = partial.map { it.copy(inboundIds = it.inboundIds + 5) }
        assertTrue(plan.missing(complete).isEmpty())
        assertTrue(plan.unconfirmed(complete).isEmpty())
    }

    @Test fun replacedOrRemovedClientsAreNotModified() {
        val changed = listOf(clients.first().copy(subId = "different"), clients[1])
        assertTrue(plan.missing(changed).isEmpty())
        assertEquals(listOf("a", "off"), plan.unconfirmed(changed))
    }
}
