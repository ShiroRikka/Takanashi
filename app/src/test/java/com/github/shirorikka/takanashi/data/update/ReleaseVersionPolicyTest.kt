package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseVersionPolicyTest {

    @Test
    fun normalizeVersionStripsWhitespaceAndLeadingVPrefix() {
        assertEquals("1.2.3", ReleaseVersionPolicy.normalizeVersion("  v1.2.3 "))
        assertEquals("1.0.0", ReleaseVersionPolicy.normalizeVersion("V1.0.0"))
        assertEquals("1.0.0", ReleaseVersionPolicy.normalizeVersion("1.0.0"))
    }

    @Test
    fun numericComparisonHandlesMajorMinorPatch() {
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("1.0.0", "1.0.1"))
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("1.0.0", "1.1.0"))
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("1.9.0", "1.10.0"))
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("1.0.0", "1.0.0"))
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("2.0.0", "1.9.9"))
    }

    @Test
    fun missingSegmentsAreZeroPadded() {
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("1.2", "1.2.0"))
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("1.2", "1.2.1"))
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("1.2.0", "1.2"))
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("1.0.0", "1.0"))
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("1.0", "1.0.0.1"))
    }

    @Test
    fun vPrefixIsNormalizedOnBothSides() {
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("v1.0.0", "1.0.1"))
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("1.0.0", "v1.0.1"))
        assertTrue(ReleaseVersionPolicy.isRemoteNewer("V1.0.0", "v1.1.0"))
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("v1.0.0", "1.0.0"))
    }

    @Test
    fun unparseableVersionsNeverOfferUpdate() {
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("1.0.0", "latest-build"))
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("", "1.0.0"))
        assertFalse(ReleaseVersionPolicy.isRemoteNewer("1.0.0", ""))
    }

    @Test
    fun versionCodeTakesPriorityOverVersionName() {
        assertTrue(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 2,
                localVersionName = "1.0.0",
                remoteVersionCode = 3,
                remoteVersionName = "1.0.0",
            ),
        )
        assertFalse(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 2,
                localVersionName = "1.0.0",
                remoteVersionCode = 1,
                remoteVersionName = "9.9.9",
            ),
        )
        assertFalse(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 2,
                localVersionName = "1.0.0",
                remoteVersionCode = 2,
                remoteVersionName = "9.9.9",
            ),
        )
    }

    @Test
    fun fallsBackToVersionNameWhenRemoteVersionCodeMissing() {
        assertTrue(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 2,
                localVersionName = "1.0.0",
                remoteVersionCode = null,
                remoteVersionName = "1.0.1",
            ),
        )
        assertTrue(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 100,
                localVersionName = "1.0.0",
                remoteVersionCode = 0,
                remoteVersionName = "v1.1.0",
            ),
        )
        assertFalse(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 2,
                localVersionName = "1.0.0",
                remoteVersionCode = null,
                remoteVersionName = "1.0.0",
            ),
        )
    }

    @Test
    fun fallsBackToVersionNameWhenLocalVersionCodeUnknown() {
        assertFalse(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 0,
                localVersionName = "1.0.0",
                remoteVersionCode = 3,
                remoteVersionName = "1.0.0",
            ),
        )
        assertTrue(
            ReleaseVersionPolicy.shouldUpdate(
                localVersionCode = 0,
                localVersionName = "1.0.0",
                remoteVersionCode = 3,
                remoteVersionName = "1.0.1",
            ),
        )
    }
}
