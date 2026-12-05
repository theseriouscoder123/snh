package dev.snh26.mesh.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Extended-range sessions: one radio, two kinds of links. Splits the transport's events so the Coordinator / Worker
 * only ever see their own links (and coordinator advertisements), and the hop layer only sees hop links (and relay
 * advertisements). Neither side needs to know the other exists.
 *
 * A link's kind is remembered when it connects, so its later messages and its disconnect go to the same side even if
 * the transport forgets the link first.
 */
class LinkMux(private val raw: Transport, scope: CoroutineScope) {
    private val starEvents = Channel<TransportEvent>(Channel.UNLIMITED)
    private val hopEvents = Channel<TransportEvent>(Channel.UNLIMITED)
    private val kinds = mutableMapOf<NodeId, LinkKind>()

    /** Events for the hop layer. */
    val hop: Flow<TransportEvent> = hopEvents.receiveAsFlow()

    /** The coordinator-link side, as a plain Transport for the Coordinator / Worker. */
    val star: Transport = object : Transport by raw {
        override val events: Flow<TransportEvent> = starEvents.receiveAsFlow()

        // The hop layer keeps scanning for relays; a worker that found the coordinator must not switch that off.
        override suspend fun stopDiscovery() {}
    }

    init {
        scope.launch {
            raw.events.collect { e ->
                when (e) {
                    is TransportEvent.PeerFound -> (if (raw.isRelay(e.peer)) hopEvents else starEvents).trySend(e)
                    is TransportEvent.PeerLost -> { starEvents.trySend(e); hopEvents.trySend(e) }
                    is TransportEvent.Connected -> {
                        val k = raw.linkKind(e.peer)
                        kinds[e.peer] = k
                        side(k).trySend(e)
                    }
                    is TransportEvent.Disconnected -> side(kinds.remove(e.peer) ?: raw.linkKind(e.peer)).trySend(e)
                    is TransportEvent.Message -> side(kinds[e.peer] ?: raw.linkKind(e.peer)).trySend(e)
                }
            }
        }
    }

    private fun side(k: LinkKind) = if (k == LinkKind.HOP) hopEvents else starEvents

    private val TransportEvent.Message.peer get() = from
}
