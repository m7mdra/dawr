package dawr.core

import java.security.MessageDigest
import java.security.SecureRandom

/** The id of a lease or a ticket with its secret suffix, such as `7-k3f9x2mq`. Only the holder knows the suffix. */
class HolderKey(val id: Long, val secret: String?) {
    override fun toString() = if (secret == null) "$id" else "$id-$secret"

    companion object {
        // Without letters and digits that look alike.
        private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
        private const val LENGTH = 8
        private val pattern = Regex("(\\d+)(?:-([A-Za-z0-9]+))?")
        private val keyInText = Regex("(?<![A-Za-z0-9-])\\d+-[$ALPHABET]{$LENGTH}(?![A-Za-z0-9-])")
        private val random = SecureRandom()

        /** Null when [text] is not such an id. */
        fun parse(text: String): HolderKey? {
            val (id, secret) = pattern.matchEntire(text)?.destructured ?: return null
            return id.toLongOrNull()?.let { HolderKey(it, secret.ifEmpty { null }) }
        }

        /** Every id with a suffix in a command line. */
        fun findIn(command: String): List<HolderKey> =
            keyInText.findAll(command).mapNotNull { parse(it.value) }.distinctBy { "$it" }.toList()

        internal fun newSecret() = String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })

        internal fun hash(secret: String) =
            MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray()).toHexString()
    }
}

class NotHolderException(message: String) : Exception(message)

/** True when the key has the secret that [hash] was made from. */
internal fun HolderKey.opens(hash: String?) =
    secret != null && hash != null && MessageDigest.isEqual(HolderKey.hash(secret).encodeToByteArray(), hash.encodeToByteArray())

/** Throws unless the key has the secret that [hash] was made from. [what] names the thing in the message. */
internal fun HolderKey.check(what: String, hash: String?) {
    if (secret == null) throw NotHolderException("Not the holder of $what $id: the suffix is missing.")
    if (!opens(hash)) throw NotHolderException("Not the holder of $what $id: the suffix is wrong.")
}
