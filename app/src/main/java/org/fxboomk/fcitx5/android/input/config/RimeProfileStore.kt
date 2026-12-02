/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.config

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/** Manages named directories beside data/rime and keeps older UUID profiles readable. */
class RimeProfileStore(private val dataRoot: File) {

    data class Profile(
        val id: String,
        val name: String,
        val dataDir: File,
        val isDefault: Boolean,
        val isActive: Boolean
    )

    private val profilesDir = File(dataRoot, PROFILES_DIR_NAME)

    @Synchronized
    fun list(defaultName: String): List<Profile> {
        val activeDirectory = activeDataDir(dataRoot).canonicalFile
        val defaultProfile = Profile(
            id = DEFAULT_ID,
            name = readName(defaultMetadataFile, readName(legacyDefaultMetadataFile, defaultName)),
            dataDir = File(dataRoot, LEGACY_DIR_NAME),
            isDefault = true,
            isActive = activeDirectory == File(dataRoot, LEGACY_DIR_NAME).canonicalFile
        )
        val additional = linkedMapOf<String, File>()
        dataRoot.listFiles()
            .orEmpty()
            .forEach { directory ->
                val safe = safeDirectory(dataRoot, dataRoot, directory.name) ?: return@forEach
                val id = profileId(safe) ?: return@forEach
                additional[id] = safe
            }
        profilesDir.listFiles()
            .orEmpty()
            .filter { PROFILE_ID.matches(it.name) }
            .forEach { directory ->
                if (directory.name !in additional) {
                    safeDirectory(dataRoot, profilesDir, directory.name)?.let {
                        additional[directory.name] = it
                    }
                }
            }
        val additionalProfiles = additional.asSequence()
            .map { (id, directory) ->
                Profile(
                    id = id,
                    name = if (directory.name != id && File(directory, PROFILE_ID_FILE).isFile) directory.name else {
                        readName(File(directory, DISPLAY_NAME_FILE), id)
                    },
                    dataDir = directory,
                    isDefault = false,
                    isActive = directory == activeDirectory
                )
            }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .toList()
        return listOf(defaultProfile) + additionalProfiles
    }

    @Synchronized
    fun create(name: String, defaultName: String): Profile {
        val normalized = validateName(name)
        ensureDataRoot()
        ensureUniqueName(normalized, defaultName)
        ensureDirectoryAvailable(normalized)
        val id = "profile-${UUID.randomUUID()}"
        val directory = File(dataRoot, normalized)
        if (!directory.mkdir()) throw IOException("Could not create profile directory")
        try {
            writeAtomically(File(directory, PROFILE_ID_FILE), id)
            writeAtomically(File(directory, DISPLAY_NAME_FILE), normalized)
        } catch (error: Throwable) {
            directory.deleteRecursively()
            throw error
        }
        return list(defaultName).first { it.id == id }
    }

    @Synchronized
    fun rename(id: String, name: String, defaultName: String): Profile {
        val normalized = validateName(name)
        val profile = list(defaultName).firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Unknown Rime profile")
        ensureUniqueName(normalized, defaultName, exceptId = id)
        if (profile.isDefault) {
            writeAtomically(defaultMetadataFile, normalized)
            return list(defaultName).first { it.id == id }
        }

        val directory = requireProfileDirectory(id)
        ensureDirectoryAvailable(normalized, exceptDirectory = directory)
        val renamedDirectory = File(dataRoot, normalized)
        val moved = directory.parentFile != dataRoot.canonicalFile || directory.name != normalized
        if (moved && !directory.renameTo(renamedDirectory)) {
            throw IOException("Could not rename profile directory")
        }
        try {
            writeAtomically(File(renamedDirectory, PROFILE_ID_FILE), id)
            writeAtomically(File(renamedDirectory, DISPLAY_NAME_FILE), normalized)
            if (profile.isActive) writeActiveDirectory(renamedDirectory)
        } catch (error: Throwable) {
            try {
                if (moved && !renamedDirectory.renameTo(directory)) {
                    throw IOException("Could not restore profile directory")
                }
                writeAtomically(File(directory, DISPLAY_NAME_FILE), profile.name)
                if (profile.isActive) writeActiveDirectory(directory)
            } catch (rollbackError: Throwable) {
                error.addSuppressed(rollbackError)
            }
            throw error
        }
        return list(defaultName).first { it.id == id }
    }

    @Synchronized
    fun delete(id: String, defaultName: String) {
        val profile = list(defaultName).firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Unknown Rime profile")
        require(!profile.isDefault) { "The default Rime profile cannot be deleted" }
        require(!profile.isActive) { "The active Rime profile cannot be deleted" }
        val directory = requireProfileDirectory(id)
        if (!directory.deleteRecursively()) throw IOException("Could not delete profile directory")
    }

    @Synchronized
    fun select(id: String, defaultName: String) {
        val profile = list(defaultName).firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Unknown Rime profile")
        ensureDataRoot()
        val directory = if (profile.isDefault) profile.dataDir else requireProfileDirectory(id)
        writeActiveDirectory(directory)
    }

    private val defaultMetadataFile: File
        get() = File(dataRoot, DEFAULT_NAME_FILE)

    private val legacyDefaultMetadataFile: File
        get() = File(File(profilesDir, DEFAULT_ID), DISPLAY_NAME_FILE)

    private val activeMarker: File
        get() = File(dataRoot, ACTIVE_PROFILE_FILE)

    private fun ensureDataRoot() {
        if (!dataRoot.isDirectory && !dataRoot.mkdirs() && !dataRoot.isDirectory) {
            throw IOException("Could not create Rime data root")
        }
    }

