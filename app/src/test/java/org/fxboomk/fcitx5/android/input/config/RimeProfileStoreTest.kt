/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.config

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RimeProfileStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun keepsLegacyRimeDataAsDefaultProfile() {
        val dataRoot = temporaryFolder.newFolder("data")
        val legacyDir = File(dataRoot, "rime").apply { mkdirs() }
        File(legacyDir, "default.custom.yaml").writeText("patch: {}")
        val store = RimeProfileStore(dataRoot)

        val profiles = store.list(DEFAULT_NAME)

        assertEquals(1, profiles.size)
        assertEquals(RimeProfileStore.DEFAULT_ID, profiles.single().id)
        assertTrue(profiles.single().isDefault)
        assertTrue(profiles.single().isActive)
        assertEquals("patch: {}", File(legacyDir, "default.custom.yaml").readText())
        assertEquals(legacyDir.canonicalFile, profiles.single().dataDir.canonicalFile)
    }

    @Test
    fun createAndRenameUsesTheVisibleDirectoryNameAndKeepsItsIdentity() {
        val dataRoot = temporaryFolder.newFolder("data")
        val store = RimeProfileStore(dataRoot)
        val created = store.create("Work", DEFAULT_NAME)
        File(created.dataDir, "default.custom.yaml").writeText("patch: {}")

        assertEquals(File(dataRoot, "Work").canonicalFile, created.dataDir.canonicalFile)

        val renamed = store.rename(created.id, "Travel", DEFAULT_NAME)

        assertEquals("Travel", renamed.name)
        assertEquals(created.id, renamed.id)
        assertEquals(File(dataRoot, "Travel").canonicalFile, renamed.dataDir.canonicalFile)
        assertEquals(dataRoot.canonicalFile, renamed.dataDir.parentFile?.canonicalFile)
        assertFalse(created.dataDir.exists())
        assertEquals("patch: {}", File(renamed.dataDir, "default.custom.yaml").readText())
        assertTrue(renamed.dataDir.isDirectory)
    }

    @Test
    fun createsNamedSiblingsWithoutCreatingAProfilesContainer() {
        val dataRoot = temporaryFolder.newFolder("data")
        File(dataRoot, "rime").mkdir()
        val store = RimeProfileStore(dataRoot)

        store.list(DEFAULT_NAME)
        val created = store.create(" 中文方案 ", DEFAULT_NAME)

        assertEquals("中文方案", created.name)
        assertEquals(File(dataRoot, "中文方案").canonicalFile, created.dataDir.canonicalFile)
        assertEquals(setOf("rime", "中文方案"), dataRoot.listFiles()!!.map { it.name }.toSet())
        assertEquals(created.id, File(created.dataDir, ".profile-id").readText())
        assertEquals(created.id, RimeProfileStore(dataRoot).list(DEFAULT_NAME).single { !it.isDefault }.id)
    }

    @Test
    fun renamingTheActiveDirectoryKeepsTheRuntimeSelection() {
        val dataRoot = temporaryFolder.newFolder("data")
        val store = RimeProfileStore(dataRoot)
        val created = store.create("Work", DEFAULT_NAME)
        store.select(created.id, DEFAULT_NAME)

        val renamed = store.rename(created.id, "中文方案", DEFAULT_NAME)

        assertEquals(created.id, renamed.id)
        assertTrue(renamed.isActive)
        assertEquals(renamed.dataDir.canonicalFile, RimeProfileStore.activeDataDir(dataRoot).canonicalFile)
        assertEquals("中文方案", File(dataRoot, ".rime-active-profile").readText())
        assertFalse(created.dataDir.exists())
    }

    @Test
    fun renamingALegacyProfileMovesItBesideRimeWithoutLosingItsData() {
        val dataRoot = temporaryFolder.newFolder("data")
        val nested = File(dataRoot, "rime-profiles/profile-legacy").apply { mkdirs() }
        File(nested, ".display-name").writeText("Legacy")
        File(nested, "legacy.schema.yaml").writeText("schema: {schema_id: legacy}")
        File(nested.parentFile, "active").writeText("profile-legacy")

        val renamed = RimeProfileStore(dataRoot).rename("profile-legacy", "Named", DEFAULT_NAME)

        assertEquals("profile-legacy", renamed.id)
        assertEquals(File(dataRoot, "Named").canonicalFile, renamed.dataDir.canonicalFile)
        assertTrue(renamed.isActive)
        assertFalse(nested.exists())
        assertEquals("schema: {schema_id: legacy}", File(renamed.dataDir, "legacy.schema.yaml").readText())
        assertEquals(renamed.dataDir.canonicalFile, RimeProfileStore.activeDataDir(dataRoot).canonicalFile)
    }

    @Test
    fun defaultSelectionOverridesALegacyMarkerWithoutChangingLegacyData() {
        val dataRoot = temporaryFolder.newFolder("data")
        val nested = File(dataRoot, "rime-profiles/profile-legacy").apply { mkdirs() }
        File(nested.parentFile, "active").writeText("profile-legacy")
        val store = RimeProfileStore(dataRoot)

        store.select(RimeProfileStore.DEFAULT_ID, DEFAULT_NAME)

        assertEquals("rime", File(dataRoot, ".rime-active-profile").readText())
        assertEquals(File(dataRoot, "rime").canonicalFile, RimeProfileStore.activeDataDir(dataRoot).canonicalFile)
        assertTrue(nested.isDirectory)
    }

    @Test
    fun keepsExistingNestedProfilesAvailable() {
        val dataRoot = temporaryFolder.newFolder("data")
        val nested = File(dataRoot, "rime-profiles/profile-legacy").apply { mkdirs() }
        File(nested, ".display-name").writeText("Legacy")
        File(nested.parentFile, "active").writeText("profile-legacy")

        val profiles = RimeProfileStore(dataRoot).list(DEFAULT_NAME)

        assertEquals(nested.canonicalFile, profiles.single { it.id == "profile-legacy" }.dataDir.canonicalFile)
        assertEquals(nested.canonicalFile, RimeProfileStore.activeDataDir(dataRoot).canonicalFile)
    }

    @Test
    fun keepsLegacyDisplayNamesWhenIdentityMetadataExists() {
        val dataRoot = temporaryFolder.newFolder("data")
        val legacy = File(dataRoot, "profile-legacy").apply { mkdir() }
        File(legacy, ".display-name").writeText("Legacy")
        File(legacy, ".profile-id").writeText("profile-legacy")

        val profile = RimeProfileStore(dataRoot).list(DEFAULT_NAME).single { !it.isDefault }

        assertEquals("profile-legacy", profile.id)
        assertEquals("Legacy", profile.name)
        assertEquals(legacy.canonicalFile, profile.dataDir.canonicalFile)
    }

    @Test
    fun selectingProfilesChangesActiveDirectoryAndDefaultSelectionClearsMarker() {
        val dataRoot = temporaryFolder.newFolder("data")
        val store = RimeProfileStore(dataRoot)
        val profile = store.create("Work", DEFAULT_NAME)

        store.select(profile.id, DEFAULT_NAME)

        assertEquals(profile.dataDir.canonicalFile, RimeProfileStore.activeDataDir(dataRoot).canonicalFile)
        assertEquals(profile.id, store.list(DEFAULT_NAME).single { it.isActive }.id)

        store.select(RimeProfileStore.DEFAULT_ID, DEFAULT_NAME)

        assertEquals(File(dataRoot, "rime").canonicalFile, RimeProfileStore.activeDataDir(dataRoot).canonicalFile)
        assertFalse(File(dataRoot, "rime-profiles/active").exists())
    }

    @Test
    fun refusesDeletingDefaultOrActiveProfilesButDeletesInactiveProfiles() {
        val store = RimeProfileStore(temporaryFolder.newFolder("data"))
        val first = store.create("First", DEFAULT_NAME)
        val second = store.create("Second", DEFAULT_NAME)

        assertFails { store.delete(RimeProfileStore.DEFAULT_ID, DEFAULT_NAME) }
        store.delete(first.id, DEFAULT_NAME)
        assertFalse(first.dataDir.exists())
        store.select(second.id, DEFAULT_NAME)
        assertFails { store.delete(second.id, DEFAULT_NAME) }
        store.select(RimeProfileStore.DEFAULT_ID, DEFAULT_NAME)
        store.delete(second.id, DEFAULT_NAME)
        assertTrue(store.list(DEFAULT_NAME).none { it.id == second.id })
        assertFalse(second.dataDir.exists())
    }

    @Test
    fun rejectsUnsafeAndDuplicateNames() {
        val dataRoot = temporaryFolder.newFolder("data")
        val store = RimeProfileStore(dataRoot)

        assertFails { store.create("  ", DEFAULT_NAME) }
        assertFails { store.create("../outside", DEFAULT_NAME) }
        assertFails { store.create(".", DEFAULT_NAME) }
        assertFails { store.create("..", DEFAULT_NAME) }
        assertFails { store.create(".hidden", DEFAULT_NAME) }
        assertFails { store.create("rime", DEFAULT_NAME) }
        assertFails { store.create("rime-profiles", DEFAULT_NAME) }
        File(dataRoot, "pinyin").mkdir()
        assertFails { store.create("pinyin", DEFAULT_NAME) }
        assertFails { store.create(DEFAULT_NAME.lowercase(), DEFAULT_NAME) }
        val profile = store.create("Work", DEFAULT_NAME)
        val renamed = store.rename(profile.id, "work", DEFAULT_NAME)
        assertEquals("work", renamed.name)
        val another = store.create("Travel", DEFAULT_NAME)
        assertFails { store.rename(another.id, "WORK", DEFAULT_NAME) }
        assertEquals("Travel", store.list(DEFAULT_NAME).first { it.id == another.id }.name)
    }

    @Test
    fun invalidActiveMarkerFallsBackToLegacyDirectory() {
        val dataRoot = temporaryFolder.newFolder("data")
        val profilesDir = File(dataRoot, "rime-profiles").apply { mkdirs() }
        File(profilesDir, "active").writeText("../../outside")

        assertEquals(
            File(dataRoot, "rime").canonicalFile,
            RimeProfileStore.activeDataDir(dataRoot).canonicalFile
        )
        assertFalse(File(temporaryFolder.root, "outside").exists())
    }

    private fun assertFails(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected operation to fail")
        } catch (_: IllegalArgumentException) {
            // Expected validation or profile-protection failure.
        }
    }

    private companion object {
        const val DEFAULT_NAME = "Default Rime data"
    }
}
