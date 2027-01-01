package dev.stratus.core.share

import dev.stratus.core.dav.DavResource
import io.ktor.util.date.getTimeMillis

/**
 * Where a link goes once it exists: the system's own sharing sheet.
 *
 * An interface for the usual reason -- it is `ACTION_SEND` on one platform and
 * `UIActivityViewController` on the other, and neither belongs in shared code.
 * It decides nothing: it is handed a finished link and a name to label it with.
 */
interface LinkSharing {
    suspend fun offer(link: String, name: String)
}

/** Minting a link and handing it on, which is the whole of the feature. */
class Sharing(
    private val links: ShareLinks,
    private val sheet: LinkSharing,
    private val support: LinkSupport,
    private val now: () -> Long = { getTimeMillis() / 1000 },
) {
    /** Whether this is worth offering at all, after what a server has answered. */
    val offered: Boolean get() = support.offered

    /** Anything but [LinkAnswer.Honoured] leaves the sheet closed, and is worth saying. */
    suspend fun offer(target: DavResource, life: ShareLife): LinkAnswer {
        // Signed where the file really is, as a cast is: a film in the
        // timeline is listed under `videos/`, where nothing can be signed
        // (stratus-app#332). A path with no such address is refused here
        // rather than by a round trip that would come back saying the same.
        links.key.load()
        val path = target.source ?: target.path
        var link = links.link(path, target.isDirectory, life, now()) ?: return LinkAnswer.Refused
        var answer = support.honours(link)
        // A refusal may be about the key and not the link: a server whose
        // database was started over signs with a new one. Asked for again,
        // once, before the no is believed.
        if (answer == LinkAnswer.Refused && links.key.renew()) {
            link = links.link(path, target.isDirectory, life, now()) ?: return LinkAnswer.Refused
            answer = support.honours(link)
        }
        if (answer == LinkAnswer.Honoured) sheet.offer(link, target.name)
        return answer
    }

    /**
     * A link to put beside a file being sent, or null where it would not
     * open. Signed by `source` where there is one, as a cast is, so a
     * photograph sent from the timeline has one too.
     */
    suspend fun linkFor(target: DavResource, life: ShareLife): String? {
        if (!offered) return null
        links.key.load()
        val link = links.link(target.source ?: target.path, target.isDirectory, life, now()) ?: return null
        return link.takeIf { support.honours(it) == LinkAnswer.Honoured }
    }
}
