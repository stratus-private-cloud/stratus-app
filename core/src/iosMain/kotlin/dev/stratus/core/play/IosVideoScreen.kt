package dev.stratus.core.play

import dev.stratus.core.net.TrustPolicy
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.duration
import platform.AVFoundation.play
import platform.AVFoundation.seekToTime
import platform.AVKit.AVPlayerViewController
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene

/**
 * The system's own film player, presented over whatever the app is showing:
 * its controls, AirPlay and picture in picture come with it.
 *
 * There is no fallback here, unlike Android: what `AVPlayer` cannot open as a
 * file is what [videoSourceFor] already sends as HLS, which is Apple's own
 * format. And like the music, a certificate only this phone vouches for is
 * refused, since the player fetches with the system's trust.
 */
@OptIn(ExperimentalForeignApi::class)
class IosVideoScreen : VideoScreen {
    override fun show(source: VideoSource, trust: TrustPolicy, left: (positionMs: Long, durationMs: Long?) -> Unit) {
        val url = NSURL.URLWithString(source.url) ?: return
        val top = topmost() ?: return
        AVAudioSession.sharedInstance().apply {
            setCategory(AVAudioSessionCategoryPlayback, null)
            setActive(true, null)
        }
        val item = AVPlayerItem(uRL = url)
        val player = AVPlayer(playerItem = item)
        if (source.startMs > 0) player.seekToTime(CMTimeMakeWithSeconds(source.startMs / 1000.0, 1000))
        // The system's player says nothing when it is swiped away, so where the
        // film is gets noted as it plays. The block holds the item and not the
        // player, which holds the block.
        player.addPeriodicTimeObserverForInterval(CMTimeMakeWithSeconds(NOTED_EVERY, 1000), queue = null) { time ->
            val at = CMTimeGetSeconds(time)
            val length = CMTimeGetSeconds(item.duration)
            if (at.isFinite()) left((at * 1000).toLong(), length.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() })
        }
        val screen = AVPlayerViewController().apply { this.player = player }
        top.presentViewController(screen, animated = true) { player.play() }
    }

    private companion object {
        const val NOTED_EVERY = 10.0
    }

    private fun topmost(): UIViewController? {
        val window = UIApplication.sharedApplication.connectedScenes
            .filterIsInstance<UIWindowScene>()
            .flatMap { scene -> scene.windows.filterIsInstance<UIWindow>() }
            .firstOrNull { it.isKeyWindow() }
        var top = window?.rootViewController
        while (top?.presentedViewController != null) top = top.presentedViewController
        return top
    }
}
