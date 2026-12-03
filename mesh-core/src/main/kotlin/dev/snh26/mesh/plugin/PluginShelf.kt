package dev.snh26.mesh.plugin

import dev.snh26.mesh.job.TaskExecutor
import java.io.File

/**
 * Feature #5: the plugins installed on this phone, and the checks a plugin must pass before it is installed.
 *
 * A plugin arrives as a signed package from another phone (see PluginPackage). [check] runs, in order:
 *   1. it is a well-formed package, and its id is a plain name (it becomes a file name);
 *   2. the code matches the manifest and the publisher's signature is valid (nothing changed it on the way);
 *   3. the code passes the sandbox rules (WasmPlugin: no imports, required exports, memory maximum <= 16 MiB);
 *   4. it doesn't replace an installed plugin with an older version, or with one from a different publisher.
 * Only then is the user asked. Installing also means trusting the publisher, which the user confirms by fingerprint.
 * Every phone runs these checks itself: the phones a plugin passed through (including the coordinator) are not trusted.
 *
 * Storage ([dir], null = memory only): <id>.plugin holds the package exactly as received (so it can be shared on with
 * the publisher's signature intact) and trusted.txt the trusted publisher fingerprints. Packages are re-checked on load.
 *
 * [runtime] turns an installed package into a task executor: WebView on phones, Chicory in JVM tests.
 * Thread-safe: the UI installs while the mesh thread looks up executors.
 */
