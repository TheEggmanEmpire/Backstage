package com.eggman.backstage.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.eggman.backstage.voice.VoskModel
import com.eggman.backstage.voice.VoskModelCatalog
import com.eggman.backstage.voice.WakeWord
import com.eggman.backstage.voice.WakePhrase
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.IOException

/** Speech recognition on the phone. */
interface SpeechEngine {
    /** The downloaded models, the one chosen in Settings first. */
    fun installed(): List<VoskModel>
    /** Loads [model]; throws [IOException] when that fails. */
    fun open(model: VoskModel): Listener

    interface Listener : AutoCloseable {
        /** Hears 16 kHz mono sound; returns the text when a passage ended with it, else null. */
        fun hear(pcm: ByteArray): String?
        /** The text of the last passage. */
        fun finish(): String
    }
}

class VoskEngine(private val context: Context) : SpeechEngine {
    override fun installed(): List<VoskModel> {
        val installer = WakeWord.installer(context)
        val chosen = WakeWord.selectedModel(context)
        return VoskModelCatalog.models.filter(installer::isInstalled).sortedByDescending { it.id == chosen.id }
    }

    override fun open(model: VoskModel): SpeechEngine.Listener {
        val loaded = try {
            Model(WakeWord.installer(context).dir(model).absolutePath)
        } catch (e: Exception) {
            throw IOException("The speech model could not be loaded: ${e.message}", e)
        }
        val recognizer = try {
            Recognizer(loaded, SpeechPcm.RATE.toFloat())
        } catch (e: Exception) {
            loaded.close()
            throw IOException("The speech model could not be started: ${e.message}", e)
        }
        return object : SpeechEngine.Listener {
            override fun hear(pcm: ByteArray): String? =
                if (recognizer.acceptWaveForm(pcm, pcm.size)) WakePhrase.recognizedText(recognizer.result) else null
            override fun finish(): String = WakePhrase.recognizedText(recognizer.finalResult)
            override fun close() {
                recognizer.close()
                loaded.close()
            }
        }
    }
}

/** Decodes the sound of an audio or video file with the phone's own decoders. */
object SpeechDecoder {
    private const val WAIT_US = 10_000L
    /** Rounds without any progress before a broken file is given up (about 20 seconds). */
    private const val MAX_IDLE = 1_000

    /**
     * Hands the first [maxMs] of [file] to [onPcm] as 16 kHz mono sound; [onPcm] may throw to stop. Returns true when the
     * file goes on after that.
     */
    fun decode(file: File, maxMs: Long, onPcm: (ByteArray) -> Unit): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val format = open(extractor, file)
            codec = try {
                MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, null, null, 0); start() }
            } catch (e: Exception) {
                throw IOException("This phone cannot decode the sound of “${file.name}”.", e)
            }
            return pump(extractor, codec, format, maxMs, onPcm)
        } catch (e: MediaCodec.CodecException) {
            throw IOException("The sound of “${file.name}” is damaged.", e)
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private fun open(extractor: MediaExtractor, file: File): MediaFormat {
        try {
            extractor.setDataSource(file.path)
        } catch (e: IOException) {
            throw IOException("“${file.name}” is not an audio or video file this phone can read.", e)
        }
        val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?: throw IOException("“${file.name}” has no sound.")
        extractor.selectTrack(track)
        return extractor.getTrackFormat(track)
    }

    private fun pump(extractor: MediaExtractor, codec: MediaCodec, input: MediaFormat, maxMs: Long, onPcm: (ByteArray) -> Unit): Boolean {
        var pcm = SpeechPcm(input.getInteger(MediaFormat.KEY_SAMPLE_RATE), input.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        var float = false
        val maxBytes = maxMs * SpeechPcm.RATE * 2 / 1000
        var bytes = 0L
        var fed = false
        var idle = 0
        val info = MediaCodec.BufferInfo()
        while (true) {
            idle++
            if (!fed) codec.dequeueInputBuffer(WAIT_US).takeIf { it >= 0 }?.let { i ->
                val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                if (n < 0) {
                    codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    fed = true
                } else {
                    codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                    extractor.advance()
                }
                idle = 0
            }
            when (val o = codec.dequeueOutputBuffer(info, WAIT_US)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let { f ->
                    pcm = SpeechPcm(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    val encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    float = encoding == AudioFormat.ENCODING_PCM_FLOAT
                    if (!float && encoding != AudioFormat.ENCODING_PCM_16BIT) throw IOException("The sound has a format that cannot be transcribed.")
                }
                else -> if (o >= 0) {
                    idle = 0
                    val buffer = codec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder())
                    buffer.position(info.offset).limit(info.offset + info.size)
                    val samples = if (float) buffer.asFloatBuffer().let { b -> ShortArray(b.remaining()) { (b.get() * 32767f).toInt().coerceIn(-32768, 32767).toShort() } }
                        else buffer.asShortBuffer().let { b -> ShortArray(b.remaining()).also { b.get(it) } }
                    codec.releaseOutputBuffer(o, false)
                    val sound = pcm.convert(samples)
                    if (sound.isNotEmpty()) onPcm(sound)
                    bytes += sound.size
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return false
                    if (bytes >= maxBytes) return true
                }
            }
            if (idle > MAX_IDLE) throw IOException("The sound could not be decoded.")
        }
    }
}
