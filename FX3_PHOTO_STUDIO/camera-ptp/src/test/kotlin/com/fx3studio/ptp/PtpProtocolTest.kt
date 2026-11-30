package com.fx3studio.ptp

import com.fx3studio.ptp.sim.SimulatedPtpCamera
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/** SIMULATED-DEVICE tests: they validate our protocol implementation, not real FX3 behaviour. */
class PtpProtocolTest {

    @Test fun containerRoundTrip() {
        val c = PtpContainer(PtpContainerType.COMMAND, PtpOp.GET_OBJECT, 7, listOf(0x10, 0xFFFFFFFFL))
        val bytes = c.encode()
        assertEquals(20, bytes.size)
        assertEquals(c.copy(), PtpContainer.decodeWithParams(bytes))
    }

    @Test fun stringEncoding() {
        val bytes = PtpWriter().string("ILME-FX3").string("").toByteArray()
        val r = PtpReader(bytes)
        assertEquals("ILME-FX3", r.string()); assertEquals("", r.string())
    }

    @Test fun opensSessionAndReadsDeviceInfo() = runTest {
        val cam = SimulatedPtpCamera()
        val client = PtpClient(PtpSession(cam))
        val info = client.open()
        assertEquals("ILME-FX3", info.model)
        assertEquals("SIM0001", info.serialNumber)
        assertEquals(SonyOp.VENDOR_EXTENSION_ID, info.vendorExtensionId)
        assertTrue(info.supports(SonyOp.SDIO_CONNECT))
        // Second open: SessionAlreadyOpen is tolerated.
        client.open()
    }

    @Test fun listsAndDownloadsLargeObjectsAcrossManyPackets() = runTest {
        val cam = SimulatedPtpCamera()
        val big = ByteArray(3_000_123) { (it * 31).toByte() }
        cam.addFile(SimulatedPtpCamera.SimFile("DSC00001.ARW", big, PtpFormat.SONY_ARW))
        cam.addFile(SimulatedPtpCamera.SimFile("DSC00001.JPG", ByteArray(1000) { 1 }))
        val client = PtpClient(PtpSession(cam))
        client.open()
        val images = client.listImages()
        assertEquals(listOf("DSC00001.ARW", "DSC00001.JPG"), images.map { it.fileName })
        val out = ByteArrayOutputStream()
        var lastProgress = 0L
        client.downloadObject(images[0].handle, out) { done, _ -> lastProgress = done }
        assertArrayEquals(big, out.toByteArray())
        assertEquals(big.size.toLong(), lastProgress)
        // The session must still be in sync after a big transfer.
        assertEquals(1000, client.objectBytes(images[1].handle).size)
        assertNotNull(PtpDate.parse(images[0].captureDate))
    }

    @Test fun disconnectDuringTransferRaisesDisconnected() = runTest {
        val cam = SimulatedPtpCamera()
        val h = cam.addFile(SimulatedPtpCamera.SimFile("A.JPG", ByteArray(1_000_000)))
        val client = PtpClient(PtpSession(cam))
        client.open()
        cam.disconnectAfterBytes = 200_000
        try {
            client.downloadObject(h, ByteArrayOutputStream())
            fail("expected disconnect")
        } catch (e: PtpDisconnectedException) {
            assertFalse(client.session.sessionOpen)
        }
    }

    @Test fun errorsAreReportedNotSwallowed() = runTest {
        val cam = SimulatedPtpCamera()
        val client = PtpClient(PtpSession(cam))
        client.open()
        try { client.objectInfo(0xDEAD); fail() } catch (e: PtpResponseException) { assertEquals(PtpResponse.INVALID_OBJECT_HANDLE, e.code) }
    }

    @Test fun objectAddedEvent() = runTest {
        val cam = SimulatedPtpCamera()
        val session = PtpSession(cam)
        PtpClient(session).open()
        assertNull(session.pollEvent(10))
        val h = cam.addFile(SimulatedPtpCamera.SimFile("B.JPG", ByteArray(10)), emitEvent = true)
        val e = session.pollEvent(10)!!
        assertEquals(PtpEvent.OBJECT_ADDED, e.code)
        assertEquals(h, e.params.first())
    }

    @Test fun sonyRemoteHandshakePropertiesAndCapture() = runTest {
        val cam = SimulatedPtpCamera()
        val session = PtpSession(cam)
        PtpClient(session).open()
        val sony = SonyRemoteProtocol(session)
        val supported = sony.connect()
        assertTrue(SonyProp.ISO in supported)
        var props = sony.readAllProperties()
        assertEquals(400L, props[SonyProp.ISO]!!.current)
        assertTrue(props[SonyProp.ISO]!!.writable)
        assertEquals(cam.isoValues, props[SonyProp.ISO]!!.enumValues)
        assertEquals("f/2.8", SonyValueFormat.fNumber(props[SonyProp.F_NUMBER]!!.current))
        assertFalse(props[SonyProp.F_NUMBER]!!.writable)

        sony.setPropertyA(props[SonyProp.ISO]!!, 1600)
        props = sony.readAllProperties()
        assertEquals(1600L, props[SonyProp.ISO]!!.current)

        sony.triggerShutter(halfPressMs = 1)
        props = sony.readAllProperties()
        assertEquals(1, sony.pendingCaptures(props))
        val client = PtpClient(session)
        val info = client.objectInfo(SonyOp.HANDLE_CAPTURED_IMAGE)
        assertEquals("DSC00001.JPG", info.fileName)
        val bytes = client.objectBytes(SonyOp.HANDLE_CAPTURED_IMAGE)
        assertEquals(150_000, bytes.size)
        assertEquals(0, sony.pendingCaptures(sony.readAllProperties()))

        assertArrayEquals(cam.liveViewJpeg, sony.liveViewFrame())
    }

    @Test fun nonSonyCameraRejectsRemote() = runTest {
        val cam = SimulatedPtpCamera(model = "Generic", sonyExtension = false)
        val session = PtpSession(cam)
        val info = PtpClient(session).open()
        assertFalse(info.supports(SonyOp.SDIO_CONNECT))
        try { SonyRemoteProtocol(session).connect(); fail() } catch (e: PtpResponseException) { assertEquals(PtpResponse.OPERATION_NOT_SUPPORTED, e.code) }
    }

    @Test fun valueFormatting() {
        assertEquals("1/250", SonyValueFormat.shutter((1L shl 16) or 250))
        assertEquals("1.0\"", SonyValueFormat.shutter((10L shl 16) or 10))
        assertEquals("ISO AUTO", SonyValueFormat.iso(0xFFFFFF))
        assertEquals("+0.7 EV", SonyValueFormat.exposureComp(700))
        assertEquals("-1.0 EV", SonyValueFormat.exposureComp((-1000L) and 0xFFFF))
        assertEquals("AWB", SonyValueFormat.whiteBalance(2))
    }
}
