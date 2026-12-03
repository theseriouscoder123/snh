package dev.snh26.mesh

import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.ItemResult
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.Transport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One phone in the mesh, whatever its role. Feature #3: it starts as coordinator or worker, and a worker turns itself
 * into the coordinator when the old one disappears and it is its turn (see Succession). It also runs the jobs this
 * phone submitted, so any phone can start a job and see it finish even if the coordinator is lost on the way.
 *
 * Same threading rule as Coordinator/Worker: [scope] must be single-threaded.
 */
class MeshNode(
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val secret: MeshSecret,
    private val caps: () -> Capabilities,
    private val executors: Map<String, TaskExecutor>,
    private val config: MeshConfig = MeshConfig(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val env: String = "fake",
    private val log: (String) -> Unit = {},
    private val onTaskDone: (StageDone) -> Unit = {},
    /** This phone just became the coordinator after a failover (term = the new term). */
    private val onTookOver: (term: Int, lost: String) -> Unit = { _, _ -> },
    /** Lets the host customise what its own coordinator computes (e.g. the simulator hides internet). */
    private val localCaps: () -> Capabilities = caps,
    /** This (worker) phone was admitted again after losing the coordinator, [outageMs] later. */
    private val onRejoined: (outageMs: Long) -> Unit = {},
    /** Feature #5: another phone shared a plugin package with the mesh (not checked yet: the host checks and asks). */
    private val onPluginOffer: (pkg: ByteArray, sharedBy: String) -> Unit = { _, _ -> },
) {
    val name: String get() = transport.localId.v

    var coordinator: Coordinator? = null
        private set
    var worker: Worker? = null
        private set

    fun startCoordinator(term: Int = 1, preApproved: Set<String> = emptySet(), preBanned: Set<String> = emptySet()): Coordinator =
        Coordinator(
            transport, scope, secret, config, clock, env, log,
            local = LocalCompute(localCaps, executors), localName = name, onTaskDone = onTaskDone,
            term = term, preApproved = preApproved, preBanned = preBanned,
        ).also {
            coordinator = it
            it.onPluginOffer = onPluginOffer
            it.start()
        }

    fun startWorker(): Worker = Worker(transport, scope, secret, caps, executors, config, log, clock).also { w ->
        worker = w
        w.onTakeOver = { r -> scope.launch { takeOver(r.term, r.coordinator, r.successors.toSet(), r.banned.toSet()) } }
        w.onActive = {
            w.lastOutageMs?.let { if (w.state == Worker.State.ACTIVE) onRejoined(it) }
            scope.launch { owned.values.toList().forEach { dispatch(it) } } // (re)send jobs to the new coordinator
        }
        w.onItemResult = { r, out -> owned[r.jobId]?.let { record(it, r.item, out, r) } }
        w.onPluginOffer = onPluginOffer
        w.onJobFinished = { id, error -> if (error != null) owned[id]?.done?.completeExceptionally(IllegalStateException(error)) }
        w.start()
    }

    /** Feature #5: shares a plugin package with every other phone in the mesh. False if not connected. */
    suspend fun sharePlugin(pkg: ByteArray): Boolean {
        coordinator?.let { it.sharePlugin(pkg); return true }
        return worker?.sharePlugin(pkg) ?: false
    }

    /** Worker -> coordinator. The phones from the old roster are let in without approval: they were already approved. */
    private suspend fun takeOver(oldTerm: Int, lost: String, members: Set<String>, banned: Set<String> = emptySet()) {
        val w = worker ?: return
        w.stop()
        worker = null
        startCoordinator(oldTerm + 1, members, banned)
        log("MESH took_over lost=$lost term=${oldTerm + 1} members=${members.size}")
        onTookOver(oldTerm + 1, lost)
        owned.values.toList().forEach { dispatch(it) } // this phone's own unfinished jobs now run here
    }

    // ---------------- Jobs submitted from this phone ----------------

    private class OwnedJob(
        val id: String,
        val stages: List<Stage>,
        val inputs: List<ByteArray>,
        val onItem: (item: Int, output: ByteArray, info: ItemResult) -> Unit,
    ) {
        val finals = mutableMapOf<Int, ByteArray>()
        val done = CompletableDeferred<List<ByteArray>>()
    }

    private val owned = mutableMapOf<String, OwnedJob>()

    /**
     * Runs a job from this phone, whatever its role, and returns the outputs in input order. On a worker the job goes to
     * the coordinator; if the coordinator is lost, the unfinished items are resent to the next one (finished items are
     * kept here, and workers answer tasks they already computed from their cache).
     */
    suspend fun submit(
        id: String,
        stages: List<Stage>,
        inputs: List<ByteArray>,
        /** Each finished item, with who computed it, its timing and why that phone got it (see ItemResult). */
        onItem: (item: Int, output: ByteArray, info: ItemResult) -> Unit = { _, _, _ -> },
    ): List<ByteArray> {
        val j = OwnedJob(id, stages, inputs, onItem)
        owned[id] = j
        try {
            dispatch(j)
            return j.done.await()
        } finally {
            owned.remove(id)
        }
    }

    /** Items of [j] not finished yet, as of now. */
    fun missingItems(id: String): List<Int>? = owned[id]?.let { j -> j.inputs.indices.filter { it !in j.finals } }

    private suspend fun dispatch(j: OwnedJob) {
        val items = j.inputs.indices.filter { it !in j.finals }
        if (items.isEmpty()) return complete(j)
        val c = coordinator
        if (c != null) {
            scope.launch {
                try {
                    c.runPipeline(j.id, j.stages, items.map { j.inputs[it] }, itemIds = items, onStage = { d ->
                        if (d.isFinal) record(j, items[d.item], d.output, d.toItemResult(j.id, items[d.item]))
                    })
                } catch (e: Exception) {
                    j.done.completeExceptionally(e)
                }
            }
        } else {
            // Not connected right now: onActive resends it as soon as a coordinator admits us.
            val sent = worker?.submit(j.id, j.stages, items, items.map { j.inputs[it] }) ?: false
            log("MESH job_sent job=${j.id} items=${items.size} sent=$sent")
        }
    }

    private fun record(j: OwnedJob, item: Int, out: ByteArray, info: ItemResult) {
        if (item !in j.inputs.indices || item in j.finals) return
        j.finals[item] = out
        j.onItem(item, out, info)
        if (j.finals.size == j.inputs.size) complete(j)
    }

    private fun complete(j: OwnedJob) {
        j.done.complete(j.inputs.indices.map { j.finals.getValue(it) })
    }
}
