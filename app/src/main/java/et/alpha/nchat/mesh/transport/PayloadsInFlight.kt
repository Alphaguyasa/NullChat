package et.alpha.nchat.mesh.transport

/**
 * What was handed to the link layer and has not been reported on yet.
 *
 * Accepting a payload is not delivering it. When somebody walks away the radio
 * needs several seconds to notice, and until then it takes everything it is
 * given; only later does it say that the transfer failed. Without a note of
 * what was in that transfer the message was gone, and still read `sent`.
 *
 * One payload can go to several endpoints. It counts as lost only when none of
 * them took it: one is enough for the mesh to carry it on.
 *
 * Bounded, dropping the oldest, in case a report never comes. Free of Nearby
 * types so the rules can be tested on the JVM; thread-safe, since reports
 * arrive on the main looper and sends come from the mesh.
 */
internal class PayloadsInFlight(private val capacity: Int = DEFAULT_CAPACITY) {

    private class Entry(val bytes: ByteArray, val waiting: MutableSet<String>)

    private val lock = Any()

    private val entries = object : LinkedHashMap<Long, Entry>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Entry>?): Boolean = size > capacity
    }

    /** [bytes] is about to be handed over as [payloadId] for [endpoints]. */
    fun sending(payloadId: Long, endpoints: Collection<String>, bytes: ByteArray) {
        synchronized(lock) { entries[payloadId] = Entry(bytes, endpoints.toMutableSet()) }
    }

    /** The link layer refused [payloadId] outright; whoever sent it has been told. */
    fun refused(payloadId: Long) {
        synchronized(lock) { entries.remove(payloadId) }
    }

    /** One endpoint has it, so it is on its way whatever happens to the others. */
    fun arrived(payloadId: Long) {
        synchronized(lock) { entries.remove(payloadId) }
    }

    /** @return the bytes when [endpointId] was the last that could have taken them, else null. */
    fun failed(payloadId: Long, endpointId: String): ByteArray? = synchronized(lock) {
        val entry = entries[payloadId] ?: return null
        entry.waiting.remove(endpointId)
        if (entry.waiting.isNotEmpty()) return null
        entries.remove(payloadId)
        entry.bytes
    }

    /** [endpointId] is gone, and with it everything only it was still to take. */
    fun disconnected(endpointId: String): List<ByteArray> = synchronized(lock) {
        entries.keys.toList().mapNotNull { failed(it, endpointId) }
    }

    companion object {
        /** Several pictures' worth of fragments; about 200 KB at the very most. */
        const val DEFAULT_CAPACITY: Int = 1024
    }
}
