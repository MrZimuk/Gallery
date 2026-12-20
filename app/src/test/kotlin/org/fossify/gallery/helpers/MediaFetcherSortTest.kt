package org.fossify.gallery.helpers

import org.fossify.commons.helpers.SORT_BY_DATE_MODIFIED
import org.fossify.commons.helpers.SORT_BY_DATE_TAKEN
import org.fossify.commons.helpers.SORT_BY_NAME
import org.fossify.commons.helpers.SORT_DESCENDING
import org.fossify.commons.helpers.SORT_USE_NUMERIC_VALUE
import org.fossify.gallery.models.Medium
import org.junit.Assert.assertEquals
import org.junit.Test

@Suppress("MagicNumber")
class MediaFetcherSortTest {
    private fun medium(
        name: String,
        modified: Long = 0L,
        taken: Long = 0L,
        path: String = "/storage/emulated/0/Test/$name"
    ) = Medium(
        id = null,
        name = name,
        path = path,
        parentPath = path.substringBeforeLast('/'),
        modified = modified,
        taken = taken,
        size = 100L,
        type = TYPE_IMAGES,
        videoDuration = 0,
        isFavorite = false,
        deletedTS = 0L,
        mediaStoreId = 0L
    )

    @Test
    fun dateModified_sameSecondBreaksTieByNameAndRespectsDescending() {
        val items = arrayListOf(
            medium("b.jpg", modified = 5_100L),
            medium("a.jpg", modified = 5_900L),
            medium("c.jpg", modified = 4_999L)
        )

        MediaFetcher.sortMediaList(items, SORT_BY_DATE_MODIFIED)
        assertEquals(listOf("c.jpg", "a.jpg", "b.jpg"), items.map { it.name })

        MediaFetcher.sortMediaList(items, SORT_BY_DATE_MODIFIED or SORT_DESCENDING)
        assertEquals(listOf("b.jpg", "a.jpg", "c.jpg"), items.map { it.name })
    }

    @Test
    fun dateTaken_sameSecondWithNumericSortUsesAlphanumericOrder() {
        val items = arrayListOf(
            medium("img10.jpg", taken = 10_200L),
            medium("img2.jpg", taken = 10_800L),
            medium("img1.jpg", taken = 10_050L)
        )

        MediaFetcher.sortMediaList(items, SORT_BY_DATE_TAKEN or SORT_USE_NUMERIC_VALUE)
        assertEquals(listOf("img1.jpg", "img2.jpg", "img10.jpg"), items.map { it.name })

        MediaFetcher.sortMediaList(items, SORT_BY_DATE_TAKEN or SORT_USE_NUMERIC_VALUE or SORT_DESCENDING)
        assertEquals(listOf("img10.jpg", "img2.jpg", "img1.jpg"), items.map { it.name })
    }

    @Test
    fun sameSecondAndName_fallsBackToFullPathOrder() {
        val items = arrayListOf(
            medium("same.jpg", taken = 2_500L, path = "/storage/emulated/0/B/same.jpg"),
            medium("same.jpg", taken = 2_100L, path = "/storage/emulated/0/A/same.jpg")
        )

        MediaFetcher.sortMediaList(items, SORT_BY_DATE_TAKEN)
        assertEquals(
            listOf("/storage/emulated/0/A/same.jpg", "/storage/emulated/0/B/same.jpg"),
            items.map { it.path }
        )
    }

    @Test
    fun sortByName_respectsNumericFlagAndDirection() {
        val items = arrayListOf(
            medium("file10.png"),
            medium("file2.png")
        )

        MediaFetcher.sortMediaList(items, SORT_BY_NAME)
        assertEquals(listOf("file10.png", "file2.png"), items.map { it.name })

        MediaFetcher.sortMediaList(items, SORT_BY_NAME or SORT_USE_NUMERIC_VALUE)
        assertEquals(listOf("file2.png", "file10.png"), items.map { it.name })
    }
}
