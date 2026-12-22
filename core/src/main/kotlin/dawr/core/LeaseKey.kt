package dawr.core

import java.security.MessageDigest
import java.security.SecureRandom

/** A lease id with its secret suffix, such as `7-k3f9x2mq`. Only the holder knows the suffix. */
class LeaseKey(val id: Long, val secret: String?) {
    override fun toString() = if (secret == null) "$id" else "$id-$secret"

    companion object {
        // Without letters and digits that look alike.
        private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
        private const val LENGTH = 8
        private val pattern = Regex("(\\d+)(?:-([A-Za-z0-9]+))?")
        private val random = SecureRandom()

        /** Null when [text] is not a lease id. */
        fun parse(text: String): LeaseKey? {
            val (id, secret) = pattern.matchEntire(text)?.destructured ?: return null
            return id.toLongOrNull()?.let { LeaseKey(it, secret.ifEmpty { null }) }
        }

        internal fun newSecret() = String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })

        internal fun hash(secret: String) =
            MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray()).toHexString()
    }
}
