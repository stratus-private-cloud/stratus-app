package dev.stratus.core.crypto

import java.security.MessageDigest

internal actual fun fastSha256(): Digest = object : Digest {
    private val sha = MessageDigest.getInstance("SHA-256")
    override fun update(bytes: ByteArray, offset: Int, count: Int) = sha.update(bytes, offset, count)
    override fun digest(): ByteArray = sha.digest()
}
