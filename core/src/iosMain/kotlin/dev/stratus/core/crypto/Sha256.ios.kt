package dev.stratus.core.crypto

// Freeing space runs on Android alone, so CommonCrypto is not worth its
// cinterop here.
internal actual fun fastSha256(): Digest = Sha256()