    private fun requireProfileDirectory(id: String): File =
        dataRoot.listFiles().orEmpty().firstNotNullOfOrNull { directory ->
            safeDirectory(dataRoot, dataRoot, directory.name)?.takeIf { profileId(it) == id }
        } ?: safeDirectory(dataRoot, profilesDir, id)?.takeIf { PROFILE_ID.matches(id) }
            ?: throw IllegalArgumentException("Invalid Rime profile")

    private fun writeActiveDirectory(directory: File) {
        val relativePath = directory.canonicalFile.relativeTo(dataRoot.canonicalFile)
            .invariantSeparatorsPath
        writeAtomically(activeMarker, relativePath)
    }

    private fun validateName(name: String): String {
        val normalized = name.trim()
        require(isValidDirectoryName(normalized)) { "Invalid Rime directory name" }
        return normalized
    }

    private fun ensureDirectoryAvailable(name: String, exceptDirectory: File? = null) {
        val exceptName = exceptDirectory?.takeIf {
            it.parentFile == dataRoot.canonicalFile
        }?.name
        require(dataRoot.listFiles().orEmpty().none {
            it.name != exceptName && it.name.equals(name, ignoreCase = true)
        }) { "A directory with this name already exists" }
    }

    private fun ensureUniqueName(name: String, defaultName: String, exceptId: String? = null) {
        require(list(defaultName).none {
            it.id != exceptId && it.name.equals(name, ignoreCase = true)
        }) { "A Rime profile with this name already exists" }
    }

    private fun readName(file: File, fallback: String): String =
        runCatching { file.readText(Charsets.UTF_8).trim().takeIf(String::isNotEmpty) }
            .getOrNull() ?: fallback

    private fun writeAtomically(file: File, content: String) {
        val parent = file.parentFile ?: throw IOException("Missing profile directory")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Could not create profile metadata directory")
        }
        val temporary = File(parent, "${file.name}.tmp-${UUID.randomUUID()}")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(content.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) throw IOException("Could not save profile metadata")
        } finally {
            temporary.delete()
        }
    }

    companion object {
        const val DEFAULT_ID = "default"
        private const val PROFILES_DIR_NAME = "rime-profiles"
        private const val LEGACY_DIR_NAME = "rime"
        private const val ACTIVE_MARKER_FILE = "active"
        private const val ACTIVE_PROFILE_FILE = ".rime-active-profile"
        private const val DEFAULT_NAME_FILE = ".rime-default-name"
        private const val DISPLAY_NAME_FILE = ".display-name"
        private const val PROFILE_ID_FILE = ".profile-id"
        private const val MAX_NAME_LENGTH = 64
        private const val MAX_MARKER_BYTES = 256
        private val PROFILE_ID = Regex("^profile-[A-Za-z0-9-]{1,72}$")

        fun isValidDirectoryName(name: String): Boolean =
            name.length in 1..MAX_NAME_LENGTH && isSafeComponent(name) &&
                !name.equals(LEGACY_DIR_NAME, ignoreCase = true) &&
                !name.equals(PROFILES_DIR_NAME, ignoreCase = true)

        /** Resolves exactly the directory native librime should use, without creating files. */
        fun activeDataDir(dataRoot: File): File {
            val defaultDirectory = File(dataRoot, LEGACY_DIR_NAME)
            val activeProfile = File(dataRoot, ACTIVE_PROFILE_FILE)
            if (activeProfile.exists()) {
                val path = readMarker(activeProfile)
                if (path == LEGACY_DIR_NAME) return defaultDirectory
                if (path != null) {
                    val prefix = "$PROFILES_DIR_NAME/"
                    if (path.startsWith(prefix)) {
                        val id = path.removePrefix(prefix)
                        if (PROFILE_ID.matches(id)) {
                            safeDirectory(dataRoot, File(dataRoot, PROFILES_DIR_NAME), id)?.let { return it }
                        }
                    } else {
                        safeDirectory(dataRoot, dataRoot, path)
                            ?.takeIf { profileId(it) != null }
                            ?.let { return it }
                    }
                }
                return defaultDirectory
            }

            val profiles = File(dataRoot, PROFILES_DIR_NAME)
            val marker = File(profiles, ACTIVE_MARKER_FILE)
            val id = readMarker(marker)
            if (id != null && PROFILE_ID.matches(id)) {
                val directDirectory = safeDirectory(dataRoot, dataRoot, id)
                if (directDirectory != null) return directDirectory
                val nestedDirectory = safeDirectory(dataRoot, profiles, id)
                if (nestedDirectory != null) return nestedDirectory
            }
            return defaultDirectory
        }

        private fun readMarker(file: File): String? = runCatching {
            file.takeIf { it.isFile && it.length() <= MAX_MARKER_BYTES }?.readText(Charsets.UTF_8)
        }.getOrNull()

        private fun profileId(directory: File): String? =
            readMarker(File(directory, PROFILE_ID_FILE))?.takeIf(PROFILE_ID::matches)
                ?: directory.name.takeIf(PROFILE_ID::matches)

        private fun isSafeComponent(name: String): Boolean =
            name.isNotEmpty() && !name.startsWith('.') &&
                name.none { it.isISOControl() || it == '/' || it == '\\' }

        private fun safeDirectory(dataRoot: File, parentDir: File, name: String): File? {
            if (!isSafeComponent(name)) return null
            val directory = File(parentDir, name)
            if (!directory.isDirectory) return null
            return runCatching {
                val root = dataRoot.canonicalFile
                val parent = parentDir.canonicalFile
                if (parent != root && (parent.name != PROFILES_DIR_NAME || parent.parentFile != root)) {
                    return@runCatching null
                }
                directory.canonicalFile.takeIf {
                    it.name == name && it.parentFile == parent
                }
            }.getOrNull()
        }
    }
}
