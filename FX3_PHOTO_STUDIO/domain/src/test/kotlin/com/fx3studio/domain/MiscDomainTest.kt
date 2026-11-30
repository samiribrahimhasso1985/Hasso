package com.fx3studio.domain

import com.fx3studio.domain.connection.UsbDeviceClassifier
import com.fx3studio.domain.connection.UsbDeviceInfo
import com.fx3studio.domain.connection.UsbDeviceRole
import com.fx3studio.domain.connection.UsbInterfaceInfo
import com.fx3studio.domain.portrait.Mask
import com.fx3studio.domain.portrait.PointF
import com.fx3studio.domain.portrait.PortraitOps
import com.fx3studio.domain.print.PrintLayoutEngine
import com.fx3studio.domain.print.PrintSettings
import com.fx3studio.domain.print.PaperSize
import com.fx3studio.domain.raw.ByteArraySource
import com.fx3studio.domain.raw.RawPreviewExtractor
import com.fx3studio.domain.sharing.ShareRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MiscDomainTest {
    private fun dev(vararg classes: Triple<Int, Int, Int>, vid: Int = 0x054C, product: String? = "ILME-FX3") =
        UsbDeviceInfo("/dev/bus/usb/001/002", vid, 0x0D9F, "Sony", product, null,
            classes.mapIndexed { i, c -> UsbInterfaceInfo(i, c.first, c.second, c.third) })

    @Test fun classifiesUsbModes() {
        assertEquals(UsbDeviceRole.PTP_CAMERA, UsbDeviceClassifier.classify(dev(Triple(6, 1, 1))))
        assertEquals(UsbDeviceRole.UVC_VIDEO, UsbDeviceClassifier.classify(dev(Triple(0x0E, 1, 0), Triple(0x0E, 2, 0), Triple(1, 1, 0))))
        assertEquals(UsbDeviceRole.MASS_STORAGE, UsbDeviceClassifier.classify(dev(Triple(8, 6, 0x50))))
        assertEquals(UsbDeviceRole.UNSUPPORTED, UsbDeviceClassifier.classify(dev(Triple(3, 0, 0))))
        assertTrue(UsbDeviceClassifier.looksLikeFx3("ILME-FX3"))
        assertTrue(!UsbDeviceClassifier.looksLikeFx3("ILCE-7M4"))
    }

    @Test fun identityKeySurvivesReplug() {
        val a = dev(Triple(6, 1, 1)); val b = a.copy(deviceName = "/dev/bus/usb/001/009")
        assertEquals(a.identityKey, b.identityKey)
    }

    /** Builds a minimal little-endian TIFF with an embedded JPEG in IFD0 and a larger one in a SubIFD. */
    private fun syntheticArw(): Pair<ByteArray, ByteArray> {
        val small = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        val large = ByteArray(200) { it.toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }
        val buf = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
        // IFD0 at 8: 4 entries
        buf.position(8); buf.putShort(4)
        fun entry(tag: Int, type: Int, count: Int, value: Int) { buf.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(value) }
        entry(0x0112, 3, 1, 6) // orientation
        entry(0x0201, 4, 1, 300)
        entry(0x0202, 4, 1, small.size)
        entry(0x014A, 4, 1, 100) // SubIFD
        buf.putInt(0)
        buf.position(100); buf.putShort(2)
        entry(0x0201, 4, 1, 400)
        entry(0x0202, 4, 1, large.size)
        buf.putInt(0)
        buf.position(300); buf.put(small)
        buf.position(400); buf.put(large)
        return buf.array() to large
    }

    @Test fun extractsLargestEmbeddedJpegFromRaw() {
        val (file, large) = syntheticArw()
        val info = RawPreviewExtractor.parse(ByteArraySource(file))!!
        assertEquals(2, info.previews.size)
        assertEquals(6, info.orientation)
        assertArrayEquals(large, RawPreviewExtractor.extractLargest(ByteArraySource(file)))
        assertNull(RawPreviewExtractor.parse(ByteArraySource(ByteArray(16))))
        assertTrue(RawPreviewExtractor.isRawFileName("DSC01234.ARW"))
    }

    @Test fun printLayoutGrid() {
        val s = PrintSettings(paper = PaperSize.ALL.first { it.id == "10x15" }, marginMm = 4f, spacingMm = 2f, imageWidthMm = 35f, imageHeightMm = 45f)
        val page = PrintLayoutEngine.layoutPage(s)
        // 101.6 - 8 = 93.6 -> 2 columns; 152.4 - 8 = 144.4 -> 3 rows
        assertEquals(6, page.cells.size)
        page.cells.forEach { c ->
            assertTrue(c.left >= 4f - 1e-3 && c.left + c.width <= page.pageWidthMm - 4f + 1e-3)
            assertTrue(c.top >= 4f - 1e-3 && c.top + c.height <= page.pageHeightMm - 4f + 1e-3)
        }
        assertEquals(listOf(listOf(0, 0, 0, 0, 0, 0), listOf(0, 0, 1, 1, 1, 1), listOf(1, 1)).map { it.size },
            PrintLayoutEngine.paginate(2, s.copy(copies = 7)).map { it.size })
        val crop = PrintLayoutEngine.fillCrop(4000, 3000, 35f, 45f)
        assertEquals(35f / 45f, (crop[2] - crop[0]) * 4000 / ((crop[3] - crop[1]) * 3000), 1e-3f)
    }

    @Test fun shareTokensExpireAndAreUnguessable() {
        var now = 1000L
        val reg = ShareRegistry { now }
        val s = reg.create(listOf(1, 2, 2), "test", 60_000)
        assertEquals(listOf(1L, 2L), s.photoIds)
        assertEquals(32, s.token.length)
        assertNotNull(reg.resolve(s.token))
        assertNull(reg.resolve("../etc/passwd"))
        assertNull(reg.resolve("0".repeat(32)))
        now += 60_000
        assertNull(reg.resolve(s.token))
        assertTrue(reg.active().isEmpty())
    }

    @Test fun polygonMaskAndCompositing() {
        val m = Mask.polygon(listOf(PointF(2f, 2f), PointF(8f, 2f), PointF(8f, 8f), PointF(2f, 8f)), 10, 10)
        assertEquals(1f, m[5, 5]); assertEquals(0f, m[0, 0])
        val fg = IntArray(100) { 0xFFFF0000.toInt() }; val bg = IntArray(100) { 0xFF0000FF.toInt() }
        val out = PortraitOps.composite(fg, m, bg)
        assertEquals(0xFFFF0000.toInt(), out[55]); assertEquals(0xFF0000FF.toInt(), out[0])
        val cut = PortraitOps.cutout(fg, m)
        assertEquals(0, cut[0] ushr 24); assertEquals(255, cut[55] ushr 24)
    }

    @Test fun skinSmoothingOnlyInsideMaskAndPreservesOriginal() {
        val w = 40; val h = 40
        val skin = 0xFFE0AC90.toInt()
        val noisy = IntArray(w * h) { i -> if ((i * 7919) % 5 == 0) 0xFFD09C80.toInt() else skin }
        val copy = noisy.copyOf()
        val mask = Mask.polygon(listOf(PointF(0f, 0f), PointF(20f, 0f), PointF(20f, 40f), PointF(0f, 40f)), w, h)
        val out = PortraitOps.smoothSkin(noisy, w, h, mask, 1f, 200)
        assertArrayEquals(copy, noisy)
        for (y in 0 until h) for (x in 25 until w) assertEquals(noisy[y * w + x], out[y * w + x])
        assertTrue((0 until 20).any { x -> out[10 * w + x] != noisy[10 * w + x] })
    }

    @Suppress("unused") private fun bytes(vararg b: Int) = ByteArrayOutputStream().apply { b.forEach(::write) }.toByteArray()
}
