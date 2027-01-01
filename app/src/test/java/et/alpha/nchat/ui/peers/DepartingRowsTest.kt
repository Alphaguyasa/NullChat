package et.alpha.nchat.ui.peers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DepartingRowsTest {

    private fun row(id: String) =
        PeerRow(peerId = id, label = id, isOnline = true, lastMessage = null, unreadCount = 0)

    @Test
    fun `a row fading out keeps its place`() {
        val rows = withDeparting(
            roster = listOf(row("amy"), row("zed")),
            departing = listOf(IndexedValue(1, row("maya"))),
        )

        assertEquals(listOf("amy", "maya", "zed"), rows.map { it.row.key })
        assertEquals(listOf(true, false, true), rows.map { it.isPresent })
    }

    @Test
    fun `a peer that came back while fading is listed once, as present`() {
        // The bug this guards: two rows with one key, which crashes LazyColumn.
        val rows = withDeparting(
            roster = listOf(row("amy"), row("maya")),
            departing = listOf(IndexedValue(0, row("maya"))),
        )

        assertEquals(listOf("amy", "maya"), rows.map { it.row.key })
        assertEquals(listOf(true, true), rows.map { it.isPresent })
    }

    @Test
    fun `a place past the end of a shorter list is the end`() {
        val rows = withDeparting(roster = listOf(row("amy")), departing = listOf(IndexedValue(5, row("maya"))))

        assertEquals(listOf("amy", "maya"), rows.map { it.row.key })
    }
}
