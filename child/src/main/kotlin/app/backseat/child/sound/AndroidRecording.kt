package app.backseat.child.sound

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import app.backseat.protocol.SoundFormat
import java.io.IOException

/**
 * The phone's microphone, in [SoundFormat]. Opening it turns on Android's microphone indicator. Without
 * the permission for the microphone it throws, like a microphone that is taken. Quiet sounds come out
 * louder than Android recorded them, see [Loudness].
 */
class AndroidRecording : Recording {
    @SuppressLint("MissingPermission")
    private val record = AudioRecord(
        MediaRecorder.AudioSource.MIC,
        SoundFormat.SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        maxOf(
            AudioRecord.getMinBufferSize(SoundFormat.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            SoundFormat.CHUNK_BYTES * BUFFERED_CHUNKS,
        ),
    )
    private val loudness = Loudness()
    private var untilCheck = 0
    private var silenced = false

    init {
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) throw IOException("cannot be opened")
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("does not record")
        } catch (e: Exception) {
            record.release()
            throw e
        }
    }

    /** Blocks for the length of a chunk. */
    override suspend fun read(): ByteArray? {
        val chunk = ByteArray(SoundFormat.CHUNK_BYTES)
        var filled = 0
        while (filled < chunk.size) {
            val read = record.read(chunk, filled, chunk.size - filled)
            if (read <= 0) throw IOException("read failed: $read")
            filled += read
        }
        if (untilCheck-- <= 0) {
            untilCheck = CHECK_EVERY
            silenced = record.activeRecordingConfiguration?.isClientSilenced == true
        }
        return if (silenced) null else loudness.even(chunk)
    }

    override fun close() = record.release()

    private companion object {
        const val BUFFERED_CHUNKS = 8

        /** Asked about twice a second: it is a call to another process. */
        const val CHECK_EVERY = 500 / SoundFormat.CHUNK_MS
    }
}
