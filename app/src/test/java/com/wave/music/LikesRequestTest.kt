package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The collection request, as transitions.
 *
 * Every defect this had was the same one: an answer arriving after the question was withdrawn. The
 * read is a network suspension, so "did this survive" has to be a value compared on return, and the
 * value has to be somewhere it can be tested — which is the whole reason it left the `ViewModel`.
 */
class LikesRequestTest {
    @Test
    fun nothingIsAskedForToBeginWith() {
        val request = LikesRequest()
        assertFalse(request.requested)
        assertFalse(request.enqueued)
        assertFalse(request.needsAsking())
    }

    @Test
    fun askingIsNotTheSameAsQueueing() {
        val request = LikesRequest()
        request.ask()
        assertTrue("pedido de pé", request.requested)
        assertFalse("mas a coleção ainda não entrou na fila", request.enqueued)
        assertTrue("por isso ainda tem de ser pedida", request.needsAsking())

        request.markEnqueued()
        assertFalse("enfileirada, não há o que pedir de novo", request.needsAsking())
    }

    @Test
    fun onlyAQueuedCollectionCountsAsServed() {
        // The bug: a single like drained the queue and the app concluded the collection had been
        // served. Serving is the queue's business only when the collection was what entered it.
        val request = LikesRequest()
        request.ask()
        request.settle()
        assertFalse(request.requested)
        // And an enqueue without a request does not invent one.
        request.markEnqueued()
        assertFalse(request.enqueued)
    }

    @Test
    fun anAnswerAfterTheWithdrawalIsNotAnAnswer() {
        val request = LikesRequest()
        request.ask()
        val ticket = request.ticket()
        assertTrue(request.isLive(ticket))

        request.cancel()
        assertFalse("cancelado enquanto a leitura corria", request.isLive(ticket))
        assertFalse(request.requested)
    }

    @Test
    fun askingAgainGivesANewTicket() {
        // Two asks can be in flight at once — the card, the Wi-Fi return, the end of the list read.
        // The one that survives a cancel is the one asked for after it.
        val request = LikesRequest()
        request.ask()
        val first = request.ticket()
        request.cancel()
        request.ask()
        val second = request.ticket()
        assertFalse(request.isLive(first))
        assertTrue(request.isLive(second))
    }

    @Test
    fun anAnswerForACollectionNobodyAskedNeverApplies() {
        // The automatic catch-up takes a ticket without asking; a cancel in between must still void
        // it, or the collection downloads itself after the person stopped it.
        val request = LikesRequest()
        val ticket = request.ticket()
        assertFalse("sem pedido, a resposta não vale", request.isLive(ticket))
    }

    @Test
    fun aTicketExpiresEvenWhenNobodyAsked() {
        // `isLive` folds two facts — the epoch is current, and a request stands — and the automatic
        // catch-up only has the first. Reading the epoch through `isLive` exempted that path from the
        // cancellation entirely: a read that outlived a cancel queued the whole collection anyway.
        val request = LikesRequest()
        val ticket = request.ticket()
        assertTrue("o automático não pede, mas a época vale", request.isCurrent(ticket))
        assertFalse("e não há pedido de pé", request.isLive(ticket))

        request.cancel()
        assertFalse("cancelado vence a leitura em curso", request.isCurrent(ticket))
    }

    @Test
    fun aServedCollectionIsNotOneThatIsStillQueued() {
        // The second ask found the collection already queued, answered "nothing to do", and the
        // caller settled the request — while the batch that had just been queued went on
        // downloading. The card lost its Cancelar and the queue resumed on its own at the next Wi-Fi.
        val request = LikesRequest()
        request.ask()
        request.markEnqueued()
        assertFalse("enfileirada não é servida", request.settleIfNotQueued())
        assertTrue("o pedido continua de pé", request.requested)
        assertTrue("e a coleção continua na fila", request.enqueued)

        // Without a queue, the same answer does mean served.
        val other = LikesRequest()
        other.ask()
        assertTrue(other.settleIfNotQueued())
        assertFalse(other.requested)
        assertFalse(other.needsAsking())
    }
}
