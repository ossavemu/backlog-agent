package dev.ossavemu.backlog.server

import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.exif.ExifIFD0Directory
import dev.ossavemu.backlog.core.CompiledImage
import dev.ossavemu.backlog.core.ImageCompiler
import dev.ossavemu.backlog.core.ImageSpec
import dev.ossavemu.backlog.core.ImageUpload
import dev.ossavemu.backlog.core.TaskSourceException
import dev.ossavemu.backlog.core.compiledName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The hub's photo pipeline (see [ImageSpec]). Decoding goes through ImageIO with the TwelveMonkeys
 * plugins (JPEG incl. CMYK, PNG, WebP, GIF, BMP). Pixels are re-encoded from scratch, so nothing
 * of the original file survives but the picture: no EXIF, no GPS, no embedded thumbnails.
 */
class JvmImageCompiler : ImageCompiler {
    init {
        ImageIO.scanForPlugins()
        ImageIO.setUseCache(false)
    }

    override suspend fun compile(upload: ImageUpload): CompiledImage = withContext(Dispatchers.Default) { compileNow(upload) }

    fun compileNow(upload: ImageUpload): CompiledImage {
        val bytes = upload.bytes
        if (bytes.isEmpty()) throw TaskSourceException("La foto está vacía")
        if (bytes.size > ImageSpec.MAX_UPLOAD_BYTES) throw TaskSourceException("La foto pesa más de 25 MB")
        val decoded = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()
            ?: throw TaskSourceException("No pude leer la imagen (${upload.mime}). Usa JPEG, PNG, WebP o GIF.")
        val image = oriented(decoded, orientation(bytes))
        val transparent = image.colorModel.hasAlpha() && hasTransparency(image)
        val fitted = fit(image, ImageSpec.MAX_SIDE)

        // Lossless for screenshots and graphics (PNG in, or real transparency); JPEG for photos.
        // An opaque PNG that is really a photo compresses badly losslessly: when it comes out more
        // than PNG_OVER_JPEG times the JPEG, the JPEG wins (same look at quality 92, a fraction of the size).
        var mime = if (transparent || upload.mime == ImageSpec.PNG) ImageSpec.PNG else ImageSpec.JPEG
        var data = encode(fitted, mime, ImageSpec.JPEG_QUALITY, transparent)
        if (mime == ImageSpec.PNG && !transparent) {
            val jpeg = encode(fitted, ImageSpec.JPEG, ImageSpec.JPEG_QUALITY, transparent = false)
            if (data.size > jpeg.size * PNG_OVER_JPEG) {
                mime = ImageSpec.JPEG
                data = jpeg
            }
        }
        val thumb = encode(fit(image, ImageSpec.THUMB_SIDE), ImageSpec.JPEG, ImageSpec.THUMB_QUALITY, transparent = false)
        return CompiledImage(compiledName(upload.filename, mime), mime, fitted.width, fitted.height, data, thumb, ImageSpec.JPEG)
    }

    /** EXIF orientation 1..8 (1 when absent or unreadable). */
    private fun orientation(bytes: ByteArray): Int = runCatching {
        ImageMetadataReader.readMetadata(ByteArrayInputStream(bytes))
            .getFirstDirectoryOfType(ExifIFD0Directory::class.java)
            ?.takeIf { it.containsTag(ExifIFD0Directory.TAG_ORIENTATION) }
            ?.getInt(ExifIFD0Directory.TAG_ORIENTATION)
    }.getOrNull()?.takeIf { it in 1..8 } ?: 1

    /** The picture as it should be seen: rotated/flipped per EXIF, in ARGB. */
    private fun oriented(src: BufferedImage, o: Int): BufferedImage {
        val w = src.width
        val h = src.height
        val pixels = src.getRGB(0, 0, w, h, null, 0, w)
        val swap = o >= 5
        val ow = if (swap) h else w
        val oh = if (swap) w else h
        val out = IntArray(ow * oh)
        for (y in 0 until oh) {
            for (x in 0 until ow) {
                val (sx, sy) = when (o) {
                    2 -> (w - 1 - x) to y
                    3 -> (w - 1 - x) to (h - 1 - y)
                    4 -> x to (h - 1 - y)
                    5 -> y to x
                    6 -> y to (h - 1 - x)
                    7 -> (w - 1 - y) to (h - 1 - x)
                    8 -> (w - 1 - y) to x
                    else -> x to y
                }
                out[y * ow + x] = pixels[sy * w + sx]
            }
        }
        return BufferedImage(ow, oh, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, ow, oh, out, 0, ow) }
    }

    private fun hasTransparency(img: BufferedImage): Boolean {
        val row = IntArray(img.width)
        for (y in 0 until img.height) {
            img.getRGB(0, y, img.width, 1, row, 0, img.width)
            if (row.any { (it ushr 24) != 0xFF }) return true
        }
        return false
    }

    /**
     * Scales so the longest side is at most [maxSide]. Halves step by step and finishes with
     * bicubic: a single big jump would alias fine detail (text, hair, fabric).
     */
    private fun fit(src: BufferedImage, maxSide: Int): BufferedImage {
        val longest = max(src.width, src.height)
        if (longest <= maxSide) return src
        val scale = maxSide.toDouble() / longest
        val tw = (src.width * scale).roundToInt().coerceAtLeast(1)
        val th = (src.height * scale).roundToInt().coerceAtLeast(1)
        var img = src
        var w = src.width
        var h = src.height
        while (w / 2 >= tw && h / 2 >= th) {
            w /= 2
            h /= 2
            img = draw(img, w, h)
        }
        return if (w == tw && h == th) img else draw(img, tw, th)
    }

    private fun draw(src: BufferedImage, w: Int, h: Int): BufferedImage =
        BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { dst ->
            dst.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY)
                drawImage(src, 0, 0, w, h, null)
                dispose()
            }
        }

    private fun encode(img: BufferedImage, mime: String, quality: Float, transparent: Boolean): ByteArray {
        // Opaque pictures drop the alpha channel: a quarter less to store, nothing lost.
        // (JPEG has no alpha at all: transparency is flattened onto white, like a page.)
        val pixels = if (mime == ImageSpec.PNG && transparent) img else flatten(img)
        return if (mime == ImageSpec.PNG) {
            write(pixels, "png") { if (canWriteCompressed()) { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = 0f } }
        } else {
            write(pixels, "jpeg") {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = quality
                progressiveMode = ImageWriteParam.MODE_DEFAULT
            }
        }
    }

    private fun flatten(img: BufferedImage): BufferedImage {
        val rgb = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        rgb.createGraphics().apply {
            color = Color.WHITE
            fillRect(0, 0, img.width, img.height)
            drawImage(img, 0, 0, null)
            dispose()
        }
        return rgb
    }

    /** Encodes with the format's writer; [tune] sets compression (quality 0 = smallest PNG). */
    private fun write(img: BufferedImage, format: String, tune: ImageWriteParam.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName(format).next()
        try {
            ImageIO.createImageOutputStream(out).use { stream ->
                writer.output = stream
                writer.write(null, IIOImage(img, null, null), writer.defaultWriteParam.apply(tune))
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }

    private companion object {
        /** An opaque PNG this many times its JPEG is a photo, not a screenshot. */
        const val PNG_OVER_JPEG = 3
    }
}
