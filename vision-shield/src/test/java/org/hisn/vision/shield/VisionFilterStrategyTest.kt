package org.hisn.vision.shield

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionFilterStrategyTest {

    @Test
    fun `universal AllApps scope covers online and offline apps without hardcoded allowlists`() {
        val scope = VisionAppScope.AllApps
        assertTrue(scope.shouldFilter("com.google.android.youtube"))
        assertTrue(scope.shouldFilter("com.zhiliaoapp.musically"))
        assertTrue(scope.shouldFilter("com.android.gallery3d"))
        assertTrue(scope.shouldFilter("org.videolan.vlc"))
        assertFalse(scope.shouldFilter(""))
    }

    @Test
    fun `ExcludePackages scope skips only user-excluded packages`() {
        val scope = VisionAppScope.ExcludePackages(setOf("com.example.bank"))
        assertFalse(scope.shouldFilter("com.example.bank"))
        assertTrue(scope.shouldFilter("com.android.gallery3d"))
    }

    @Test
    fun `supports independent Grayscale and GenderBlur strategies`() {
        val grayscale: VisionFilterStrategy = VisionFilterStrategy.Grayscale
        val blurFemale = VisionFilterStrategy.GenderBlur(GenderTarget.FEMALE)
        val blurBoth = VisionFilterStrategy.GenderBlur(GenderTarget.BOTH)

        assertTrue(grayscale is VisionFilterStrategy.Grayscale)
        assertEquals(GenderTarget.FEMALE, blurFemale.target)
        assertEquals(GenderTarget.BOTH, blurBoth.target)
    }
}
