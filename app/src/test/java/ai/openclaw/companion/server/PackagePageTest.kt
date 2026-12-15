package ai.openclaw.companion.server

import ai.openclaw.companion.server.PackagePage.App
import ai.openclaw.companion.server.PackagePage.Parsed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackagePageTest {

    private val apps = listOf(
        App("com.whatsapp", "WhatsApp", true),
        App("com.android.providers.media", "Media Storage", false),
        App("com.google.android.gm", "Gmail", true),
        App("com.instagram.android", "Instagram", true)
    )

    @Suppress("UNCHECKED_CAST")
    private fun names(page: Map<String, Any?>) = (page["packages"] as List<Map<String, Any?>>).map { it["name"] }

    @Test
    fun pagesAreSortedByNameWithTotals() {
        val p1 = PackagePage.page(apps, null, false, 0, 2)
        assertEquals(listOf("Gmail", "Instagram"), names(p1))
        assertEquals(4, p1["total"])
        assertEquals(2, p1["nextOffset"])
        val p2 = PackagePage.page(apps, null, false, 2, 2)
        assertEquals(listOf("Media Storage", "WhatsApp"), names(p2))
        assertNull(p2["nextOffset"])
    }

    @Test
    fun launchableOnlyDropsSystemParts() {
        val p = PackagePage.page(apps, null, true, 0, 10)
        assertEquals(3, p["total"])
        assertEquals(listOf("Gmail", "Instagram", "WhatsApp"), names(p))
    }

    @Test
    fun queryMatchesNameOrPackage() {
        assertEquals(listOf("Gmail"), names(PackagePage.page(apps, "GM", false, 0, 10)))
        assertEquals(listOf("Instagram"), names(PackagePage.page(apps, "instagram.android", false, 0, 10)))
    }

    @Test
    fun limitIsCappedAndBadValuesExplained() {
        assertEquals(Parsed.Ok(0, 100), PackagePage.parse(null, null))
        assertEquals(Parsed.Ok(20, 500), PackagePage.parse("20", "9000"))
        assert(PackagePage.parse("-1", null) is Parsed.Error)
        assert(PackagePage.parse(null, "x") is Parsed.Error)
    }
}
