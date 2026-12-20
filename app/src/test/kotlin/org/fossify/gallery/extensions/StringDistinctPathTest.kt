package org.fossify.gallery.extensions

import org.junit.Assert.assertEquals
import org.junit.Test

class StringDistinctPathTest {
    @Test
    fun sdcardAndEmulatedStorage_normalizeToSamePath() {
        assertEquals(
            "/storage/emulated/0/dcim/camera",
            "/sdcard/DCIM/Camera".getDistinctPath()
        )
        assertEquals(
            "/storage/emulated/0/dcim/camera",
            "/storage/emulated/0/DCIM/Camera".getDistinctPath()
        )
    }

    @Test
    fun sdcardRoot_normalizesWithoutTrailingSlash() {
        assertEquals("/storage/emulated/0", "/sdcard".getDistinctPath())
        assertEquals("/storage/emulated/0", "/sdcard/".getDistinctPath())
        assertEquals("/storage/emulated/0", "/storage/emulated/0/".getDistinctPath())
    }

    @Test
    fun externalStorageAndTrailingSlashes_lowercaseAndTrimCleanly() {
        assertEquals(
            "/storage/abcd-1234/pictures",
            "/storage/ABCD-1234/Pictures///".getDistinctPath()
        )
    }
}
