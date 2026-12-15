package ai.openclaw.companion.server

import ai.openclaw.companion.server.ScreenshotRegion.Parsed
import ai.openclaw.companion.server.UiVisibility.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotRegionTest {

    @Test
    fun noRegionIsNull() = assertNull(ScreenshotRegion.parse(null, 1080, 2400))

    @Test
    fun regionIsClippedToTheScreen() {
        assertEquals(Parsed.Ok(Box(500, 2000, 1080, 2400)), ScreenshotRegion.parse("500, 2000, 1500, 2600", 1080, 2400))
    }

    @Test
    fun badRegionsAreExplained() {
        assertTrue((ScreenshotRegion.parse("1,2,3", 1080, 2400) as Parsed.Error).message.startsWith("region must be four"))
        assertTrue((ScreenshotRegion.parse("10,10,5,20", 1080, 2400) as Parsed.Error).message.startsWith("region needs right > left"))
        assertTrue((ScreenshotRegion.parse("2000,0,2100,10", 1080, 2400) as Parsed.Error).message.contains("off the screen"))
    }

    @Test
    fun fullSizeCaptureCropsAtRegion() {
        val p = ScreenshotRegion.plan(Box(100, 200, 500, 1000), 1080, 2400, 1080, 2400, null, null, null)
        assertEquals(ScreenshotRegion.Plan(100, 200, 400, 800, 400, 800), p)
    }

    @Test
    fun halfSizeCaptureMapsRegionIntoIt() {
        val p = ScreenshotRegion.plan(Box(100, 200, 500, 1000), 1080, 2400, 540, 1200, null, null, null)
        assertEquals(ScreenshotRegion.Plan(50, 100, 200, 400, 200, 400), p)
    }

    @Test
    fun scaleAndWidthSizeTheCrop() {
        val region = Box(0, 0, 400, 800)
        assertEquals(200 to 400, ScreenshotRegion.plan(region, 1080, 2400, 1080, 2400, 0.5f, null, null).let { it.outWidth to it.outHeight })
        assertEquals(100 to 200, ScreenshotRegion.plan(region, 1080, 2400, 1080, 2400, null, 100, null).let { it.outWidth to it.outHeight })
    }

    @Test
    fun headersMapImageBackToScreen() {
        val h = ScreenshotRegion.headers(Box(100, 200, 500, 1000), 200, 400, 1080, 2400)
        assertEquals("100,200,500,1000", h["X-Region"])
        assertEquals("2", h["X-Scale-X"])
        assertEquals("2", h["X-Scale-Y"])
        assertEquals("1080", h["X-Screen-Width"])
        assertEquals("1.5", ScreenshotRegion.headers(Box(0, 0, 1080, 2400), 720, 1600, 1080, 2400)["X-Scale-X"])
    }
}
