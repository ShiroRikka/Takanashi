package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkippedVersionPolicyTest {

    @Test
    fun noSkippedVersionNeverSuppressesPrompt() {
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt(null, "2.0.0"))
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt("", "2.0.0"))
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt("   ", "2.0.0"))
    }

    @Test
    fun sameVersionIsSuppressedIgnoringPrefixAndWhitespace() {
        assertTrue(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.0.0", "2.0.0"))
        assertTrue(SkippedVersionPolicy.shouldSuppressAutoPrompt(" v2.0.0 ", "2.0.0"))
        assertTrue(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.0.0", "V2.0.0"))
        assertTrue(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.0", "2.0.0"))
    }

    @Test
    fun higherVersionPromptsAgain() {
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.0.0", "2.0.1"))
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.0.0", "2.1.0"))
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.0.0", "3.0.0"))
    }

    @Test
    fun lowerVersionIsAlsoSuppressed() {
        assertTrue(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.1.0", "2.0.0"))
    }

    @Test
    fun unparseableVersionsOnlySuppressOnExactNormalizedMatch() {
        assertTrue(SkippedVersionPolicy.shouldSuppressAutoPrompt("latest-build", "latest-build"))
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt("latest-build", "another-build"))
        assertFalse(SkippedVersionPolicy.shouldSuppressAutoPrompt("2.0.0", "latest-build"))
    }
}
