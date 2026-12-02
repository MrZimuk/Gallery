package org.fossify.gallery.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteFolderIgnoreTest {
    @Test
    fun exactAndSubfoldersMatch_whileSiblingPrefixDoesNot() {
        val ignored = setOf("/storage/emulated/0/DCIM/Camera/")
        assertTrue(Config.isFolderMatch("/storage/emulated/0/DCIM/Camera", ignored))
        assertTrue(Config.isFolderMatch("/storage/emulated/0/dcim/camera/", ignored))
        assertTrue(Config.isFolderMatch("/storage/emulated/0/DCIM/Camera/Burst", ignored))
        assertFalse(Config.isFolderMatch("/storage/emulated/0/DCIM/Camera Backup", ignored))
        assertFalse(Config.isFolderMatch("/storage/emulated/0/DCIM", ignored))
    }

    @Test
    fun emptyOrRootIgnoredEntries_doNotMatchRealFolders() {
        val ignored = setOf("", "/")
        assertFalse(Config.isFolderMatch("/storage/emulated/0/Pictures", ignored))
        assertFalse(Config.isFolderMatch("", ignored))
    }
}
