package dev.snh26.mesh.job

/**
 * Task kinds. A phone advertises the kinds it can run in its Capabilities; the scheduler only gives a task to a phone
 * that lists its kind. That is the capability negotiation: e.g. only a phone with internet lists FETCH.
 */
object TaskKinds {
    /** Synthetic CPU benchmark (iterated SHA-256 over a tile). */
    const val HASH = "hash"

    /** Use case A: render one tile of a Mandelbrot image. */
    const val MANDELBROT = "mandelbrot"

    /** Use case B: perform an allow-listed internet request (only phones with working internet). */
    const val FETCH = "fetch"

    /** Use case E: on-device ML Kit image labelling + text recognition on one photo. */
    const val LABEL = "label"

    /**
     * Feature #10: this phone can send SMS for the group right now (its owner allowed it, the SMS permission is granted
     * and it has mobile signal). Not a task kind the scheduler runs: the Relay outbox uses it to pick a sender.
     */
    const val SMS = "sms"
}

/** One job = many independent tasks of the same kind. Results come back in task order. */
class MeshJob(val id: String, val kind: String, val inputs: List<ByteArray>) {
    init {
        require(inputs.isNotEmpty()) { "a job needs at least one task" }
    }
}
