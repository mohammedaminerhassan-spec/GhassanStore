package com.example.data.ai.remote
import com.example.data.ai.dto.ContentModerationResponseDto
import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
interface AiContentModerationService {
    @POST("api/v1/ai/moderate-content")
    suspend fun moderateContent(@Body request: ContentModerationRequest): Response<ContentModerationResponseDto>
}
@JsonClass(generateAdapter = true)
data class ContentModerationRequest(
    val title: String,
    val category: String,
    val description: String,
    val video_url: String?
)
