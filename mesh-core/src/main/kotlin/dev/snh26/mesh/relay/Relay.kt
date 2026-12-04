package dev.snh26.mesh.relay

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Feature #10, Relay ("one bar of signal"): any phone in the group can post a check-in or an SOS; it waits in an outbox
 * on the coordinator until SOME phone in the mesh has mobile signal, and that phone sends it out as a real SMS. If the
 * sending phone loses signal or disappears, the message goes back in the queue and the next phone with signal sends it.
 *
 * Delivery is at-least-once: a phone that sent a text but vanished before confirming it may cause a second phone to send
 * it again. For an SOS a duplicate is far better than a loss (D-021).
 */
object RelayKinds {
    const val CHECK_IN = "checkin"
    const val SOS = "sos"
}

/**
 * One message. [to] (the phone number to text) travels only to the phone that sends it; it is never put in [RelayStatus]
 * and never logged. [at] is wall-clock ms (shown to people), not the mesh clock.
 */
@Serializable
data class RelayMessage(
    val id: String,
    val from: String,
    val kind: String,
    val text: String,
    val to: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Int? = null,
    val at: Long = 0,
)

/** What every phone in the group sees about a message (no phone number). */
@Serializable
data class RelayStatus(
    val id: String,
    val from: String,
    val kind: String,
    val text: String,
    val state: String,
    /** The phone sending it (SENDING) or that sent it (SENT). */
    val via: String? = null,
    val attempts: Int = 0,
    val at: Long = 0,
    /** Last failure, in plain words (e.g. "no signal on A31"). */
    val note: String? = null,
)

/** A phone's last shared position (from its last check-in or SOS). Kept in memory for this session only. */
@Serializable
data class RelayPosition(val phone: String, val lat: Double, val lon: Double, val accuracyM: Int?, val at: Long)

object RelayState {
    const val WAITING = "waiting"
    const val SENDING = "sending"
    const val SENT = "sent"
}

/**
 * The coordinator's outbox. Pure logic (no network), so every rule is unit-tested:
 * - SOS goes before check-ins, then oldest first.
 * - A message being sent by a phone that dies, or that says it failed, goes back to WAITING; the retry prefers a phone
 *   that hasn't failed it yet.
 * - A send that gets no answer within [sendTimeoutMs] is retried (the confirmation may have been lost).
 */
class Outbox(private val sendTimeoutMs: Long = 60_000) {
    private class Entry(val msg: RelayMessage, val postedAt: Long) {
        var state = RelayState.WAITING
        var via: String? = null
        var since = 0L
        var attempts = 0
        val failedOn = mutableSetOf<String>()
        var note: String? = null
    }

    private val entries = linkedMapOf<String, Entry>()

    /** False if the message is already known (a repost after a reconnect or a failover). */
    fun post(m: RelayMessage, now: Long): Boolean {
        if (m.id in entries) return false
        entries[m.id] = Entry(m, now)
        return true
    }

    /**
     * Gives every waiting message to a phone that can send texts now ([senders], by name). Returns (message, phone)
     * pairs to send; they are marked SENDING.
     */
    fun plan(now: Long, senders: List<String>): List<Pair<RelayMessage, String>> {
        if (senders.isEmpty()) return emptyList()
        val busy = entries.values.filter { it.state == RelayState.SENDING }.groupingBy { it.via!! }.eachCount().toMutableMap()
        val waiting = entries.values.filter { it.state == RelayState.WAITING }
            .sortedWith(compareBy({ it.msg.kind != RelayKinds.SOS }, { it.postedAt }))
        return waiting.map { e ->
            // Prefer a phone that hasn't failed this message, then the least busy one; name breaks ties (deterministic).
            val phone = senders.sortedWith(compareBy({ it in e.failedOn }, { busy[it] ?: 0 }, { it })).first()
            busy[phone] = (busy[phone] ?: 0) + 1
            e.state = RelayState.SENDING
            e.via = phone
            e.since = now
            e.attempts++
            e.msg to phone
        }
    }

    /**
     * [phone] reports the result of sending [id]: null error = sent (accepted even from a phone that is no longer its
     * sender: the text went out). A failure only counts from its current sender. Returns ms from posting to sent, the
     * first time it becomes SENT.
     */
    fun done(id: String, phone: String, error: String?, now: Long): Long? {
        val e = entries[id] ?: return null
        if (e.state == RelayState.SENT) return null
        if (error == null) {
            e.state = RelayState.SENT
            e.via = phone
            e.note = null
            return now - e.postedAt
        }
        if (e.via != phone || e.state != RelayState.SENDING) return null
        e.failedOn += phone
        e.note = "$phone couldn't send it: $error"
        requeue(e)
        return null
    }

    /** Only [present] phones are still in the mesh: whatever the others were sending goes back in the queue. */
    fun retain(present: Set<String>) {
        entries.values.filter { it.state == RelayState.SENDING && it.via !in present }.forEach {
            it.note = "${it.via} left before confirming"
            requeue(it)
        }
    }

    /** Sends with no answer for too long go back in the queue. */
    fun expire(now: Long) {
        entries.values.filter { it.state == RelayState.SENDING && now - it.since >= sendTimeoutMs }.forEach {
            it.note = "no answer from ${it.via}"
            it.failedOn += it.via!!
            requeue(it)
        }
    }

    private fun requeue(e: Entry) {
        e.state = RelayState.WAITING
        e.via = null
    }

    /** The newest [limit] messages (what every phone shows). */
    fun statuses(limit: Int = 50): List<RelayStatus> = entries.values.toList().takeLast(limit).map {
        RelayStatus(it.msg.id, it.msg.from, it.msg.kind, it.msg.text, it.state, it.via, it.attempts, it.msg.at, it.note)
    }

    fun waitingCount() = entries.values.count { it.state != RelayState.SENT }
}

/** Formatting shared by every sender (pure, tested). */
object Relay {
    /** Plain numbers only: digits with an optional leading +, 6–15 digits (E.164 allows at most 15). */
    fun validNumber(n: String) = Regex("""\+?\d{6,15}""").matches(n.filterNot { it == ' ' || it == '-' })

    /**
     * The SMS body. Short on purpose: it should fit one or two SMS parts, and a map link opens on any phone.
     * Example: "SOS from Pixel: twisted ankle near the stream. At 18.52041,73.85674 (±12 m) 14:32 https://maps.google.com/?q=18.52041,73.85674 Sent via A31 (DeviceMesh)".
     */
    fun smsText(m: RelayMessage, via: String, zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        append(if (m.kind == RelayKinds.SOS) "SOS from ${m.from}" else "Check-in from ${m.from}")
        if (m.text.isNotBlank()) append(": ${m.text.trim().take(MAX_TEXT)}")
        append(".")
        if (m.lat != null && m.lon != null) {
            val ll = "${coord(m.lat)},${coord(m.lon)}"
            append(" At $ll")
            m.accuracyM?.let { append(" (±$it m)") }
            if (m.at > 0) append(" ${TIME.withZone(zone).format(Instant.ofEpochMilli(m.at))}")
            append(" https://maps.google.com/?q=$ll")
        } else if (m.at > 0) {
            append(" ${TIME.withZone(zone).format(Instant.ofEpochMilli(m.at))}, location unknown.")
        }
        if (via != m.from) append(" Sent via $via")
        append(" (DeviceMesh)")
    }

    /** 5 decimals ≈ 1 m: more is noise from a phone GPS. */
    private fun coord(v: Double) = String.format(Locale.ROOT, "%.5f", v)

    const val MAX_TEXT = 120
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
}
