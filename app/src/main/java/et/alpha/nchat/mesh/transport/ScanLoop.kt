package et.alpha.nchat.mesh.transport

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The scan windows of each radio-ready stretch: advertise, then discover in
 * bursts on the [dutyCycle]'s schedule.
 *
 * Advertising is meant to start once and stay up (see [Transport.stopDiscovery]).
 * It used to be tried once per stretch, so a single radio error left the phone
 * invisible until the radio went away and came back, which can be all day.
 * Now a failed start is tried again at the top of every scan window until it
 * succeeds; once it is up it is left alone.
 *
 * The radio is followed as it changes, not looked at between windows. A window
 * and its rest last up to three minutes, so airplane mode switched on and off
 * again inside one went unseen: the loop believed it was still advertising, and
 * two phones that had both done it could not find each other.
 *
 * Kept free of Android so the schedule is tested on the JVM with virtual time.
 */
class ScanLoop(
    private val transport: Transport,
    private val dutyCycle: DutyCycle,
    private val log: (String) -> Unit = {},
) {

    /**
     * Scans while [ready] is true, and releases the transport the moment it turns
     * false rather than hold endpoints that cannot still be live. Runs until the
     * caller is cancelled.
     *
     * Waiting beats scanning into a disabled radio: Nearby would fail every window
     * with a misleading permission error, and the wakeups would cost battery.
     */
    suspend fun run(ready: Flow<Boolean>) {
        ready.distinctUntilChanged().collectLatest { isReady ->
            if (isReady) {
                log("radio ready, mesh running")
                scanWindows()
            } else {
                log("radio not ready, releasing the transport")
                runCatching { transport.stop() }
                    .onFailure { log("transport stop failed: ${it.message}") }
            }
        }
    }

    /** One stretch with the radio on. Ends only by cancellation. */
    private suspend fun scanWindows() {
        var advertising = false
        while (true) {
            if (!advertising) {
                advertising = runCatching { transport.startAdvertising() }
                    .onFailure { log("advertising failed to start, retrying next window: ${it.message}") }
                    .isSuccess
            }

            val backedOff = dutyCycle.isBackedOff()
            runCatching { transport.startDiscovery() }
                .onFailure { log("discovery failed to start: ${it.message}") }

            delay(dutyCycle.scanMillis)

            runCatching { transport.stopDiscovery() }
                .onFailure { log("stopDiscovery failed: ${it.message}") }

            val idle = dutyCycle.idleMillis()
            log("scan window closed, idling ${idle}ms (backedOff=$backedOff, advertising=$advertising)")
            delay(idle)
        }
    }
}
