package io.github.muntashirakon.crypto.spake2

import org.bouncycastle.util.Pack
import java.security.MessageDigest
import java.security.SecureRandom

enum class Spake2Role { Alice, Bob }

class Spake2Context(
    role: Spake2Role,
    myName: ByteArray,
    theirName: ByteArray
) {
    private val alice = role == Spake2Role.Alice
    private val client = (if (alice) myName else theirName).copyOf()
    private val server = (if (alice) theirName else myName).copyOf()
    private val secret = IntArray(8)
    private val mask = IntArray(8)
    private val hash = ByteArray(64)
    private var message: ByteArray? = null
    private var destroyed = false

    fun generateMessage(password: ByteArray): ByteArray =
        generateMessage(password, ByteArray(64).also { SecureRandom().nextBytes(it) })

    @Synchronized
    internal fun generateMessage(password: ByteArray, entropy: ByteArray): ByteArray {
        check(!destroyed && message == null)
        try {
            val sha512 = MessageDigest.getInstance("SHA-512")
            sha512.update(password)
            sha512.digest(hash, 0, hash.size)
            EdwardsPoint.scalar(entropy, password = false).apply {
                copyInto(secret)
                fill(0)
            }
            require(secret.fold(0, Int::or) != 0)
            EdwardsPoint.scalar(hash, password = true).apply {
                copyInto(mask)
                fill(0)
            }
            val local = if (alice) EdwardsPoint.m else EdwardsPoint.n
            val bytes = (EdwardsPoint.base * secret + local * mask).encode()
            message = bytes
            return bytes.copyOf()
        } finally {
            entropy.fill(0)
            if (message == null) destroy()
        }
    }

    @Synchronized
    fun processMessage(peer: ByteArray): ByteArray {
        val own = checkNotNull(message)
        try {
            val remote = if (alice) EdwardsPoint.n else EdwardsPoint.m
            val point = EdwardsPoint.decode(peer)
            val shared = ((point - remote * mask) * secret).encode()
            try {
                require(!MessageDigest.isEqual(shared, IDENTITY))
                val transcript = MessageDigest.getInstance("SHA-512")
                for (field in arrayOf(client, server, if (alice) own else peer, if (alice) peer else own, shared, hash)) {
                    transcript.update(Pack.longToLittleEndian(field.size.toLong()))
                    transcript.update(field)
                }
                return transcript.digest()
            } finally {
                shared.fill(0)
            }
        } finally {
            destroy()
        }
    }

    @Synchronized
    fun destroy() {
        secret.fill(0)
        mask.fill(0)
        hash.fill(0)
        message = null
        destroyed = true
    }

    private companion object {
        val IDENTITY = ByteArray(32).apply { this[0] = 1 }
    }
}
