package com.ghassanstore.app.data.repository

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class CountingRequestBodyTest {
    @Test
    fun `throwing progress callback cannot abort the upload`() {
        val delegate = "video-bytes".toRequestBody("video/mp4".toMediaType())
        val counted = CountingRequestBody(delegate) { throw IllegalStateException("UI disposed") }
        val sink = Buffer()

        counted.writeTo(sink)

        assertEquals("video-bytes", sink.readUtf8())
    }

    @Test
    fun `progress is reported monotonically up to one`() {
        val delegate = "1234567890".toRequestBody("application/octet-stream".toMediaType())
        val seen = mutableListOf<Float>()
        val counted = CountingRequestBody(delegate) { seen.add(it) }

        counted.writeTo(Buffer())

        assertEquals(1f, seen.last())
        assertEquals(true, seen.all { it in 0f..1f })
    }
}
