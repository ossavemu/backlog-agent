package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.ImageSpec
import dev.ossavemu.backlog.core.ImageUpload
import dev.ossavemu.backlog.core.TaskSourceException
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JvmImageCompilerTest {
    private val compiler = JvmImageCompiler()

    /** A smooth photo-like gradient with some detail, so JPEG has real work to do. */
    private fun photo(w: Int, h: Int, type: Int = BufferedImage.TYPE_INT_RGB) = BufferedImage(w, h, type).apply {
        for (y in 0 until h) for (x in 0 until w) {
            val r = (x * 255 / w)
            val g = (y * 255 / h)
            val b = ((x + y) / 7 % 2) * 60 + 100
            setRGB(x, y, Color(r, g, b).rgb)
        }
    }

    /** A UI-like screenshot: flat areas and sharp text-like edges. */
    private fun screenshot(w: Int, h: Int) = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).apply {
        for (y in 0 until h) for (x in 0 until w) {
            val band = (y / 120) % 3
            val text = (y % 120 in 40..60) && (x / 9 % 3 == 0)
            setRGB(x, y, if (text) 0xFF1D1D1F.toInt() else intArrayOf(0xFFF5F5F7.toInt(), 0xFFE8E8ED.toInt(), 0xFFFFFFFF.toInt())[band])
        }
    }

    private fun bytes(img: BufferedImage, format: String) = ByteArrayOutputStream().also { ImageIO.write(img, format, it) }.toByteArray()

    private fun read(b: ByteArray): BufferedImage = assertNotNull(ImageIO.read(ByteArrayInputStream(b)))

    @Test
    fun bigPhotoIsFittedToSpecAsJpegWithThumbnail() {
        val out = compiler.compileNow(ImageUpload("IMG_0001.jpeg", "image/jpeg", bytes(photo(4000, 3000), "jpg")))
        assertEquals(ImageSpec.JPEG, out.mime)
        assertEquals("IMG_0001.jpg", out.filename)
        assertEquals(2560 to 1920, out.width to out.height)
        val stored = read(out.data)
        assertEquals(2560 to 1920, stored.width to stored.height)
        val thumb = read(out.thumb)
        assertEquals(480 to 360, thumb.width to thumb.height)
        assertTrue(out.thumb.size < out.data.size)
    }

    @Test
    fun smallPhotoKeepsItsSizeAndLooksTheSame() {
        // Measured against what the hub received: the loss the pipeline itself adds.
        val input = bytes(photo(1200, 800), "jpg")
        val src = read(input)
        val out = compiler.compileNow(ImageUpload("a.jpg", "image/jpeg", input))
        val back = read(out.data)
        assertEquals(1200 to 800, back.width to back.height)
        // Mean error per channel stays small: quality 92 is visually lossless for a photo.
        var err = 0L
        for (y in 0 until 800 step 7) for (x in 0 until 1200 step 7) {
            val a = Color(src.getRGB(x, y))
            val b = Color(back.getRGB(x, y))
            err += abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
        }
        val samples = (800 / 7 + 1) * (1200 / 7 + 1) * 3
        val mean = err.toDouble() / samples
        println("re-encode mean channel error: $mean")
        assertTrue(mean < 3.0, "mean channel error $mean")
    }

    @Test
    fun transparentPngStaysLosslessPng() {
        val src = BufferedImage(300, 200, BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until 200) for (x in 0 until 300) setRGB(x, y, if (x < 150) 0x00000000 else 0xFF2266AA.toInt())
        }
        val out = compiler.compileNow(ImageUpload("logo.png", "image/png", bytes(src, "png")))
        assertEquals(ImageSpec.PNG, out.mime)
        assertEquals("logo.png", out.filename)
        val back = read(out.data)
        assertEquals(0, back.getRGB(10, 10) ushr 24)
        assertEquals(0xFF2266AA.toInt(), back.getRGB(200, 100))
    }

    @Test
    fun screenshotPngStaysPngPixelForPixel() {
        val src = screenshot(390, 844)
        val out = compiler.compileNow(ImageUpload("captura.png", "image/png", bytes(src, "png")))
        assertEquals(ImageSpec.PNG, out.mime)
        val back = read(out.data)
        assertEquals(src.getRGB(123, 456), back.getRGB(123, 456))
    }

    @Test
    fun opaquePngComesOutNoBiggerThanItCameIn() {
        val src = screenshot(1170, 2532)
        val input = bytes(src, "png")
        val out = compiler.compileNow(ImageUpload("captura.png", "image/png", input))
        assertEquals(ImageSpec.PNG, out.mime)
        assertTrue(out.data.size <= input.size, "compiled ${out.data.size} > input ${input.size}")
    }

    @Test
    fun photoSavedAsPngBecomesJpeg() {
        // Camera-like noise: lossless compression can do little with it.
        val rnd = java.util.Random(1)
        val src = BufferedImage(1600, 1200, BufferedImage.TYPE_INT_RGB).apply {
            for (y in 0 until height) for (x in 0 until width) {
                val n = rnd.nextInt(24)
                setRGB(x, y, Color((x * 200 / width) + n, (y * 200 / height) + n, 120 + n).rgb)
            }
        }
        val out = compiler.compileNow(ImageUpload("foto.png", "image/png", bytes(src, "png")))
        assertEquals(ImageSpec.JPEG, out.mime)
        assertEquals("foto.jpg", out.filename)
    }

    @Test
    fun exifOrientationIsAppliedAndMetadataDropped() {
        // 400x200: left half red, right half blue, tagged "rotate 90 clockwise" (orientation 6).
        val src = BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB).apply {
            for (y in 0 until 200) for (x in 0 until 400) setRGB(x, y, if (x < 200) Color.RED.rgb else Color.BLUE.rgb)
        }
        val jpeg = withOrientation(bytes(src, "jpg"), 6)
        val out = compiler.compileNow(ImageUpload("rotada.jpg", "image/jpeg", jpeg))
        assertEquals(200 to 400, out.width to out.height)
        val back = read(out.data)
        // Turning clockwise puts the left (red) half on top.
        assertTrue(Color(back.getRGB(100, 50)).red > 200, "top should be red")
        assertTrue(Color(back.getRGB(100, 350)).blue > 200, "bottom should be blue")
        assertFalse(String(out.data, Charsets.ISO_8859_1).contains("Exif"), "EXIF must not survive")
    }

    @Test
    fun rejectsWhatIsNotAnImage() {
        assertFailsWith<TaskSourceException> { compiler.compileNow(ImageUpload("x.jpg", "image/jpeg", "no soy una foto".toByteArray())) }
        assertFailsWith<TaskSourceException> { compiler.compileNow(ImageUpload("x.jpg", "image/jpeg", ByteArray(0))) }
    }

    /** Inserts a minimal big-endian EXIF APP1 segment with one Orientation entry after SOI. */
    private fun withOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = byteArrayOf(
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, // header, IFD0 at offset 8
            0, 1, // one entry
            0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, // Orientation, SHORT, 1
            0, 0, 0, 0, // no next IFD
        )
        val payload = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
        val len = payload.size + 2
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte()) + payload
        return jpeg.copyOfRange(0, 2) + app1 + jpeg.copyOfRange(2, jpeg.size)
    }
}
