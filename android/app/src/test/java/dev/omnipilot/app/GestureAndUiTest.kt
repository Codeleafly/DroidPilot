package dev.omnipilot.app

import dev.omnipilot.app.accessibility.GestureEngine
import dev.omnipilot.app.accessibility.RawUiNode
import dev.omnipilot.app.accessibility.UiTreeSerializer
import dev.omnipilot.app.capture.InternalAudioRecorder
import dev.omnipilot.app.protocol.BoundsDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureAndUiTest {

    @Test
    fun pinchVectors_zoomInMovesFingersOutward() {
        val vectors = GestureEngine.computePinchVectors(
            centerX = 540,
            centerY = 1200,
            scale = 2.0,
            spread = 400,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertTrue(vectors.finger1.endX < vectors.finger1.startX)
        assertTrue(vectors.finger1.endY < vectors.finger1.startY)
        assertTrue(vectors.finger2.endX > vectors.finger2.startX)
        assertTrue(vectors.finger2.endY > vectors.finger2.startY)
    }

    @Test
    fun pinchVectors_zoomOutMovesFingersInwardAndClampsBounds() {
        val vectors = GestureEngine.computePinchVectors(
            centerX = 20,
            centerY = 20,
            scale = 0.5,
            spread = 500,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertTrue(vectors.finger1.startX >= 0f)
        assertTrue(vectors.finger1.startY >= 0f)
        assertTrue(vectors.finger2.endX < vectors.finger2.startX)
    }

    @Test
    fun pinchVectors_smallSpreadMaintainsCorrectZoomDirectionAndFiniteClamp() {
        val zoomIn = GestureEngine.computePinchVectors(
            centerX = 500,
            centerY = 500,
            scale = 2.0,
            spread = 20,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertTrue(zoomIn.finger1.endX < zoomIn.finger1.startX)
        assertTrue(zoomIn.finger2.endX > zoomIn.finger2.startX)

        val zoomOut = GestureEngine.computePinchVectors(
            centerX = 500,
            centerY = 500,
            scale = 0.5,
            spread = 20,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertTrue(zoomOut.finger1.endX > zoomOut.finger1.startX)
        assertTrue(zoomOut.finger2.endX < zoomOut.finger2.startX)

        assertEquals(0f, GestureEngine.clampX(Float.NaN, 1080))
        assertEquals(0f, GestureEngine.clampY(Float.POSITIVE_INFINITY, 2400))
    }

    @Test
    fun uiTreeSerializer_filtersInvisibleAndEmptyLayoutNodes() {
        val clickableNode = RawUiNode(
            text = "Wi-Fi",
            contentDesc = "",
            resourceId = "android:id/title",
            className = "android.widget.TextView",
            bounds = BoundsDto(100, 200, 500, 300),
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            checkable = false,
            checked = false,
            focused = false,
            enabled = true,
            visibleToUser = true,
        )
        val emptyContainer = clickableNode.copy(text = "", clickable = false)
        val hiddenNode = clickableNode.copy(visibleToUser = false)

        assertTrue(UiTreeSerializer.shouldKeepNode(clickableNode, includeAll = false))
        assertFalse(UiTreeSerializer.shouldKeepNode(emptyContainer, includeAll = false))
        assertTrue(UiTreeSerializer.shouldKeepNode(emptyContainer, includeAll = true))
        assertFalse(UiTreeSerializer.shouldKeepNode(hiddenNode, includeAll = true))

        val center = UiTreeSerializer.computeCenter(100, 200, 500, 300)
        assertEquals(300, center.x)
        assertEquals(250, center.y)
    }

    @Test
    fun wavHeaderAndSilenceDetection_produceValidRiffHeader() {
        val header = InternalAudioRecorder.buildWavHeader(pcmDataLength = 88200)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(header.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals("fmt ", String(header.copyOfRange(12, 16), Charsets.US_ASCII))
        assertEquals("data", String(header.copyOfRange(36, 40), Charsets.US_ASCII))

        assertTrue(InternalAudioRecorder.isAudioBufferSilent(ByteArray(100)))
        val loud = ByteArray(100)
        loud[0] = 0x00
        loud[1] = 0x20
        assertFalse(InternalAudioRecorder.isAudioBufferSilent(loud))
    }

    @Test
    fun uiTreeSerializer_rankNodeHitsAtSelectsDeepestSmallestVisibleNode() {
        val base = RawUiNode(
            text = "",
            contentDesc = "",
            resourceId = "",
            className = "android.widget.FrameLayout",
            bounds = BoundsDto(0, 0, 1080, 2400),
            clickable = false,
            longClickable = false,
            editable = false,
            scrollable = false,
            checkable = false,
            checked = false,
            focused = false,
            enabled = true,
            visibleToUser = true,
        )
        val nodes = listOf(
            base,
            base.copy(bounds = BoundsDto(50, 400, 1000, 600), clickable = true),
            base.copy(text = "Send", bounds = BoundsDto(800, 450, 960, 550), clickable = true),
            base.copy(text = "Hidden", bounds = BoundsDto(800, 450, 960, 550), visibleToUser = false),
        )
        val hits = UiTreeSerializer.rankNodeHitsAt(nodes, 850, 500)
        assertEquals(listOf(2, 1, 0), hits)
        assertTrue(UiTreeSerializer.rankNodeHitsAt(nodes, 1050, 2350) == listOf(0))
    }
}
