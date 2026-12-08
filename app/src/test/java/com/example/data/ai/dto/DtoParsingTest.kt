package com.example.data.ai.dto
import com.example.core.di.FlexibleStringAdapter
import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test
class DtoParsingTest {
    // Mirror the production Moshi (NetworkModule): codegen adapters only, no
    // KotlinJsonAdapterFactory, so this exercises the adapters shipped in the APK.
    private val moshi: Moshi = Moshi.Builder()
        .add(FlexibleStringAdapter())
        .build()
    private inline fun <reified T> parse(json: String): T =
        requireNotNull(moshi.adapter(T::class.java).fromJson(json)) { "null body" }
    @Test
    fun `follow response boolean ok parses (was Map-String crash)`() {
        val dto = parse<FollowResponseDto>("""{"ok":true}""")
        assertTrue(dto.ok)
    }
    @Test
    fun `comment response with numeric timestamp parses`() {
        val dto = parse<ReelCommentResponseDto>(
            """{"id":"c1","reel_id":"r1","merchant_id":"m1","merchant_name":"A","text":"nice","timestamp":1725620000000}"""
        )
        assertEquals("c1", dto.id)
        assertEquals("nice", dto.text)
    }
    @Test
    fun `analytics report without trend-type-impact parses with defaults (P0 crash)`() {
        val dto = parse<AnalyticsResponseDto>(
            """{"report_type":"WEEKLY","generated_at":1725620000000,"total_products":5,
               "active_products":4,"inactive_products":1,"abandoned_products":0,
               "total_views":100,"total_clicks":10,"total_favorites":3,"avg_ctr":0.1,
               "conversion_rate":0.0,"daily_growth_rate":0.0,"weekly_growth_rate":0.0,
               "monthly_growth_rate":0.0,
               "best_categories":[{"name":"Mode","product_count":3,"total_views":80,"conversion_rate":0.0,"avg_product_score":0.0}],
               "weak_categories":[],"insights":[{"title":"t","description":"d","action_required":false}],
               "health_score":72.0}"""
        )
        assertEquals("stable", dto.best_categories.first().trend)
        assertEquals("INFO", dto.insights.first().type)
        assertEquals("low", dto.insights.first().impact)
    }
    @Test
    fun `reel sync keeps product_id (link used to be lost server-side)`() {
        val dto = parse<ReelSyncDto>(
            """{"id":"r1","product_id":"p1","video_uri":"https://cdn/v.mp4","merchant_id":"m1"}"""
        )
        assertEquals("p1", dto.productId)
    }
    @Test
    fun `missing reel visibility defaults hidden and server response carries moderation state`() {
        val sync = parse<ReelSyncDto>(
            """{"id":"r1","product_id":"p1","video_uri":"https://cdn/v.mp4","merchant_id":"m1"}"""
        )
        assertFalse(sync.isVisible)

        val created = parse<CreateReelResponseDto>(
            """{"id":"r1","moderation_status":"pending","is_visible":false,"video_uri":"https://cdn/v.mp4"}"""
        )
        assertFalse(created.isVisible)
        assertEquals("https://cdn/v.mp4", created.videoUri)
        assertEquals("pending", created.moderationStatus)
    }
    @Test
    fun `server call accepts timestamptz string created_at (was Long crash)`() {
        val dto = parse<ServerCallDto>(
            """{"id":42,"channel":"call_abc","call_type":"video","status":"ringing",
               "caller_id":"u1","callee_id":"u2","created_at":"2026-09-05T12:00:00Z"}"""
        )
        assertEquals(42L, dto.id)
        assertTrue(dto.createdAt?.contains("2026") == true)
    }
    @Test
    fun `notification accepts body-key shape with defaults`() {
        val dto = parse<NotificationResponseDto>(
            """{"id":"n1","title":"T","body":"hello","type":"INFO","is_read":false,"created_at":1725620000000}"""
        )
        assertEquals("hello", dto.displayMessage)
        assertFalse(dto.isRead)
    }
    @Test
    fun `ok + health + verify-email envelopes parse`() {
        assertTrue(parse<OkResponseDto>("""{"ok":true}""").ok)
        assertEquals("ready", parse<HealthResponseDto>("""{"status":"ready","db":"up"}""").status)
        assertTrue(parse<VerifyEmailResponseDto>("""{"ok":true,"verified":true}""").verified)
    }

    @Test
    fun `reel view duplicate response exposes dedupe flag without incrementing by default`() {
        val duplicate = parse<OkResponseDto>(
            """{"deduped":true,"queued":false,"message":"view_already_counted"}"""
        )
        assertTrue(duplicate.deduped)
        assertEquals(false, duplicate.queued)
        assertNull(duplicate.viewsCount)

        val queued = parse<OkResponseDto>(
            """{"deduped":false,"queued":true,"durable":true,"message":"view_count_queued"}"""
        )
        assertFalse(queued.deduped)
        assertEquals(true, queued.queued)
        assertEquals(true, queued.durable)

        val direct = parse<OkResponseDto>(
            """{"deduped":false,"queued":false,"durable":true,"views_count":42}"""
        )
        assertEquals(42, direct.viewsCount)
    }
}
