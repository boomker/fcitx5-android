/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.core.data.DataManager
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.utils.readBounded
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class LuaEntry(
    val id: String,
    val metadata: LuaMetadata?,
    val enabled: Boolean,
    val imported: Boolean,
    val shortcut: String?,
    val dateTimeValid: Boolean,
) {
    val builtin get() = LuaPlugin.entries.find { it.id == id }
}

/** imeapi reads active.tsv and the optional datetime.tsv. installed.tsv also retains disabled sources. */
internal class LuaPluginStore(
    private val configDir: File,
    private val directory: File,
    private val validate: (String, ByteArray) -> String,
) {
    private val installed = directory.resolve(INDEX)
    private val active = directory.resolve("active.tsv")
    private val settings = directory.resolve(DATETIME)
    private fun marker(id: String) = configDir.resolve("lua/disabled/$id.disabled")

    private data class State(val scripts: Map<String, String>, val disabled: Set<String>) {
        val ids get() = (builtinIds + scripts.keys).sorted()
        val bits get() = builtinIds.joinToString("") { if (it in disabled) "0" else "1" }
        fun index(legacy: Boolean = false) = ids.filterNot {
            legacy && it == LuaPlugin.Timestamp.id && it !in scripts
        }.joinToString("", transform = { id ->
            "$id\t${scripts[id] ?: "-"}\t${if (id in disabled) 0 else 1}\n"
        })

        fun manifest(token: String) = buildString {
            appendLine(token)
            for ((id, digest) in scripts.toSortedMap()) {
                if (id !in disabled) appendLine("$id\t$digest")
            }
        }
    }

    private fun readIndex(file: File): State {
        val text = file.inputStream().use { it.readBounded(LuaSource.MAX_BYTES) }
            .decodeToString(throwOnInvalidSequence = true)
        val scripts = mutableMapOf<String, String>()
        val disabled = mutableSetOf<String>()
        for (line in text.removeSuffix("\n").lines()) {
            val parts = line.split('\t')
            require(parts.size == 3)
            val (id, hash, state) = parts
            require(LuaSource.validId.matches(id))
            if (hash != "-") {
                require(digestPattern.matches(hash))
                scripts[id] = hash
            }
            if (state == "0") disabled += id
        }
        // A three-plugin installation could already own pinyin.timestamp as a user script.
        return State(scripts, disabled).also { require(it.index() == text || it.index(legacy = true) == text) }
    }

    private fun current(): State {
        val scripts = if (installed.exists()) readIndex(installed).scripts else emptyMap()
        return State(scripts, (builtinIds + scripts.keys).filterTo(mutableSetOf()) { marker(it).isFile })
    }

    private fun File.readSettings() = inputStream().use { it.readBounded(256) }

    fun dateTime(): LuaDateTime = synchronized(lock) {
        if (settings.exists()) LuaDateTime.decode(settings.readSettings()) else LuaDateTime()
    }

    fun setDateTime(value: LuaDateTime, reload: (String) -> Boolean) = synchronized(lock) {
        if (dateTime() == value) return@synchronized
        updateDateTime(value, reload)
    }

    /** Explicit recovery path; unlike normal edits, this may replace an invalid settings file. */
    fun resetDateTime(reload: (String) -> Boolean) = synchronized(lock) {
        updateDateTime(LuaDateTime(), reload)
    }

    private fun updateDateTime(value: LuaDateTime, reload: (String) -> Boolean) {
        val state = current()
        apply(state, state, reload, value)
    }

    fun contains(id: String): Boolean = synchronized(lock) { id in current().ids }

    fun enabled(): Set<LuaPlugin> = synchronized(lock) {
        LuaPlugin.entries.filterTo(mutableSetOf()) { !marker(it.id).isFile }
    }

    private fun readScript(dir: File, id: String, digest: String): LuaSource =
        dir.resolve("$id.$digest.lua").inputStream().use(LuaSource::read).also {
            require(it.id == id && it.digest == digest)
        }

    private fun State.source(id: String, openAsset: (String) -> InputStream): LuaSource {
        scripts[id]?.let { return readScript(directory, id, it) }
        val builtin = LuaPlugin.entries.single { it.id == id }
        return openAsset(builtin.assetPath).use(LuaSource::read).also { require(it.id == id) }
    }

    fun export(id: String, openAsset: (String) -> InputStream) = synchronized(lock) {
        current().source(id, openAsset).bytes
    }

    fun entries(openAsset: (String) -> InputStream): List<LuaEntry> = synchronized(lock) {
        val state = current()
        val dateTime = runCatching { dateTime() }.getOrNull()
        (displayBuiltinIds + state.scripts.keys.filterNot { it in builtinIds }.sorted()).map { id ->
            val digest = state.scripts[id]
            // Only the catalog can show a damaged installation by its indexed ID.
            // Never substitute the APK's metadata for an unreadable override.
            val metadata = if (digest == null) state.source(id, openAsset).metadata else try {
                readScript(directory, id, digest).metadata
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: NoSuchElementException) {
                null // Missing required header field.
            }
            LuaEntry(id, metadata, id !in state.disabled, digest != null,
                dateTime?.let { config -> LuaPlugin.entries.find { it.id == id }?.let(config::shortcut) },
                dateTime != null)
        }
    }

    fun setEnabled(plugin: LuaPlugin, enabled: Boolean, reload: (String) -> Boolean) =
        setEnabled(plugin.id, enabled, reload)

    fun setEnabled(id: String, enabled: Boolean, reload: (String) -> Boolean) = synchronized(lock) {
        val old = current()
        require(id in old.ids)
        if (enabled == (id !in old.disabled)) return@synchronized
        if (enabled) old.scripts[id]?.let { verify(readScript(directory, id, it)) }
        apply(old, old.copy(disabled = if (enabled) old.disabled - id else old.disabled + id), reload)
    }

    private fun verify(source: LuaSource) {
        val error = validate(source.id, source.bytes)
        require(error.isEmpty()) { error }
    }

    /** A null target means Add. Replacing an existing ID requires a targeted confirmation. */
    fun install(source: LuaSource, target: String?, reload: (String) -> Boolean) = synchronized(lock) {
        val old = current()
        val id = source.id
        if (target == null) require(id !in old.ids) else require(id == target && id in old.ids)
        verify(source)
        val file = directory.resolve(source.fileName)
        file.replace(source.bytes)
        apply(old, old.copy(scripts = old.scripts + (id to source.digest)), reload)
    }

    fun restoreBuiltin(id: String, reload: (String) -> Boolean) = synchronized(lock) {
        require(id in builtinIds)
        val old = current()
        require(id in old.scripts)
        apply(old, old.copy(scripts = old.scripts - id), reload)
    }

    fun uninstall(id: String, reload: (String) -> Boolean) = synchronized(lock) {
        val old = current()
        require(id !in builtinIds && id in old.scripts)
        apply(old, State(old.scripts - id, old.disabled - id), reload)
    }

    private fun File.replace(bytes: ByteArray?) {
        if (bytes == null) {
            if (exists()) check(delete())
            return
        }
        parentFile!!.mkdirs()
        val tmp = File.createTempFile("lua", ".tmp", parentFile)
        try {
            tmp.writeBytes(bytes)
            check(tmp.renameTo(this))
        } finally {
            tmp.delete()
        }
    }

    private fun writeMarkers(ids: Set<String>, disabled: Set<String>) {
        for (id in ids) {
            val file = marker(id)
            if (id in disabled) {
                file.parentFile!!.mkdirs()
                if (!file.isFile) check(file.createNewFile())
            } else if (file.isFile) check(file.delete())
        }
    }

    private fun State.discardReplacedBy(other: State) {
        for ((id, hash) in scripts) {
            if (other.scripts[id] != hash) directory.resolve("$id.$hash.lua").delete()
        }
    }

    /** Keep old immutable bodies until both the native readback and any restore work succeed. */
    private fun apply(
        old: State, next: State, reload: (String) -> Boolean,
        dateTime: LuaDateTime? = null, after: () -> Unit = {},
    ) {
        val previous = active.takeIf { it.isFile }?.readBytes()
        val previousIndex = installed.takeIf { it.isFile }?.readBytes()
        val previousSettings = if (dateTime != null && settings.exists()) settings.readSettings() else null
        val token = if (previous != null || next.scripts.isNotEmpty() || dateTime != null) {
            UUID.randomUUID().toString().replace("-", "")
        } else null
        val ids = (old.ids + next.ids).toSet()
        val previousDisabled = ids.filterTo(mutableSetOf()) { marker(it).isFile }
        var reloading = false
        try {
            writeMarkers(ids, next.disabled)
            if (dateTime != null) {
                settings.replace(dateTime.takeUnless { it == LuaDateTime() }?.encode()?.toByteArray())
                check(this.dateTime() == dateTime)
            }
            if (token != null) {
                val index = next.index().toByteArray()
                require(index.size <= LuaSource.MAX_BYTES)
                installed.replace(index)
                active.replace(next.manifest(token).toByteArray())
            }
            reloading = true
            check(reload(next.bits + (token?.let { ":$it" } ?: ""))) { "imeapi did not apply Lua plugins" }
            after()
        } catch (failure: Throwable) {
            fun rollback(action: () -> Unit) = runCatching(action).onFailure(failure::addSuppressed)
            rollback { writeMarkers(ids, previousDisabled) }
            if (dateTime != null) rollback { settings.replace(previousSettings) }
            if (token != null) {
                rollback { installed.replace(previousIndex) }
                rollback { active.replace(previous) }
            }
            if (reloading) rollback {
                val suffix = previous?.let { ":" + it.decodeToString().substringBefore('\n') }.orEmpty()
                check(reload(old.bits + suffix)) { "Could not restore imeapi" }
            }
            next.discardReplacedBy(old)
            throw failure
        }
        old.discardReplacedBy(next)
    }

    fun backup(zip: ZipOutputStream) = synchronized(lock) {
        val state = current()
        zip.putNextEntry(ZipEntry("$DIR/$INDEX"))
        zip.write(state.index().toByteArray())
        zip.putNextEntry(ZipEntry("$DIR/$DATETIME"))
        zip.write(dateTime().encode().toByteArray())
        for ((id, hash) in state.scripts) {
            val source = readScript(directory, id, hash)
            zip.putNextEntry(ZipEntry("$DIR/${source.fileName}"))
            zip.write(source.bytes)
        }
    }

    /** Validate even disabled scripts before touching live data. Never import a runtime manifest. */
    fun restore(
        root: File,
        reload: (String) -> Boolean,
        requireSnapshot: Boolean = false,
        copyOtherData: () -> Unit,
    ) = synchronized(lock) {
        val dir = root.resolve(DIR)
        require(!requireSnapshot || dir.isDirectory)
        val external = root.resolve("external")
        val config = external.resolve("config/lua")
        require(!external.exists() || external.isDirectory)
        external.walkTopDown().forEach { file ->
            val path = file.relativeTo(external).invariantSeparatorsPath
            require(!isLuaPath(path) || path == "config/lua" || path.startsWith("config/lua/"))
        }
        val old = current()
        val snapshot = dir.resolve(DATETIME)
        val dateTime = if (snapshot.exists()) LuaDateTime.decode(snapshot.readSettings()) else null
        val next = if (dir.exists()) {
            require(!config.exists())
            val state = readIndex(dir.resolve(INDEX))
            val expected = state.scripts.map { (id, hash) -> "$id.$hash.lua" }.toSet() + INDEX
            require(dir.list()?.toSet() == if (dateTime == null) expected else expected + DATETIME)
            for ((id, hash) in state.scripts) verify(readScript(dir, id, hash))
            state
        } else {
            // Phase-one backups contain only built-in markers. Keep locally installed scripts.
            if (config.exists()) {
                require(config.isDirectory && config.listFiles()!!.all { it.isDirectory && it.name == "disabled" })
            }
            val markers = config.resolve("disabled").listFiles().orEmpty()
            val disabled = markers.map { file ->
                val id = file.name.removeSuffix(".disabled")
                require(file.isFile && file.length() == 0L && file.name == "$id.disabled" && id in builtinIds)
                id
            }
            if (config.exists()) old.copy(disabled = old.disabled - legacyIds + disabled) else old
        }
        // The generic merge must never copy marker files over the just-restored state.
        if (config.exists()) check(config.deleteRecursively())
        if (dir.exists()) {
            try {
                for ((id, hash) in next.scripts) {
                    val source = readScript(dir, id, hash)
                    directory.resolve(source.fileName).replace(source.bytes)
                }
            } catch (failure: Throwable) {
                next.discardReplacedBy(old)
                throw failure
            }
        }
        apply(old, next, reload, dateTime = dateTime, after = copyOtherData)
    }

    companion object {
        private val lock = Any()
        val builtinIds = LuaPlugin.entries.map { it.id }.toSet()
        val displayBuiltinIds = listOf(
            LuaPlugin.Date.id, LuaPlugin.Time.id, LuaPlugin.Timestamp.id, LuaPlugin.Symbol.id,
        )
        private val digestPattern = Regex("[0-9a-f]{64}")
        private val legacyIds = builtinIds - LuaPlugin.Timestamp.id
        private const val DATETIME = "datetime.tsv"
        private const val INDEX = "installed.tsv"
        private const val DIR = "lua-plugins"

        // FCITX_DATA_HOME and LUA_PATH both point inside external/data. Do not merge a
        // repackaged archive into any extension/module directory, even with different casing.
        private val luaPaths = listOf("config/lua", "data/lua", "data/fcitx5/lua", ".local/share/fcitx5/lua", DIR)
        fun isLuaPath(path: String): Boolean = luaPaths.any {
            path.equals(it, ignoreCase = true) || path.startsWith("$it/", ignoreCase = true)
        }

        fun appStore(): LuaPluginStore {
            val context = FcitxApplication.getInstance().directBootAwareContext
            return LuaPluginStore(
                File(context.getExternalFilesDir(null) ?: context.filesDir, "config"),
                DataManager.dataDir.resolve(DIR), FcitxDaemon::validateLuaPlugin,
            )
        }
    }
}
