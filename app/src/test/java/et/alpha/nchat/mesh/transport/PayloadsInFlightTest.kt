package et.alpha.nchat.mesh.transport

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PayloadsInFlightTest {

    private val inFlight = PayloadsInFlight(capacity = 3)
    private val hello = byteArrayOf(1, 2, 3)

    @Test
    fun `a payload its only endpoint did not take is given back once`() {
        inFlight.sending(1, listOf("maya"), hello)

        assertArrayEquals(hello, inFlight.failed(1, "maya"))
        assertNull(inFlight.failed(1, "maya"))
        assertTrue(inFlight.disconnected("maya").isEmpty())
    }

    @Test
    fun `one endpoint that took it is enough`() {
        inFlight.sending(1, listOf("maya", "sam"), hello)
        assertNull(inFlight.failed(1, "maya"))
        inFlight.arrived(1)
        assertNull(inFlight.failed(1, "sam"))

        inFlight.sending(2, listOf("maya", "sam"), hello)
        inFlight.arrived(2)
        assertNull(inFlight.failed(2, "maya"))
        assertNull(inFlight.failed(2, "sam"))
    }

    @Test
    fun `it is lost when every endpoint failed, whichever way`() {
        inFlight.sending(1, listOf("maya", "sam"), hello)
        assertNull(inFlight.failed(1, "maya"))
        assertArrayEquals(hello, inFlight.disconnected("sam").single())
    }

    @Test
    fun `a link that drops gives back only what nobody else was to take`() {
        inFlight.sending(1, listOf("maya"), hello)
        inFlight.sending(2, listOf("maya", "sam"), byteArrayOf(2))
        inFlight.sending(3, listOf("sam"), byteArrayOf(3))

        assertEquals(listOf(hello.toList()), inFlight.disconnected("maya").map { it.toList() })
        assertEquals(listOf(listOf<Byte>(2), listOf<Byte>(3)), inFlight.disconnected("sam").map { it.toList() })
    }

    @Test
    fun `a refused payload is not given back, and an unknown one is nobody's`() {
        inFlight.sending(1, listOf("maya"), hello)
        inFlight.refused(1)

        assertNull(inFlight.failed(1, "maya"))
        assertNull(inFlight.failed(99, "maya"))
    }

    @Test
    fun `without reports the oldest makes room`() {
        for (id in 1L..4L) inFlight.sending(id, listOf("maya"), byteArrayOf(id.toByte()))

        assertEquals(listOf(2, 3, 4), inFlight.disconnected("maya").map { it.single().toInt() })
    }
}
