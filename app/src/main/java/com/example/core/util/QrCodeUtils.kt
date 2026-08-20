package com.example.core.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * QR helpers:
 *  - generateQrBitmap: turns any text into a QR code Bitmap (zxing).
 *  - buildUserQrValue: the text encoded inside a user's profile QR.
 *  - parseUserQrValue: extracts a user id from a scanned QR text.
 */
object QrCodeUtils {

    const val USER_SCHEME = "ghassanstore://user/"

    /** Value stored inside every user QR: ghassanstore://user/{userId} */
    fun buildUserQrValue(userId: String): String = "$USER_SCHEME${userId.trim()}"

    /**
     * Extracts a user id from a scanned value, or null if it is not a user QR.
     * Accepts: ghassanstore://user/{id}, https://ghassanstore.ma/user/{id},
     * https://api.ghassanstore.ma/user/{id} (with or without trailing slash).
     */
    fun parseUserQrValue(raw: String): String? {
        val trimmed = raw.trim()
        val patterns = listOf(
            "ghassanstore://user/",
            "ghassanstore://u/",
            "https://ghassanstore.ma/user/",
            "https://api.ghassanstore.ma/user/"
        )
        for (prefix in patterns) {
            if (trimmed.startsWith(prefix)) {
                val id = trimmed.removePrefix(prefix).trimEnd('/').trim()
                if (id.isNotBlank() && id.length in 3..128) return id
            }
        }
        return null
    }

    /**
     * Renders a QR code Bitmap (white background, black modules).
     * @param size size in pixels of the square bitmap
     */
    fun generateQrBitmap(content: String, size: Int = 512): Bitmap? {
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