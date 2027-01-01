package dev.stratus.core.backup

import dev.stratus.core.net.asTransfer
import dev.stratus.core.net.originOf
import dev.stratus.core.net.sourceBody
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.io.RawSource

/**
 * Resumable upload over tus, the negotiated upgrade to a plain `PUT`.
 *
 * `PUT` is all or nothing: a four-gigabyte video on a mobile connection restarts
 * from zero on every drop, forever. This is the difference between a backup that
 * finishes and one that does not.
 *
 * Written against a real server rather than the specification alone, and three
 * of its answers decide the shape below:
 *
 * - **There is no "finish".** The file appears when the upload is as long as it
 *   said it would be, so a `PATCH` answered with `offset == size` is done. A
 *   later `HEAD` is not: it answers 404 for an upload that finished, and the
 *   full offset for one whose last step failed, so there the path is asked
 *   ([settled], stratus-app#298).
 * - **A `PATCH` at the wrong offset is a 409**, which is exactly what a retry
 *   after a timeout produces. So resuming asks the server where it got to and
 *   never trusts what was recorded locally.
 * - **An upload expires after twelve hours**, which also surfaces as a 404 and is
 *   handled by the same path: begin again.
 */
class TusTransport(
    private val http: HttpClient,
    private val endpoint: String,
    /** Whether the file is there, which tus itself does not report, asked only when an upload is picked up again. */
    private val held: suspend (UploadTarget) -> Held,
) : Transport {

    // The same two requests the background transport makes, so neither can
    // grow its own idea of what tus is (stratus-app#20).
    private val tus = TusProtocol(http, endpoint)

    override val resumable = true

    override suspend fun send(
        target: UploadTarget,
        resume: Resume?,
        body: UploadBody,
        begun: suspend (Resume) -> Unit,
    ): UploadOutcome = try {
        val existing = resume?.handle
        if (existing == null) {
            tus.begin(target)?.let { handle ->
                begun(Resume(handle, 0))
                append(target, handle, 0, body)
            } ?: UploadOutcome.Failed(FailureKind.Transient, "the server would not start the upload")
        } else {
            when (val reached = tus.offsetOf(existing)) {
                TusProtocol.Reached.Gone -> settled(held(target))
                is TusProtocol.Reached.Refused -> reached.failed()
                is TusProtocol.Reached.At -> if (reached.offset >= target.size) {
                    settled(held(target))
                } else {
                    append(target, existing, reached.offset, body)
                }
            }
        }
    } catch (e: CancellationException) {
        // The system stopping the pass, which is not a failure of the file and
        // must not be turned into one: what has to survive it is in the row
        // already, put there by `begun`.
        throw e
    } catch (e: Exception) {
        UploadOutcome.Failed(FailureKind.Transient, e.message ?: "no detail")
    }

    /** Creates the upload and returns where to send it, from the `Location`. */
    /**
     * Sends everything that is left in one request.
     *
     * Not chunked: if it stops at three point nine gigabytes the server has
     * three point nine gigabytes and a `HEAD` will say so. Splitting it here
     * would add client-side state that can disagree with the server, which is
     * the one thing this protocol exists to avoid.
     */
    private suspend fun append(
        target: UploadTarget,
        handle: String,
        from: Long,
        body: UploadBody,
    ): UploadOutcome {
        val response = try {
            http.request(handle) {
                method = HttpMethod.Patch
                asTransfer()
                header(TusProtocol.VERSION_HEADER, TusProtocol.VERSION)
                header(TusProtocol.UPLOAD_OFFSET, from.toString())
                header(HttpHeaders.ContentType, TusProtocol.OFFSET_OCTET_STREAM)
                setBody(sourceBody(target.size - from, body.open(from)))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The connection went halfway through, which is the whole case tus
            // is here for. The handle is what the next pass needs to ask where
            // the server got to; thrown away with the exception, it was a new
            // upload from byte zero every time (stratus-app#78).
            return UploadOutcome.Interrupted(Resume(handle, from))
        }

        // A conflict means the server is somewhere else than we thought, which a
        // timed-out retry produces. Ask rather than argue.
        if (response.status.value == 409) {
            val at = (tus.offsetOf(handle) as? TusProtocol.Reached.At)?.offset ?: 0
            return UploadOutcome.Interrupted(Resume(handle, at))
        }
        if (!response.status.isTus()) {
            return UploadOutcome.Failed(TusProtocol.kindOf(response.status.value), "tus answered ${response.status.value}")
        }

        val reached = response.headers[TusProtocol.UPLOAD_OFFSET]?.toLongOrNull() ?: from
        return if (reached >= target.size) {
            // The server's own word that it finished. The path used to be
            // asked about as well, for an ETag nothing reads: a round trip
            // per file, fifty thousand on a first backup (stratus-app#316).
            UploadOutcome.Done(null)
        } else {
            UploadOutcome.Interrupted(Resume(handle, reached))
        }
    }

    private fun io.ktor.http.HttpStatusCode.isTus() = value in 200..299
}

/**
 * Whether this server speaks tus, and where.
 *
 * Asked with the protocol's own `OPTIONS`, so nothing here is specific to
 * Stratus: any tus server answers with `Tus-Resumable`. Asked once per pass
 * rather than remembered, because a server that gains tus tomorrow should be
 * used tomorrow, with nothing to invalidate.
 */
suspend fun negotiateTus(http: HttpClient, baseUrl: String): String? {
    val endpoint = originOf(baseUrl) + "/tus/"
    return try {
        val response: HttpResponse = http.request(endpoint) { method = HttpMethod.Options }
        if (response.headers["Tus-Resumable"] != null) endpoint else null
    } catch (_: Exception) {
        null
    }
}

@OptIn(ExperimentalEncodingApi::class)
internal fun metadataOf(target: UploadTarget): String = buildList {
    add("filename " + Base64.encode(target.path.trimStart('/').encodeToByteArray()))
    target.contentType?.let { add("filetype " + Base64.encode(it.encodeToByteArray())) }
}.joinToString(",")
