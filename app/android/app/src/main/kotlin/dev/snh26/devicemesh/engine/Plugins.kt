package dev.snh26.devicemesh.engine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.plugin.PluginPackage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec

/**
 * Feature #5: one installed plugin running in the phone's WebView sandbox (see WebViewWasm: no network, no files, no
 * imports). The WebView is created on the first task. If a plugin runs past [timeoutMs], its renderer process is killed:
 * that task fails, the app survives, and the next task gets a fresh WebView.
 */
class WebPlugin(private val ctx: Context, private val wasm: ByteArray, private val timeoutMs: Long = TIME_LIMIT_MS) :
    TaskExecutor, AutoCloseable {
    private var web: WebViewWasm? = null
    private val lock = Mutex()

    override suspend fun execute(input: ByteArray): ByteArray {
        val w = lock.withLock {
            web?.takeIf { it.alive } ?: WebViewWasm(ctx, timeoutMs).also {
                it.load(wasm)
                web = it
            }
        }
        return try {
            w.run(input).first
        } catch (e: IllegalStateException) {
            // Same wording as mesh-core's WasmPlugin, so the timeline reads the same on the JVM and on phones.
            val msg = e.message.orEmpty()
            throw IllegalStateException(if ("timed out" in msg) "plugin ran longer than $timeoutMs ms and was stopped" else "plugin crashed: $msg")
        }
    }

    override fun close() {
        val w = web ?: return
        web = null
        w.closeLater()
    }

    companion object {
        /** Per task. Generous for the slowest phone on the heaviest fractal tile; a plugin that loops forever hits it. */
        const val TIME_LIMIT_MS = 10_000L
    }
}

/**
 * Feature #5: this phone as a plugin publisher. Its signing key lives in the Android Keystore (generated on first use,
 * never leaves the phone, never in the repo). The catalog is the plugins built into the app (assets/plugins, made by
 * `./gradlew :mesh-core:buildPlugins`): in this demo any phone can publish them, signed with its own key.
 */
class PluginPublisher(private val ctx: Context) {
    data class CatalogItem(val id: String, val name: String, val version: Int, val description: String, val unsafeDemo: Boolean)

    private val keys by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build()
                )
            }.generateKeyPair()
        }
        val entry = ks.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        entry.privateKey to entry.certificate.publicKey
    }

    val fingerprint: String get() = PluginPackage.fingerprint(keys.second.encoded)

    fun catalog(): List<CatalogItem> = ctx.assets.list("plugins").orEmpty()
        .filter { it.endsWith(".json") }.sorted()
        .mapNotNull { f ->
            val id = f.removeSuffix(".json")
            if (ctx.assets.list("plugins")?.contains("$id.wasm") != true) return@mapNotNull null
            val j = JSONObject(ctx.assets.open("plugins/$f").bufferedReader().use { it.readText() })
            CatalogItem(id, j.getString("name"), j.optInt("version", 1), j.optString("description"), j.optBoolean("unsafeDemo"))
        }

    /** Signs catalog plugin [id] with this phone's key. Returns the package bytes, ready to install or share. */
    fun sign(id: String): ByteArray {
        val item = catalog().first { it.id == id }
        val wasm = ctx.assets.open("plugins/$id.wasm").use { it.readBytes() }
        return PluginPackage.sign(id, item.name, item.version, item.description, wasm, keys.first, keys.second).encode()
    }

    private companion object {
        const val ALIAS = "devicemesh-plugin-publisher"
    }
}
