package app.luna.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Has a player say where it is every 10 ms around a mix and while the audio check watches. The rest of the time Media3
 * saves battery by sleeping for up to a quarter of a second, but then volumes move in steps and two players can't be
 * lined up closely. That can only be turned off for a player's whole life, so this asks to be woken instead.
 */
@OptIn(UnstableApi::class)
class FineRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) {
        out += object : MediaCodecAudioRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink) {
            override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long, isOnBufferAvailableListenerRegistered: Boolean): Long {
                val usual = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs, isOnBufferAvailableListenerRegistered)
                return if (state == Renderer.STATE_STARTED && (blending || Settings.now.value.checkAudio)) minOf(usual, 10_000) else usual
            }
        }
    }

    companion object {
        /** From shortly before a mix until it is over. Read on the players' own threads. */
        @Volatile
        var blending = false
    }
}
