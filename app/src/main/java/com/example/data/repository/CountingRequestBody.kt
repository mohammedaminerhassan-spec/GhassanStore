package com.example.data.repository

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer

/**
 * P0 FIX: real upload progress — wraps a delegate RequestBody and reports
 * bytes written via [onProgress] (0f..1f). Used by ShopRepository.uploadMedia
 * so ReelEditor/Chat can drive UI from OkHttp instead of fake 0.2/0.5/0.8 stages.
 */
class CountingRequestBody(
    private val delegate: RequestBody,
    private val onProgress: (Float) -> Unit
) : RequestBody() {

    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = try {
        delegate.contentLength()
    } catch (_: Exception) {
        -1L
    }

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength()
        var bytesWritten = 0L
        val countingSink = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                bytesWritten += byteCount
                if (total > 0) {
                    onProgress((bytesWritten.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                }
            }
        }
        val buffered = countingSink.buffer()
        delegate.writeTo(buffered)
        buffered.flush()
    }
}
