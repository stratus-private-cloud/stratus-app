package dev.stratus.core.backup

import dev.stratus.core.net.originOf
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod

/**
 * The small half of tus: starting an upload and asking where it got to.
 *
 * Out here because **two transports need the same answers and must not grow
 * two ideas of what tus is** (stratus-app#20). The in-process one does the
 * whole protocol itself; the background one does these two and hands the body
 * to the system, which cannot answer where it was asked.
 *
 * That the split falls here is not a coincidence. `TusTransport.append` was
 * already written to send *everything that is left in one request*, so there
 * was never any chunking to take apart: the control plane is these two
 * requests, and the bytes are the third.
 */
class TusProtocol(private val http: HttpClient, val endpoint: String) {

    /** Creates the upload and answers where it lives, or null if the server refused. */
    suspend fun begin(target: UploadTarget): String? {
        val response = http.request(endpoint) {
            method = HttpMethod.Post
            header(VERSION_HEADER, VERSION)
            header("Upload-Length", target.size.toString())
            // The destination is a path, and its folder has to exist -- which is
            // why the queue makes the month's directory before every attempt.
            header("Upload-Metadata", metadataOf(target))
        }
        if (response.status.value != 201) return null
        return response.headers[HttpHeaders.Location]?.let(::absolute)
    }

    /**
     * Where the server says it got to.
     *
     * Only a 404 or a 410 is an upload that is gone. Anything else refused is
     * a server that could not say, and reading that as gone began again an
     * upload the next `HEAD` would have finished (stratus-app#298).
     */
    suspend fun offsetOf(handle: String): Reached {
        val response = http.request(handle) {
            method = HttpMethod.Head
            header(VERSION_HEADER, VERSION)
        }
        val status = response.status.value
        if (status == 404 || status == 410) return Reached.Gone
        if (status !in 200..299) return Reached.Refused(status)
        return response.headers[UPLOAD_OFFSET]?.toLongOrNull()?.let { Reached.At(it) } ?: Reached.Refused(status)
    }

    /**
     * Where the next byte goes, or what the upload already came to: the
     * steps before any body is sent, once for both transports
     * (stratus-app#325). The in-process one and the background one each
     * wrote them out, and the second copy is the one no test here reaches.
     *
     * The server is asked where it is and never assumed: a client can believe
     * it is somewhere the server does not agree with. [held] is asked again
     * for an upload tus no longer answers for, and not taken from an earlier
     * answer -- a `HEAD` is where a server finishes what its `PATCH` could not.
     */
    suspend fun start(target: UploadTarget, resume: Resume?, held: suspend (UploadTarget) -> Held): Start {
        val handle = resume?.handle
            ?: return begin(target)?.let { Start.From(it, 0, fresh = true) }
                ?: Start.Over(UploadOutcome.Failed(FailureKind.Transient, "the server would not start the upload"))
        return when (val reached = offsetOf(handle)) {
            Reached.Gone -> Start.Over(settled(held(target)))
            is Reached.Refused -> Start.Over(reached.failed())
            is Reached.At -> if (reached.offset >= target.size) {
                Start.Over(settled(held(target)))
            } else {
                Start.From(handle, reached.offset, fresh = false)
            }
        }
    }

    sealed interface Start {
        /** Send from [offset] to [handle]; [fresh] for an upload just created, which the row has not heard of. */
        data class From(val handle: String, val offset: Long, val fresh: Boolean) : Start

        /** Nothing to send: it is there, gone, or could not be asked. */
        data class Over(val outcome: UploadOutcome) : Start
    }

    /** A `Location` may be a path; everything after it has to be absolute. */
    fun absolute(location: String): String =
        if (location.startsWith("http")) location else originOf(endpoint) + location

    sealed interface Reached {
        data class At(val offset: Long) : Reached
        data object Gone : Reached
        data class Refused(val status: Int) : Reached {
            fun failed() = UploadOutcome.Failed(kindOf(status), "tus answered $status")
        }
    }

    companion object {
        const val VERSION_HEADER = "Tus-Resumable"
        const val VERSION = "1.0.0"
        const val UPLOAD_OFFSET = "Upload-Offset"
        const val OFFSET_OCTET_STREAM = "application/offset+octet-stream"

        /** Rejected credentials do not improve by being asked again. */
        fun kindOf(status: Int) =
            if (status == 401 || status == 403) FailureKind.Permanent else FailureKind.Transient
    }
}
