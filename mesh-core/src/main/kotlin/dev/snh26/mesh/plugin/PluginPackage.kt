package dev.snh26.mesh.plugin

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * Feature #5: a plugin as it travels phone to phone: manifest + WebAssembly + the publisher's signature.
 *
 * The signature (ECDSA P-256 over SHA-256 of manifest and code) proves two things before anything runs: the code is
 * exactly what the publisher released (not altered by any phone it passed through), and who published it. A phone only
 * installs plugins from publishers its user trusts, and asks first. P-256 rather than Ed25519 because it is built into
 * every Android version we target (Ed25519 isn't in Android 12's platform crypto).
 *
 * Wire format: [u32 manifest len][manifest JSON][u32 key len][publisher public key, X.509][u32 sig len][signature][wasm]
 */
class PluginPackage(val manifest: Manifest, val publisherKey: ByteArray, val signature: ByteArray, val wasm: ByteArray) {
    @Serializable
    data class Manifest(
        val id: String,
        val name: String,
        val version: Int,
        val description: String,
        /** SHA-256 of the WebAssembly code, hex. */
        val wasmSha256: String,
    ) {
        /** The ability a phone advertises once it has this plugin installed. */
        val kind get() = "plugin.$id"
    }

    class Invalid(message: String) : Exception(message)

    /** Short publisher fingerprint shown to the user, e.g. "3F9A-12C4-77B0-E2D1". */
    val publisherFingerprint: String get() = fingerprint(publisherKey)

    fun encode(): ByteArray {
        val m = json.encodeToString(Manifest.serializer(), manifest).encodeToByteArray()
        return ByteBuffer.allocate(12 + m.size + publisherKey.size + signature.size + wasm.size)
            .putInt(m.size).put(m).putInt(publisherKey.size).put(publisherKey).putInt(signature.size).put(signature).put(wasm)
            .array()
    }

    /**
     * Checks integrity and signature, and that the publisher is in [trustedFingerprints]. Throws [Invalid] otherwise.
     * Does NOT check the code itself; [WasmPlugin] does that (no imports, exports, memory) before it can run.
     */
    fun verify(trustedFingerprints: Set<String>) {
        checkSignature()
        if (publisherFingerprint !in trustedFingerprints) throw Invalid("publisher $publisherFingerprint is not trusted on this phone")
    }

    /** Integrity and signature only: the code is exactly what this publisher signed. Says nothing about trust. */
    fun checkSignature() {
        if (sha256Hex(wasm) != manifest.wasmSha256) throw Invalid("code does not match its manifest (changed after signing)")
        val key = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publisherKey))
        } catch (e: Exception) {
            throw Invalid("bad publisher key")
        }
        val ok = Signature.getInstance(ALG).run { initVerify(key); update(signedBytes(manifest, wasm)); verify(signature) }
        if (!ok) throw Invalid("signature check failed: altered, or not signed by this publisher")
    }

    companion object {
        private const val ALG = "SHA256withECDSA"
        private val json = Json { ignoreUnknownKeys = true }

        fun newPublisherKeys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

        fun sign(id: String, name: String, version: Int, description: String, wasm: ByteArray, key: PrivateKey, publicKey: PublicKey): PluginPackage {
            val m = Manifest(id, name, version, description, sha256Hex(wasm))
            val sig = Signature.getInstance(ALG).run { initSign(key); update(signedBytes(m, wasm)); sign() }
            return PluginPackage(m, publicKey.encoded, sig, wasm)
        }

        fun decode(b: ByteArray): PluginPackage = try {
            val buf = ByteBuffer.wrap(b)
            fun chunk(): ByteArray {
                val n = buf.int
                require(n in 0..buf.remaining())
                return ByteArray(n).also { buf.get(it) }
            }
            val m = json.decodeFromString(Manifest.serializer(), chunk().decodeToString())
            PluginPackage(m, chunk(), chunk(), ByteArray(buf.remaining()).also { buf.get(it) })
        } catch (e: Exception) {
            throw Invalid("not a plugin package")
        }

        fun fingerprint(publicKey: ByteArray): String =
            sha256Hex(publicKey).take(16).uppercase().chunked(4).joinToString("-")

        /** What is signed: the manifest JSON (as encoded) followed by the code. */
        private fun signedBytes(m: Manifest, wasm: ByteArray) =
            json.encodeToString(Manifest.serializer(), m).encodeToByteArray() + wasm

        fun sha256Hex(b: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}
