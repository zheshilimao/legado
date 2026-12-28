package io.legado.app.help.exoplayer

import android.annotation.SuppressLint
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import kotlin.math.min


@SuppressLint("UnsafeOptInUsageError")
class InputStreamDataSource(private val supplier: () -> InputStream) : BaseDataSource(false) {
    private var dataSpec: DataSpec? = null
    private var bytesRemaining: Long = 0
    private var inputStream: InputStream? = null
    private var opened = false

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        if (opened) close()
        this.dataSpec = dataSpec
        transferInitializing(dataSpec)

        var stream: InputStream? = null
        try {
            stream = supplier.invoke()
            skipFully(stream, dataSpec.position)
        } catch (error: Throwable) {
            runCatching { stream?.close() }
            throw error
        }
        inputStream = stream
        bytesRemaining = dataSpec.length
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    private fun skipFully(input: InputStream, position: Long) {
        var remaining = position
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            if (input.read() == -1) {
                throw EOFException("InputStream ended before requested position $position")
            }
            remaining--
        }
    }

    override fun getUri(): Uri? = dataSpec?.uri

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (readLength == 0) {
            return 0
        }
        val stream = inputStream ?: throw IOException("DataSource is not open")
        if (bytesRemaining == 0L) {
            return C.RESULT_END_OF_INPUT
        }
        val bytesToRead =
            if (bytesRemaining == C.LENGTH_UNSET.toLong()) readLength
            else min(bytesRemaining, readLength.toLong()).toInt()

        val bytesRead = stream.read(buffer, offset, bytesToRead)

        if (bytesRead == -1) {
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                // End of stream reached having not read sufficient data.
                throw EOFException()
            }
            return C.RESULT_END_OF_INPUT
        }

        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= bytesRead.toLong()
            bytesTransferred(bytesRead)
        }

        return bytesRead
    }

    @Throws(IOException::class)
    override fun close() {
        val stream = inputStream
        inputStream = null
        if (!opened) {
            runCatching { stream?.close() }
            return
        }
        try {
            stream?.close()
        } finally {
            opened = false
            transferEnded()
        }
    }
}
