package com.example.core.util
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
object QrCodeUtils {
    // F-59: encoding + a size×size bitmap allocation/loop is CPU work —
    // suspends on IO instead of running on the caller's (usually main)
    // thread. Caller (ProductDetailsScreen, shard I) must wrap in
    // remember/produceState: `val bmp by produceState(qrValue) { value = generateQrBitmap(qrValue, 600) }`.
    suspend fun generateQrBitmap(content: String, size: Int = 512): Bitmap? =
        withContext(Dispatchers.IO) { generateQrBitmapBlocking(content, size) }
    private fun generateQrBitmapBlocking(content: String, size: Int = 512): Bitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 2
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
            val pixels = IntArray(size * size)
            for (y in 0 until size) {
                for (x in 0 until size) {
                    pixels[y * size + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, size, 0, 0, size, size)
            }
        } catch (_: Exception) {
            null
        }
    }
}
