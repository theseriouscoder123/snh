package dev.snh26.mesh.security

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Key hierarchy (why three levels):
 *  1. pairing code (typed by people)  --PBKDF2 + random per-session salt-->  session key
 *     A new salt every session means old recordings are useless in a new session and no precomputed table helps.
 *  2. session key  --HMAC(both phones' random nonces)-->  link key, unique per phone-to-phone connection
 *     So a frame captured on one link can't be replayed onto another link, or into a later reconnect.
 *  3. link key  -->  AES-256-GCM with nonce = (direction, sequence number)
 *     Gives confidentiality + integrity. The sequence number is never reused (no nonce reuse), and the receiver's
 *     replay window rejects anything it has already accepted. The direction stops a frame being reflected back.
 */
class MeshSecret(private val pairingCode: String) {
    private var cachedSalt: ByteArray? = null
    private var cachedKey: ByteArray? = null

    /** PBKDF2 is deliberately slow; a worker reconnecting to the same session reuses the cached key. */
    fun sessionKey(salt: ByteArray): ByteArray {
        cachedKey?.let { if (cachedSalt.contentEquals(salt)) return it }
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pairingCode.toCharArray(), salt, PBKDF2_ITERATIONS, 256))
            .encoded
        cachedSalt = salt.copyOf()
        cachedKey = key
        return key
    }

    /**
     * Multi-hop: the key for one hop link between two relays, which never got the coordinator's session salt (a phone
     * out of the coordinator's range can't). Same PBKDF2 from the pairing code, salted with both phones' fresh random
     * nonces, so every hop link has its own key and old recordings or precomputed tables don't help. Not cached.
     */
    fun hopLinkKey(initiatorNonce: ByteArray, acceptorNonce: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pairingCode.toCharArray(), "hop".encodeToByteArray() + initiatorNonce + acceptorNonce, PBKDF2_ITERATIONS, 256))
            .encoded

    companion object {
        const val PBKDF2_ITERATIONS = 20_000
        const val NONCE_LEN = 16
        private val random = SecureRandom()
        fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
    }
}

enum class Role(val dir: Byte) { COORDINATOR(1), WORKER(2) }

/**
 * Accepts each sequence number at most once. Messages may arrive slightly out of order (retries, fragments), so
 * instead of "must be greater than the last" it keeps a 64-message window, like IPsec / DTLS.
 */
class ReplayWindow {
    private var top = -1L
    private var seen = 0L // bit i set = (top - i) already accepted

    /** True (and remembers it) if [seq] is new; false for a replay or something older than the window. */
    fun accept(seq: Long): Boolean {
        if (seq < 0) return false
        if (seq > top) {
            val shift = seq - top
            seen = if (shift >= 64) 1L else (seen shl shift.toInt()) or 1L
            top = seq
            return true
        }
        val back = top - seq
        if (back >= 64) return false
        val bit = 1L shl back.toInt()
        if (seen and bit != 0L) return false
        seen = seen or bit
        return true
    }
}

/**
 * One encrypted phone-to-phone link. Wire format of a sealed frame:
 * [direction: 1][sequence: 8][AES-GCM ciphertext + 16-byte tag], with the first 9 bytes as authenticated data.
 */
class SecureLink(sessionKey: ByteArray, val coordinatorNonce: ByteArray, val workerNonce: ByteArray, private val me: Role) {
    private val key = SecretKeySpec(hmac(sessionKey, "link".encodeToByteArray() + coordinatorNonce + workerNonce), "AES")

    /**
     * 4 digits both phones show while the coordinator approves a join. Names are self-declared, so this tells the
     * coordinator's user WHICH physical phone is asking (same idea as Bluetooth's pairing number).
     */
    val verifyCode: String = hmac(sessionKey, "verify".encodeToByteArray() + coordinatorNonce + workerNonce).let {
        val n = ByteBuffer.wrap(it, 0, 4).int.toLong() and 0xffffffffL
        (n % 10_000).toString().padStart(4, '0')
    }

    private var sendSeq = 0L
    private val window = ReplayWindow()
    private val peerDir: Byte = if (me == Role.COORDINATOR) Role.WORKER.dir else Role.COORDINATOR.dir

    fun seal(plain: ByteArray): ByteArray {
        val seq = sendSeq++
        val head = ByteBuffer.allocate(HEAD).put(me.dir).putLong(seq).array()
        val c = Cipher.getInstance(AES_GCM).apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(me.dir, seq)))
            updateAAD(head)
        }
        return head + c.doFinal(plain)
    }

    /** @throws SecurityException for tampering, a wrong key, a reflected frame or a replay. */
    fun open(wire: ByteArray): ByteArray {
        if (wire.size < HEAD + TAG_BITS / 8) throw SecurityException("frame too short")
        val buf = ByteBuffer.wrap(wire)
        val dir = buf.get()
        val seq = buf.long
        if (dir != peerDir) throw SecurityException("wrong direction")
        val plain = try {
            Cipher.getInstance(AES_GCM).run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(dir, seq)))
                updateAAD(wire, 0, HEAD)
                doFinal(wire, HEAD, wire.size - HEAD)
            }
        } catch (e: java.security.GeneralSecurityException) {
            throw SecurityException("decryption failed (wrong pairing code or tampered)")
        }
        // Checked only AFTER authentication, so a forger can't push the window forward with fake sequence numbers.
        if (!window.accept(seq)) throw SecurityException("replayed frame seq=$seq")
        return plain
    }

    private fun nonce(dir: Byte, seq: Long) = ByteBuffer.allocate(12).putInt(dir.toInt()).putLong(seq).array()

    companion object {
        private const val HEAD = 9
        private const val TAG_BITS = 128
        private const val AES_GCM = "AES/GCM/NoPadding"

        fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    }
}

/**
 * The few plaintext messages around the encrypted link. The first byte says which one.
 * OFFER and JOIN carry no secrets (salt and nonces are public by design); a wrong pairing code simply produces a
 * different key, and the coordinator finds out when the encrypted Hello inside JOIN fails to decrypt.
 */
object Wire {
    const val OFFER: Byte = 1  // coordinator -> worker: [salt 16][coordinator nonce 16]
    const val JOIN: Byte = 2   // worker -> coordinator: [worker nonce 16][sealed Hello]
    const val REJECT: Byte = 3 // coordinator -> worker: [reason, UTF-8]. Informational only (unauthenticated).
    const val DATA: Byte = 4   // either way: [sealed frame]

    class Offer(val salt: ByteArray, val nonce: ByteArray)
    class Join(val nonce: ByteArray, val sealedHello: ByteArray)

    fun offer(salt: ByteArray, nonce: ByteArray) = byteArrayOf(OFFER) + salt + nonce
    fun join(nonce: ByteArray, sealedHello: ByteArray) = byteArrayOf(JOIN) + nonce + sealedHello
    fun reject(reason: String) = byteArrayOf(REJECT) + reason.encodeToByteArray()
    fun data(sealed: ByteArray) = byteArrayOf(DATA) + sealed

    private const val N = MeshSecret.NONCE_LEN

    fun parseOffer(b: ByteArray): Offer {
        if (b.size != 1 + 2 * N) throw SecurityException("bad offer")
        return Offer(b.copyOfRange(1, 1 + N), b.copyOfRange(1 + N, 1 + 2 * N))
    }

    fun parseJoin(b: ByteArray): Join {
        if (b.size <= 1 + N) throw SecurityException("bad join")
        return Join(b.copyOfRange(1, 1 + N), b.copyOfRange(1 + N, b.size))
    }

    fun body(b: ByteArray): ByteArray = b.copyOfRange(1, b.size)
}
