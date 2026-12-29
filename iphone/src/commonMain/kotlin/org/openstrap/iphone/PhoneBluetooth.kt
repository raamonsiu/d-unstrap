package org.openstrap.iphone

import kotlinx.coroutines.flow.StateFlow
import org.openstrap.core.strap.BluetoothLink
import org.openstrap.core.strap.LinkException
import org.openstrap.core.strap.StrapKinds

enum class BluetoothState { STARTING, ON, OFF, NOT_ALLOWED, UNSUPPORTED }

/** The phone has no strap by this ID any more, so it has to be searched for again. */
class StrapUnknownException : LinkException("This phone doesn't know the strap any more")

/** The phone's Bluetooth: finds a strap and connects to one at a time. */
interface PhoneBluetooth {
    val state: StateFlow<BluetoothState>

    /** Before anything else. The first time, iOS asks the person whether the app may use Bluetooth. Again does nothing. */
    fun begin()

    /** The ID of the first strap of one of [kinds] that is heard. Waits until there is one. */
    suspend fun find(kinds: StrapKinds): String

    /**
     * Connects to the strap [id], which [find] gave, and finds its services. Waits for as long as the strap is out of
     * reach, also while iOS has put the app to sleep: iOS keeps the wish and wakes the app once the strap is there.
     *
     * [afterSeconds] is how long iOS lets pass before it tries, after a try that failed. The app can't wait by itself:
     * asleep, it would never get to the next try.
     */
    suspend fun connect(id: String, afterSeconds: Int = 0): BluetoothLink

    /** Ends the connection, or the wish for one. */
    suspend fun disconnect()
}

/** Asks iOS not to put the app to sleep for a moment. iOS gives about half a minute. */
fun interface Awake {
    fun hold(why: String): Hold

    fun interface Hold {
        /** Once is enough, and more does no harm. */
        fun release()
    }
}

/** Small things kept across restarts. */
interface Saved {
    operator fun get(name: String): String?

    /** Null removes it. */
    operator fun set(name: String, value: String?)
}
