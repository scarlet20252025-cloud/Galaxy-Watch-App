package com.scarlet.watchagent.link

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Prepares camera / gallery / file picks for upload to the DSH workspace.
 *
 * Images are re-encoded as JPEG (longest edge <= [MAX_IMAGE_EDGE], quality starts at
 * [JPEG_QUALITY]) with EXIF orientation applied, then shrunk until the base64 body
 * stays under ~2 MB. Files are sent verbatim (<= [MAX_FILE_BYTES], no compression).
 * All methods do real I/O and must run off the main thread.
 */
object DshAttachment {
    const val MAX_IMAGE_EDGE = 1600
    const val JPEG_QUALITY = 82
    /** ~2 MB of base64 characters (raw JPEG body is kept <= 1.5 MB). */
    const val MAX_IMAGE_BASE64_CHARS = 2 * 1024 * 1024
    const val MAX_IMAGE_RAW_BYTES = 1_500_000
    const val MAX_FILE_BYTES = 10 * 1024 * 1024

    const val KIND_IMAGE = "image"
    const val KIND_FILE = "file"

    data class Prepared(val name: String, val base64: String, val bytes: Int, val kind: String) {
        val isImage: Boolean get() = kind == KIND_IMAGE
    }

    /** Chat reference inserted in the composer after a successful upload. */
    fun referenceText(prepared: Prepared, finalPath: String): String {
        val path = finalPath.ifBlank { prepared.name }
        val name = path.substringAfterLast('/').ifBlank { prepared.name }
        val label = if (prepared.isImage) "图片" else "文件"
        return "[$label：$name · $path]"
    }

    fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** True when the picked Uri looks like an image (MIME type or file extension). */
    fun isImage(context: Context, uri: Uri): Boolean {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
        if (mime.startsWith("image/")) return true
        val name = runCatching { displayName(context, uri) }.getOrDefault("").lowercase()
        return listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif").any { name.endsWith(it) }
    }

    /** Decode -> EXIF rotate -> scale to <=1600px -> JPEG q82 -> shrink to fit 2MB base64. */
    fun prepareImage(context: Context, uri: Uri, preferredName: String? = null): Prepared {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openOrThrow(context, uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("无法读取图片（不支持的格式或文件已损坏）")

        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        // Keep the decoded bitmap in [1600, 3200) px so the final downscale is crisp.
        while (longest / (sample * 2) >= MAX_IMAGE_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = openOrThrow(context, uri).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw IOException("无法解码图片（可能已损坏或格式不受支持）")
        val oriented = runCatching { applyExif(decoded, readOrientation(context, uri)) }.getOrDefault(decoded)
        val scaled = scaleDown(oriented, MAX_IMAGE_EDGE)
        val flattened = runCatching { flattenTransparency(scaled) }.getOrDefault(scaled)
        val jpeg = compressUnderLimit(flattened)
        val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        if (b64.length > MAX_IMAGE_BASE64_CHARS) throw IOException("图片压缩后仍超过 2MB 上限")

        val fallback = "image_" + timestamp() + ".jpg"
        val rawName = preferredName?.takeIf { it.isNotBlank() } ?: fallback
        val clean = sanitizeName(rawName)
        val name = if (clean.lowercase().endsWith(".jpg") || clean.lowercase().endsWith(".jpeg")) clean
        else clean.substringBeforeLast('.', clean) + ".jpg"
        return Prepared(name, b64, jpeg.size, KIND_IMAGE)
    }

    /** Read a picked file verbatim (<=10 MB); never compressed. */
    fun prepareFile(context: Context, uri: Uri): Prepared {
        val name = sanitizeName(displayName(context, uri))
        val bytes = openOrThrow(context, uri).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_FILE_BYTES) throw IOException("文件超过 10MB 上限，无法上传")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        if (bytes.isEmpty()) throw IOException("文件为空，无法上传")
        if (bytes.size > MAX_FILE_BYTES) throw IOException("文件超过 10MB 上限，无法上传")
        return Prepared(name, Base64.encodeToString(bytes, Base64.NO_WRAP), bytes.size, KIND_FILE)
    }

    /** Display name from ContentResolver (falls back to the Uri tail / timestamp). */
    fun displayName(context: Context, uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: ""
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx)?.let { if (it.isNotBlank()) name = it }
                }
            }
        }
        return name.ifBlank { "file_" + timestamp() }
    }

    /** Relay-safe single file name: no separators / reserved chars, length <= 120. */
    fun sanitizeName(raw: String): String {
        var s = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        s = s.map { ch -> if (ch < ' ' || ch in "<>:\"|?*") '_' else ch }.joinToString("")
        s = s.trimEnd('.', ' ')
        if (s.isEmpty() || s == "." || s == "..") s = "file_" + timestamp()
        if (s.length > 120) {
            val dot = s.lastIndexOf('.')
            s = if (dot > 0 && s.length - dot <= 12) s.take(120 - (s.length - dot)) + s.substring(dot) else s.take(120)
        }
        return s
    }

    // ------------------------------------------------------------ internals

    private fun openOrThrow(context: Context, uri: Uri) =
        context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选内容")

    /** JPEG has no alpha: paint transparent pixels onto white instead of black. */
    private fun flattenTransparency(src: Bitmap): Bitmap {
        if (!src.hasAlpha()) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun scaleDown(src: Bitmap, maxEdge: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxEdge) return src
        val ratio = maxEdge.toFloat() / longest
        val w = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (src.height * ratio).roundToInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(src, w, h, true) }.getOrDefault(src)
    }

    /** Try q82 at 1600px first; shrink quality then edge until the body fits 1.5 MB. */
    private fun compressUnderLimit(source: Bitmap): ByteArray {
        val attempts = listOf(
            1600 to 82, 1600 to 74, 1600 to 66,
            1400 to 78, 1400 to 70,
            1280 to 76, 1280 to 68,
            1024 to 74, 1024 to 64,
            800 to 70, 640 to 64, 512 to 60,
        )
        var last = ByteArray(0)
        for ((edge, quality) in attempts) {
            val candidate = scaleDown(source, edge)
            val out = ByteArrayOutputStream()
            candidate.compress(Bitmap.CompressFormat.JPEG, quality, out)
            last = out.toByteArray()
            if (last.size <= MAX_IMAGE_RAW_BYTES) return last
        }
        if (last.size > MAX_IMAGE_RAW_BYTES) throw IOException("图片压缩后仍超过 2MB 上限，请换一张更小的图片")
        return last
    }

    private fun readOrientation(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExif(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                m.setRotate(180f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.setRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.setRotate(270f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(270f)
            else -> return src
        }
        return runCatching { Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true) }.getOrDefault(src)
    }
}