class PluginShelf(
    private val dir: File?,
    private val runtime: (PluginPackage) -> TaskExecutor,
    private val limits: WasmPlugin.Limits = WasmPlugin.Limits(),
    private val log: (String) -> Unit = {},
) {
    sealed interface Check {
        /** Passed every check. [trusted]: its publisher is already trusted here. [installedVersion]: if already installed. */
        data class Ok(val pkg: PluginPackage, val bytes: ByteArray, val trusted: Boolean, val installedVersion: Int?) : Check
        data class Bad(val reason: String, val name: String? = null) : Check
    }

    private class Entry(val pkg: PluginPackage, val bytes: ByteArray, val executor: TaskExecutor)

    private val installed = linkedMapOf<String, Entry>() // by plugin id
    private val trusted = mutableSetOf<String>()

    init {
        load()
    }

    @Synchronized
    fun check(bytes: ByteArray): Check {
        val pkg = try {
            PluginPackage.decode(bytes)
        } catch (e: PluginPackage.Invalid) {
            return Check.Bad(e.message ?: "not a plugin package")
        }
        val m = pkg.manifest
        if (!ID.matches(m.id)) return Check.Bad("bad plugin id", m.name)
        try {
            pkg.checkSignature()
        } catch (e: PluginPackage.Invalid) {
            return Check.Bad(e.message ?: "signature check failed", m.name)
        }
        try {
            WasmPlugin(pkg.wasm, limits)
        } catch (e: WasmPlugin.Rejected) {
            return Check.Bad(e.message ?: "unsafe code", m.name)
        }
        val old = installed[m.id]?.pkg
        if (old != null && old.publisherFingerprint != pkg.publisherFingerprint) {
            return Check.Bad("\"${old.manifest.name}\" is already installed from another publisher (${old.publisherFingerprint})", m.name)
        }
        // No downgrades: an old version might have a bug the new one fixed.
        if (old != null && m.version < old.manifest.version) return Check.Bad("older than the installed version ${old.manifest.version}", m.name)
        return Check.Ok(pkg, bytes, pkg.publisherFingerprint in trusted, old?.manifest?.version)
    }

    /**
     * Checks [bytes] again and installs. The publisher must be trusted already, or [trustPublisher] (the user just
     * confirmed its fingerprint). Throws [IllegalStateException] with the reason if a check fails.
     */
    @Synchronized
    fun install(bytes: ByteArray, trustPublisher: Boolean): PluginPackage {
        val ok = when (val c = check(bytes)) {
            is Check.Bad -> throw IllegalStateException(c.reason)
            is Check.Ok -> c
        }
        val pkg = ok.pkg
        if (!ok.trusted) {
            check(trustPublisher) { "publisher ${pkg.publisherFingerprint} is not trusted on this phone" }
            trusted += pkg.publisherFingerprint
            saveTrusted()
        }
        installed.remove(pkg.manifest.id)?.let { close(it) }
        installed[pkg.manifest.id] = Entry(pkg, bytes, runtime(pkg))
        dir?.let { File(it, "${pkg.manifest.id}.plugin").writeBytes(bytes) }
        log("MESH plugin_installed id=${pkg.manifest.id} version=${pkg.manifest.version} publisher=${pkg.publisherFingerprint} bytes=${pkg.wasm.size}")
        return pkg
    }

    /** Uninstalls: the phone stops advertising the plugin's kind at the next heartbeat, so it gets no more such tasks. */
    @Synchronized
    fun remove(id: String): Boolean {
        val e = installed.remove(id) ?: return false
        close(e)
        dir?.let { File(it, "$id.plugin").delete() }
        log("MESH plugin_removed id=$id")
        return true
    }

    @Synchronized
    fun plugins(): List<PluginPackage> = installed.values.map { it.pkg }

    /** The package exactly as received (publisher's signature intact), to share it on. */
    @Synchronized
    fun packageBytes(id: String): ByteArray? = installed[id]?.bytes

    @Synchronized
    fun isTrusted(fingerprint: String) = fingerprint in trusted

    /** Trust a publisher without installing anything (e.g. this phone's own publisher key). */
    @Synchronized
    fun trust(fingerprint: String) {
        if (trusted.add(fingerprint)) saveTrusted()
    }

    /** Task kinds this phone can run thanks to its plugins ("plugin.<id>"). */
    @Synchronized
    fun kinds(): List<String> = installed.values.map { it.pkg.manifest.kind }

    @Synchronized
    fun executor(kind: String): TaskExecutor? = installed.values.firstOrNull { it.pkg.manifest.kind == kind }?.executor

    /**
     * [base] plus the installed plugins, as one executor map that follows installs and removals live (Worker and
     * Coordinator keep the map they were given, so it must not be a snapshot).
     */
    fun withBuiltIns(base: Map<String, TaskExecutor>): Map<String, TaskExecutor> = object : AbstractMap<String, TaskExecutor>() {
        override val entries: Set<Map.Entry<String, TaskExecutor>>
            get() = (base + synchronized(this@PluginShelf) { installed.values.associate { it.pkg.manifest.kind to it.executor } }).entries
        override fun get(key: String): TaskExecutor? = base[key] ?: executor(key)
        override fun containsKey(key: String) = get(key) != null
    }

    private fun close(e: Entry) {
        (e.executor as? AutoCloseable)?.close()
    }

    private fun load() {
        val d = dir ?: return
        d.mkdirs()
        File(d, TRUSTED).takeIf { it.isFile }?.readLines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.let { trusted += it }
        for (f in d.listFiles { f -> f.name.endsWith(".plugin") }.orEmpty().sortedBy { it.name }) {
            // Re-checked: a file changed on disk is caught here just like one changed on the radio.
            when (val c = check(f.readBytes())) {
                is Check.Ok -> if (c.trusted) installed[c.pkg.manifest.id] = Entry(c.pkg, c.bytes, runtime(c.pkg))
                is Check.Bad -> {
                    log("MESH plugin_dropped file=${f.name} reason=${c.reason}")
                    f.delete()
                }
            }
        }
    }

    private fun saveTrusted() {
        dir?.let { File(it, TRUSTED).writeText(trusted.sorted().joinToString("\n")) }
    }

    private companion object {
        const val TRUSTED = "trusted.txt"
        /** Lower-case name, digits and dashes: safe as a file name and as part of a task kind. */
        val ID = Regex("[a-z0-9][a-z0-9-]{0,31}")
    }
}
