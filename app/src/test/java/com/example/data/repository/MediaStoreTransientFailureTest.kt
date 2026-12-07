package com.example.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStoreTransientFailureTest {
    @Test
    fun `rate limits and server errors are retried via the upload endpoint`() {
        listOf(408, 425, 429, 500, 502, 503, 504).forEach {
            assertTrue("HTTP $it should be transient", MediaStore.isTransientUploadFailure(it))
        }
    }

    @Test
    fun `malformed requests and not-configured are not retried as transient`() {
        listOf(400, 401, 403, 404, 409, 413, 415).forEach {
            assertFalse("HTTP $it should not be transient", MediaStore.isTransientUploadFailure(it))
        }
        // 501 = "object store not configured": it MUST fall back to the upload
        // endpoint (see the doc comment on isTransientUploadFailure), so it is
        // intentionally part of the 5xx transient range.
        assertTrue(MediaStore.isTransientUploadFailure(501))
    }
}
