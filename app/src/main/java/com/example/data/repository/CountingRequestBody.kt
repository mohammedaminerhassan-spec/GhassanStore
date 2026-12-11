package com.example.data.repository
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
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
        // M-12: throttle callbacks to >=100ms apart or >=1% progress (the
        // final 1.0 always emits). Raw per-buffer callbacks flooded Compose.
        var lastEmitMs = 0L
        var lastPct = -1
        val countingSink = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                bytesWritten += byteCount
                if (total > 0) {
                    val pct = (((bytesWritten.toFloat() / total.toFloat()) * 100f).toInt()).coerceIn(0, 100)
                    val now = System.currentTimeMillis()
                    if (pct >= 100 || pct != lastPct && (pct - lastPct >= 1) && now - lastEmitMs >= 100L) {
                        lastPct = pct
                        lastEmitMs = now
                        // The callback usually updates Compose state. If the UI was
                        // disposed mid-upload (or a collector throws), the exception
                        // used to unwind writeTo() and abort the whole upload.
                        // Reporting progress is best effort; the bytes still go out.
                        runCatching {
                            onProgress((bytesWritten.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
        }
        val buffered = countingSink.buffer()
        delegate.writeTo(buffered)
        buffered.flush()
    }
}
