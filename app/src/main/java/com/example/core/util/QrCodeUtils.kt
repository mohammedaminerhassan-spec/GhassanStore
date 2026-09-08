package com.example.core.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.io.FileOutputStream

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

    /**
     * Lightweight barcode generator — QR moraba3 + EAN/CODE128 mostatil b nafs l-khfa (khfif  bzaf)
     * Ykhtar format automatically: numeric 8/12/13 → EAN, else QR
     */
    fun generateBarcodeBitmap(content: String, width: Int = 600, height: Int = 300, format: BarcodeFormat? = null): Bitmap? {
        return try {
            val fmt = format ?: detectFormat(content)
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 2
            )
            val matrix = MultiFormatWriter().encode(content, fmt, width, height, hints)
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    pixels[y * width + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        } catch (_: Exception) {
            // fallback l QR ila format ma msa7ch
            generateQrBitmap(content, minOf(width, height))
        }
    }

    fun detectFormat(content: String): BarcodeFormat {
        val t = content.trim()
        return when {
            t.matches(Regex("^[0-9]{8}$")) -> BarcodeFormat.EAN_8
            t.matches(Regex("^[0-9]{13}$")) -> BarcodeFormat.EAN_13
            t.matches(Regex("^[0-9]{12}$")) -> BarcodeFormat.UPC_A
            t.matches(Regex("^[0-9]+$")) && t.length in 6..20 -> BarcodeFormat.CODE_128
            else -> BarcodeFormat.QR_CODE
        }
    }

    fun formatToString(format: BarcodeFormat?): String = when (format) {
        BarcodeFormat.QR_CODE -> "QR_CODE"
        BarcodeFormat.EAN_13 -> "EAN_13"
        BarcodeFormat.EAN_8 -> "EAN_8"
        BarcodeFormat.UPC_A -> "UPC_A"
        BarcodeFormat.CODE_128 -> "CODE_128"
        BarcodeFormat.CODE_39 -> "CODE_39"
        else -> "QR_CODE"
    }

    fun stringToFormat(s: String): BarcodeFormat = when (s) {
        "EAN_13" -> BarcodeFormat.EAN_13
        "EAN_8" -> BarcodeFormat.EAN_8
        "UPC_A" -> BarcodeFormat.UPC_A
        "CODE_128" -> BarcodeFormat.CODE_128
        "CODE_39" -> BarcodeFormat.CODE_39
        else -> BarcodeFormat.QR_CODE
    }

    /** Y7fd bitmap f cache b khfa — 80KB ghir, bach mayt9elch RAM */
    fun saveBitmapToCache(context: Context, bitmap: Bitmap, prefix: String = "barcode"): String {
        return try {
            val dir = File(context.cacheDir, "barcodes")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "${prefix}_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            Uri.fromFile(file).toString()
        } catch (_: Exception) {
            ""
        }
    }
}