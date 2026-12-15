package ai.openclaw.companion.access

import ai.openclaw.companion.access.AccessPolicy.AppMode
import ai.openclaw.companion.access.AccessPolicy.Decision
import ai.openclaw.companion.access.AccessPolicy.Feature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessPolicyTest {

    private val own = "ai.openclaw.companion"
    private val bank = "com.bca"

    private fun blocked(d: Decision) = d is Decision.Blocked

    @Test
    fun offAllowsEverythingIncludingItself() {
        val p = AccessPolicy(ownPackage = own)
        assertFalse(blocked(p.app(bank)))
        assertFalse(blocked(p.app(own)))
        assertFalse(p.appLimitsOn)
    }

    @Test
    fun blockModeBlocksOnlyListedApps() {
        val p = AccessPolicy(AppMode.BLOCK, setOf(bank), ownPackage = own)
        assertTrue(blocked(p.app(bank)))
        assertFalse(blocked(p.app("com.android.settings")))
    }

    @Test
    fun allowModeBlocksEverythingNotListed() {
        val p = AccessPolicy(AppMode.ALLOW, setOf("com.android.settings"), ownPackage = own)
        assertFalse(blocked(p.app("com.android.settings")))
        assertTrue(blocked(p.app(bank)))
    }

    @Test
    fun ownAppIsOffLimitsWhileLimitsAreOnEvenIfListed() {
        assertTrue(blocked(AccessPolicy(AppMode.BLOCK, emptySet(), ownPackage = own).app(own)))
        assertTrue(blocked(AccessPolicy(AppMode.ALLOW, setOf(own), ownPackage = own).app(own)))
    }

    @Test
    fun noActiveWindowIsAllowed() {
        val p = AccessPolicy(AppMode.ALLOW, emptySet(), ownPackage = own)
        assertFalse(blocked(p.app(null)))
        assertFalse(blocked(p.app("")))
    }

    @Test
    fun messageNamesTheAppAndPackage() {
        val d = AccessPolicy(AppMode.BLOCK, setOf(bank), ownPackage = own).app(bank, "BCA mobile") as Decision.Blocked
        assertEquals("BCA mobile (com.bca) is blocked in Claw Companion's App access settings.", d.message)
    }

    @Test
    fun featuresAreOnUntilTurnedOff() {
        val p = AccessPolicy(featuresOff = setOf(Feature.SMS_SEND))
        assertTrue(blocked(p.feature(Feature.SMS_SEND)))
        assertFalse(blocked(p.feature(Feature.SMS_READ)))
    }

    @Test
    fun escapeKeysAreBackHomeRecents() {
        val p = AccessPolicy()
        assertTrue(p.isEscapeKey("Back"))
        assertTrue(p.isEscapeKey("home"))
        assertTrue(p.isEscapeKey("overview"))
        assertFalse(p.isEscapeKey("enter"))
        assertFalse(p.isEscapeKey("notifications"))
    }

    @Test
    fun wireNamesRoundTrip() {
        for (m in AppMode.values()) assertEquals(m, AppMode.fromWire(m.wire))
        assertEquals(AppMode.OFF, AppMode.fromWire("nonsense"))
        for (f in Feature.values()) assertEquals(f, Feature.fromWire(f.wire))
    }
}
