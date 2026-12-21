package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.FolderNavState
import com.shivrajtode.superflasher.core.PickerLogic
import com.shivrajtode.superflasher.core.PickerSort
import com.shivrajtode.superflasher.core.StorageEntry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderUxTest {

    @Test
    fun navigateIsInstantNoStaleRows() {
        val before = FolderNavState("/storage/emulated/0", listOf("Download", "DCIM"))
        val after = before.navigate("/storage/emulated/0/Download")
        // Same frame as the tap: new path, empty listing, skeleton loading.
        assertEquals("/storage/emulated/0/Download", after.path)
        assertTrue(after.entries.isEmpty())
        assertTrue(after.loading)
    }

    @Test
    fun navigateWithCacheShowsInstantly() {
        val after = FolderNavState<String>("/a", listOf("x"))
            .navigate("/b", cached = listOf("y"))
        assertEquals(listOf("y"), after.entries)
        assertFalse(after.loading)
    }

    @Test
    fun lateResultForOldFolderDropped() {
        val state = FolderNavState<String>("/a", listOf("x")).navigate("/b")
        val stale = state.accept("/a", listOf("old"))
        assertEquals("/b", stale.path)
        assertTrue(stale.entries.isEmpty())
        assertTrue(stale.loading)
        val fresh = state.accept("/b", listOf("new"))
        assertEquals(listOf("new"), fresh.entries)
        assertFalse(fresh.loading)
    }

    @Test
    fun inMemoryFilterSortHiddenNoDisk() {
        fun e(name: String, dir: Boolean, size: Long, mod: Long) =
            StorageEntry(File("/x/$name"), name, "/x/$name", dir, "", size, mod)
        val entries = listOf(
            e("b.zip", false, 200, 2), e("Afolder", true, 0, 1),
            e(".hidden", false, 50, 3), e("a.img", false, 100, 4),
        )
        assertEquals(
            listOf("Afolder", "a.img", "b.zip"),
            PickerLogic.filterEntries(entries, "", PickerSort.NAME, false).map { it.name },
        )
        assertEquals(
            listOf("Afolder", "b.zip", "a.img", ".hidden"),
            PickerLogic.filterEntries(entries, "", PickerSort.SIZE, true).map { it.name },
        )
        assertEquals(
            listOf("b.zip"),
            PickerLogic.filterEntries(entries, "ZIP", PickerSort.NAME, true).map { it.name },
        )
    }

    @Test
    fun navigationEventClassOnClasspath() {
        // vc20 crash: NoClassDefFoundError NavigationEventDispatcherOwner.
        // The class must resolve from the app's runtime dependencies.
        val cls = Class.forName("androidx.navigationevent.NavigationEventDispatcherOwner")
        assertEquals("androidx.navigationevent.NavigationEventDispatcherOwner", cls.name)
    }
}
