package com.example.data.ai.remote
import com.example.data.ai.dto.ContentModerationResponseDto
import com.example.data.ai.dto.ImageAnalysisResponseDto
import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
interface AiContentModerationService {
    @POST("api/v1/ai/moderate-content")
    suspend fun moderateContent(@Body request: ContentModerationRequest): Response<ContentModerationResponseDto>
    @POST("api/v1/ai/analyze-images")
    suspend fun analyzeProductImages(@Body request: ImageAnalysisRequest): Response<ImageAnalysisResponseDto>
}
@JsonClass(generateAdapter = true)
data class ContentModerationRequest(
    val title: String,
    val category: String,
    val description: String,
    val video_url: String?
)
@JsonClass(generateAdapter = true)
data class ImageAnalysisRequest(
    val image_urls: List<String>,
    val title: String,
    val description: String
)
