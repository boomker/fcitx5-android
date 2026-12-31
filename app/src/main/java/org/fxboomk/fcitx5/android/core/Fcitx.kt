/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.core

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Message
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.common.PluginMessage
import org.fxboomk.fcitx5.android.core.data.DataManager
import org.fxboomk.fcitx5.android.data.CountryFlagHistory
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardManager
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeStore
import org.fxboomk.fcitx5.android.data.pinyin.ShuangpinSchemeMigration
import org.fxboomk.fcitx5.android.input.keyboard.ShuangpinKeyboardLayout
import org.fxboomk.fcitx5.android.input.keyboard.ShuangpinKeyboardLayouts
import org.fxboomk.fcitx5.android.utils.AppLanguage
import org.fxboomk.fcitx5.android.utils.FlagEmoji
import org.fxboomk.fcitx5.android.utils.ImmutableGraph
import org.fxboomk.fcitx5.android.utils.Locales
import org.fxboomk.fcitx5.android.utils.appContext
import org.fxboomk.fcitx5.android.utils.toast
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArrayList

private fun decorateInputMethod(entry: InputMethodEntry): InputMethodEntry =
    if (CustomShuangpinSchemeStore.isCustomScheme(entry.uniqueName)) {
        entry.copy(
            name = CustomShuangpinSchemeStore.displayName(
                FcitxApplication.getInstance().appLocaleContext
            )
        )
    } else {
        entry
    }

/**
 * Do not use this class directly, accessing fcitx via daemon instead
 */
class Fcitx(private val context: Context) : FcitxAPI, FcitxLifecycleOwner {

    private val lifecycleRegistry = FcitxLifecycleRegistry()

    override val eventFlow = eventFlow_.asSharedFlow()

    override val isReady
        get() = lifecycle.currentState == FcitxLifecycle.State.READY

    override var inputMethodEntryCached =
        InputMethodEntry(context.getString(R.string._not_available_))
        private set

    override var statusAreaActionsCached: Array<Action> = emptyArray()
        private set

    override var clientPreeditCached = FormattedText.Empty
        private set

    override var inputPanelCached = FcitxEvent.InputPanelEvent.Data()
        private set

    private val predictionCandidateSnapshot = PredictionCandidateSnapshot()

    // TODO: custom log rule
    override fun setLogRule(verbose: Boolean) {
        setupLogStream(verbose)
    }

    // the computation is delayed to the first call of [getAddonReverseDependencies]
    private var addonGraph: ImmutableGraph<String, FcitxAPI.AddonDep>? = null

    private val addonReverseDependencies =
        mutableMapOf<String, List<Pair<String, FcitxAPI.AddonDep>>>()

    override fun getAddonReverseDependencies(addon: String) =
        (addonGraph ?: run { computeAddonGraph().also { addonGraph = it } }).let { graph ->
            addonReverseDependencies.computeIfAbsent(addon)
            {
                graph.bfs(it) { level, _, dep ->
                    // stop when the direct child is an optional dependency
                    dep == FcitxAPI.AddonDep.Required
                            || (level == 1 && dep == FcitxAPI.AddonDep.Optional)
                }
            }
        }

    override fun translate(str: String, domain: String) = getFcitxTranslation(domain, str)

    override suspend fun save() = withFcitxContext { saveFcitxState() }
    override suspend fun saveNonRimeState() =
        withFcitxContext { saveFcitxStateWithoutRime() }
    internal fun validateLuaPlugin(id: String, source: ByteArray) = validateFcitxLuaPlugin(id, source)

    internal suspend fun reloadLuaPlugins() = withFcitxContext { reloadFcitxLuaPlugins() }

    private fun loadBlockFile() = with(FcitxApplication.getInstance().directBootAwareContext) {
        loadBlockedCandidates((getExternalFilesDir(null) ?: filesDir).resolve("config").absolutePath)
    }

    private suspend fun reloadWithBlockedWords(reload: () -> Unit) = withContext(Dispatchers.IO) {
        blockedCandidateMutex.withLock {
            if (!isReady) return@withLock
            withContext(NonCancellable) {
                loadBlockFile()
                try {
                    withFcitxContext {
                        publishBlockedCandidates()
                        reload()
                    }
                } finally {
                    releaseBlockedCandidateUpdate()
                }
            }
        }
    }

    override suspend fun reloadConfig() = reloadWithBlockedWords { reloadFcitxConfig() }

    /**
     * Pull the latest input method status from the engine (name, subMode, ...)
     * and re-emit [FcitxEvent.IMChangeEvent] when it changed.
     *
     * Needed after saving settings that change the appearance of the current
     * input method (e.g. renaming the custom shuangpin scheme, toggling the
     * sub-mode label): the engine emits no event for such changes while no
     * input context is active, so the cached entry would stay stale.
     */
    override suspend fun refreshImEntry() {
        // inputMethodStatus reads the engine state via JNI, so it must run on
        // the fcitx dispatcher regardless of the caller's context.
        // Between state checks FcitxDispatcher.dispatch() throws
        // IllegalStateException if the native loop is being torn down (e.g.
        // the settings search box shows/hides the IME in quick succession);
        // an uncaught exception in runIfReady's coroutine would crash the
        // app, so fall back to the cached entry instead.
        val status = try {
            withFcitxContext { inputMethodStatus() }
        } catch (e: IllegalStateException) {
            Timber.w(e, "refreshImEntry: fcitx is not running")
            null
        }
        val entry = status ?: inputMethodEntryCached
        val decorated = decorateInputMethod(entry)
        if (decorated != inputMethodEntryCached) {
            inputMethodEntryCached = decorated
            eventFlow_.tryEmit(FcitxEvent.IMChangeEvent(decorated))
        }
    }

    override suspend fun sendKey(
        key: String,
        states: UInt,
        code: Int,
        up: Boolean,
        timestamp: Int
    ) =
        withFcitxContext { sendKeyToFcitxString(key, states.toInt(), code, up, timestamp) }

    override suspend fun sendKey(c: Char, states: UInt, code: Int, up: Boolean, timestamp: Int) =
        withFcitxContext { sendKeyToFcitxChar(c, states.toInt(), code, up, timestamp) }

    override suspend fun sendKey(sym: Int, states: UInt, code: Int, up: Boolean, timestamp: Int) =
        withFcitxContext { sendKeySymToFcitx(sym, states.toInt(), code, up, timestamp) }

    override suspend fun sendKey(
        sym: KeySym,
        states: KeyStates,
        code: Int,
        up: Boolean,
        timestamp: Int
    ) =
        withFcitxContext { sendKeySymToFcitx(sym.sym, states.toInt(), code, up, timestamp) }

    override suspend fun select(idx: Int): Boolean = withFcitxContext { selectCandidate(idx) }
    override suspend fun setCandidateCursor(idx: Int): Boolean = withFcitxContext { setCandidateCursorNative(idx) }
    override suspend fun selectPrediction(idx: Int, expected: FcitxEvent.PagedCandidateEvent.Data): Boolean =
        withFcitxContext {
            if (clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty() ||
                !predictionCandidateSnapshot.consume(expected)
            ) {
                false
            } else {
                selectCandidate(idx)
            }
        }
    override suspend fun isEmpty(): Boolean = withFcitxContext { isInputPanelEmpty() }
    override suspend fun reset() = withFcitxContext { resetInputContext() }
    override suspend fun moveCursor(position: Int) = withFcitxContext { repositionCursor(position) }
    override suspend fun availableIme() = withFcitxContext {
        (availableInputMethods() ?: emptyArray())
            .filter {
                it.uniqueName != ShuangpinSchemeMigration.LEGACY_UNIQUE_NAME &&
                    !CustomShuangpinSchemeStore.isStaleCustomEntry(it.uniqueName)
            }
            .map(::decorateInputMethod)
            .toTypedArray()
    }

    override suspend fun enabledIme() = withFcitxContext {
        (listInputMethods() ?: emptyArray()).map(::decorateInputMethod)
            .toTypedArray()
    }

    override suspend fun setEnabledIme(array: Array<String>) =
        withFcitxContext { setEnabledInputMethods(array) }

    override suspend fun renameIme(previousName: String, name: String) =
        withFcitxContext { renameEnabledInputMethod(previousName, name) }

    override suspend fun toggleIme() = withFcitxContext { toggleInputMethod() }
    override suspend fun activateIme(ime: String) = withFcitxContext { setInputMethod(ime) }
    override suspend fun enumerateIme(forward: Boolean) =
        withFcitxContext { nextInputMethod(forward) }

    override suspend fun currentIme() = withFcitxContext {
        decorateInputMethod(inputMethodStatus() ?: inputMethodEntryCached)
    }

    override suspend fun getGlobalConfig() = withFcitxContext {
        getFcitxGlobalConfig() ?: RawConfig()
    }

    override suspend fun setGlobalConfig(config: RawConfig) = withFcitxContext {
        setFcitxGlobalConfig(config)
    }

    override suspend fun getAddonConfig(addon: String) = withFcitxContext {
        getFcitxAddonConfig(addon) ?: RawConfig()
    }

    override suspend fun setAddonConfig(addon: String, config: RawConfig) = withFcitxContext {
        setFcitxAddonConfig(addon, config)
    }

    override suspend fun getAddonSubConfig(addon: String, path: String) = withFcitxContext {
        getFcitxAddonSubConfig(addon, path) ?: RawConfig()
    }

    override suspend fun setAddonSubConfig(addon: String, path: String, config: RawConfig) =
        withFcitxContext { setFcitxAddonSubConfig(addon, path, config) }

    override suspend fun getImConfig(key: String) = withFcitxContext {
        val config = getFcitxInputMethodConfig(key) ?: return@withFcitxContext RawConfig()
        if (applyCompactTypoDefault(config, ShuangpinKeyboardLayouts.read(key) ==
                ShuangpinKeyboardLayout.Compact18)) {
            setFcitxInputMethodConfig(key, config.findByName("cfg") ?: config)
            getFcitxInputMethodConfig(key) ?: config
        } else config
    }

    override suspend fun setImConfig(key: String, config: RawConfig) = withFcitxContext {
        setFcitxInputMethodConfig(key, config)
    }

    override suspend fun addons() = withFcitxContext { getFcitxAddons() ?: emptyArray() }
    override suspend fun setAddonState(name: Array<String>, state: BooleanArray) =
        reloadWithBlockedWords { setFcitxAddonState(name, state) }

    override suspend fun triggerQuickPhrase() = withFcitxContext { triggerQuickPhraseInput() }
    override suspend fun typeQuickPhraseText(text: String) =
        withFcitxContext { typeQuickPhraseInput(text.encodeToByteArray()) }
    override suspend fun triggerUnicode() = withFcitxContext { triggerUnicodeInput() }
    private suspend fun setClipboard(string: String, password: Boolean = false) =
        withFcitxContext { setFcitxClipboard(string, password) }

    override suspend fun focus(focus: Boolean) = withFcitxContext { focusInputContext(focus) }
    override suspend fun focusOutIn() = withFcitxContext { focusInputContextOutIn() }
    override suspend fun activate(uid: Int, pkgName: String) =
        withFcitxContext { activateInputContext(uid, pkgName) }

    override suspend fun deactivate(uid: Int) = withFcitxContext { deactivateInputContext(uid) }
    override suspend fun setCapFlags(flags: CapabilityFlags) =
        withFcitxContext { setCapabilityFlags(flags.toLong()) }

    override suspend fun statusArea(): Array<Action> =
        withFcitxContext { getFcitxStatusAreaActions() ?: emptyArray() }

    override suspend fun activateAction(id: Int) =
        withFcitxContext { activateUserInterfaceAction(id) }

    override suspend fun deployRime(): Boolean =
        withFcitxContext { deployFcitxRime() }

    override suspend fun rimeSchemaActions(): Array<Action> =
        withFcitxContext { getFcitxRimeSchemaActions() ?: emptyArray() }

    override suspend fun activateRimeSchemaAction(id: Int): Boolean =
        withFcitxContext { activateFcitxRimeSchemaAction(id) }

    override suspend fun getCandidates(offset: Int, limit: Int): Array<CandidateWord> =
        withFcitxContext { getFcitxCandidates(offset, limit) ?: emptyArray() }

    override suspend fun getWubiCodes(text: String): Array<String> =
        withFcitxContext { getFcitxWubiCodes(text.encodeToByteArray()) ?: emptyArray() }

    override suspend fun getExpandedCandidates(
        offset: Int,
        limit: Int,
        firstHiddenIndex: Int,
        excludedIndices: IntArray,
        visibleIndices: IntArray,
    ): Array<CandidateWord> = withFcitxContext {
        getFcitxExpandedCandidates(offset, limit, firstHiddenIndex, excludedIndices, visibleIndices) ?: emptyArray()
    }

    override suspend fun getCandidateViewportSnapshot(limit: Int, eligibleOnly: Boolean): CandidateViewportSnapshot =
        withFcitxContext {
            getFcitxCandidateViewportSnapshot(limit, eligibleOnly) ?: CandidateViewportSnapshot.Empty
        }

    override suspend fun setCandidateViewportIfCurrent(
        revision: Long,
        firstPageSize: Int,
        firstPageIndices: IntArray,
        firstSymbolIndex: Int,
    ): Boolean = withFcitxContext {
        setFcitxCandidateViewportIfCurrent(revision, firstPageSize, firstPageIndices, firstSymbolIndex)
    }

    private val blockedCandidateMutex = Mutex()

    // Keep the caller suspended through the atomic save, but let the dispatcher
    // process keys while the snapshot is written. Once admitted, a write must
    // be finalized even if the settings screen or IME gets dismissed.
    private suspend fun changeBlockedCandidates(
        words: List<String> = emptyList(),
        replacements: Map<String, BlockedWordReplacement> = emptyMap(),
        replacement: BlockedWordReplacement? = null,
        destinations: Int = 0,
        renameFrom: String? = null,
        prepare: () -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        // Deletion and clearing a rule must stay available for legacy data.
        if ((replacement != null || renameFrom != null) && !BlockedWordLimits.valid(words, replacement)) {
            return@withContext false
        }
        if (destinations > 0 && !BlockedWordLimits.valid(words, replacements, destinations)) {
            return@withContext false
        }
        val original = renameFrom?.encodeToByteArray()
        val encoded = Array(words.size) { words[it].encodeToByteArray() }
        // Only explicit per-word rules need these two parallel arrays.
        val inPhrases = if (replacements.isEmpty()) null else BooleanArray(words.size)
        val texts = inPhrases?.let { flags ->
            Array(words.size) { index ->
                replacements[words[index]]?.let { rule ->
                    flags[index] = rule.inPhrases
                    rule.text.encodeToByteArray()
                }
            }
        }
        blockedCandidateMutex.withLock {
            if (!isReady) return@withLock false
            withContext(NonCancellable) write@{
                if (!withFcitxContext { prepare() }) return@write false
                try {
                    if (!persistBlockedCandidates(encoded, texts, inPhrases, original)) return@write false
                    withFcitxContext { publishBlockedCandidates() }
                    true
                } finally {
                    // Release the previous set on IO, outside of the key event dispatcher.
                    releaseBlockedCandidateUpdate()
                }
            }
        }
    }

    override fun getBlockedWordRevision() = blockedWordRevision()

    override suspend fun getBlockedWordSnapshot(
        scheme: String, prediction: Boolean,
    ): BlockedWordSnapshot = withContext(Dispatchers.Default) {
        val values = readFcitxBlockedCandidates(scheme.encodeToByteArray(), prediction, true, true)
        if (values.isNullOrEmpty()) return@withContext BlockedWordSnapshot(emptyList(), emptyMap())
        // An empty word separates hidden entries from the replacement triples.
        val split = values.indexOf("")
        val rules = decodeBlockedRules(values, split + 1)
        val words = ArrayList<String>(split + rules.size)
        for (index in 0 until split) words.add(values[index])
        words.addAll(rules.keys)
        words.sort()
        BlockedWordSnapshot(words, rules)
    }

    override suspend fun getBlockedCandidates(scheme: String, prediction: Boolean): List<String> =
        withContext(Dispatchers.Default) {
            readFcitxBlockedCandidates(scheme.encodeToByteArray(), prediction, true, false)
                .orEmpty().sorted()
        }

    override suspend fun getBlockedWordReplacements(
        scheme: String, prediction: Boolean
    ): Map<String, BlockedWordReplacement> = withContext(Dispatchers.Default) {
        val values = readFcitxBlockedCandidates(scheme.encodeToByteArray(), prediction, false, true)
        decodeBlockedRules(values.orEmpty(), 0)
    }

    private fun decodeBlockedRules(values: Array<out String>, start: Int) =
        buildMap((values.size - start) / 3) {
            var i = start
            while (i + 2 < values.size) {
                put(values[i], BlockedWordReplacement(values[i + 1], values[i + 2] == "1"))
                i += 3
            }
        }

    override suspend fun setBlockedWordReplacement(
        scheme: String,
        prediction: Boolean,
        words: List<String>,
        replacement: BlockedWordReplacement?,
    ): Boolean {
        if (words.isEmpty()) return true
        if (words.any { it.isEmpty() || it.indexOf('\u0000') >= 0 }) return false
        if (replacement != null &&
            (replacement.text.isEmpty() || replacement.text.indexOf('\u0000') >= 0)) return false
        return changeBlockedCandidates(words, replacement = replacement) {
            prepareFcitxBlockedWordReplacement(
                scheme.encodeToByteArray(), prediction,
                replacement?.text?.encodeToByteArray() ?: byteArrayOf(),
                replacement?.inPhrases ?: false,
            )
        }
    }

    override suspend fun editBlockedWord(
        scheme: String, prediction: Boolean, original: String, words: List<String>,
        replacement: BlockedWordReplacement?,
    ): Boolean {
        if (original.isEmpty() || '\u0000' in original || words.isEmpty()) return false
        if (words.singleOrNull() == original) return setBlockedWordReplacement(scheme, prediction, words, replacement)
        if (words.any { it.isBlank() } || replacement?.text?.isEmpty() == true) return false
        return changeBlockedCandidates(words, replacement = replacement, renameFrom = original) {
            prepareFcitxBlockedWordReplacement(
                scheme.encodeToByteArray(), prediction,
                replacement?.text?.encodeToByteArray() ?: byteArrayOf(),
                replacement?.inPhrases ?: false,
            )
        }
    }

    override suspend fun addBlockedCandidate(scheme: String, prediction: Boolean, text: String): Boolean =
        addBlockedCandidates(scheme, !prediction, prediction, listOf(text))

    override suspend fun addBlockedCandidates(
        scheme: String, regular: Boolean, prediction: Boolean, words: List<String>,
        replacements: Map<String, BlockedWordReplacement>,
    ): Boolean {
        if (!regular && !prediction) return false
        return words.isEmpty() || changeBlockedCandidates(
            words, replacements, destinations = if (regular && prediction) 2 else 1,
        ) {
            prepareFcitxBlockedCandidates(scheme.encodeToByteArray(), regular, prediction, add = true)
        }
    }

    override suspend fun unblockCandidate(scheme: String, prediction: Boolean, text: String): Boolean =
        unblockCandidates(scheme, prediction, listOf(text))

    override suspend fun unblockCandidates(scheme: String, prediction: Boolean, words: List<String>): Boolean =
        words.isEmpty() || changeBlockedCandidates(words) {
            prepareFcitxBlockedCandidates(scheme.encodeToByteArray(), !prediction, prediction, add = false)
        }

    override suspend fun getCandidateActions(idx: Int): Array<CandidateAction> =
        withFcitxContext { getFcitxCandidateActions(idx) ?: emptyArray() }

    override suspend fun triggerCandidateAction(idx: Int, actionIdx: Int, isOnFirstPage: Boolean?) =
        withFcitxContext {
            triggerFcitxCandidateAction(idx, actionIdx, when (isOnFirstPage) {
                true -> 1
                false -> 0
                null -> -1
            })
        }

    override suspend fun getCandidateActionsIfCurrent(
        idx: Int,
        candidateText: String,
        allowOffPage: Boolean,
    ): Array<CandidateAction>? = withFcitxContext {
        getFcitxCandidateActionsIfCurrent(idx, candidateText.encodeToByteArray(), allowOffPage)
    }

    override suspend fun triggerCandidateActionIfCurrent(
        idx: Int,
        candidateText: String,
        actionId: Int,
        actionText: String,
        actionIcon: String,
        allowOffPage: Boolean,
    ): Boolean {
        fun trigger() = triggerFcitxCandidateActionIfCurrent(
            idx,
            candidateText.encodeToByteArray(),
            actionId,
            actionText.encodeToByteArray(),
            actionIcon.encodeToByteArray(),
            allowOffPage,
        )
        return if (actionIcon == "block-candidate") changeBlockedCandidates { trigger() }
        else withFcitxContext { trigger() }
    }

    override suspend fun setCandidatePagingMode(mode: Int) =
        withFcitxContext { setFcitxCandidatePagingMode(mode) }

    override suspend fun offsetCandidatePage(delta: Int) =
        withFcitxContext { offsetFcitxCandidatePage(delta) }

    override suspend fun triggerCandidateListTabAction(id: Int) =
        withFcitxContext { triggerFcitxCandidateListTabAction(id) }

    init {
        if (lifecycle.currentState != FcitxLifecycle.State.STOPPED)
            throw IllegalAccessException("Fcitx5 has already been created!")
    }


    override val lifecycle: FcitxLifecycle
        get() = lifecycleRegistry

    private companion object JNI {

        /**
         * called from native-lib
         */
        @Suppress("unused")
        @JvmStatic
        fun showToast(s: String) {
            ContextCompat.getMainExecutor(appContext).execute {
                appContext.toast(s)
            }
        }

        private val eventFlow_ =
            MutableSharedFlow<FcitxEvent<*>>(
                extraBufferCapacity = 15,
                onBufferOverflow = BufferOverflow.DROP_OLDEST
            )

        // we may need to modify the list during iteration
        // eg. remove the "first run" listener after first ReadyEvent
        private val fcitxEventHandlers = CopyOnWriteArrayList<(FcitxEvent<*>) -> Unit>()

        init {
            System.loadLibrary("native-lib")
        }

        @JvmStatic
        external fun setupLogStream(verbose: Boolean)

        @JvmStatic
        external fun startupFcitx(
            locale: String,
            flagRegion: String,
            appData: String,
            appLib: String,
            extData: String,
            extCache: String,
            extDomains: Array<String>
        )

        @JvmStatic
        external fun setRecentFlagRegion(region: String)

        @JvmStatic
        external fun getFcitxTranslation(domain: String, str: String): String

        @JvmStatic
        external fun exitFcitx()

        @JvmStatic
        external fun saveFcitxState()

        @JvmStatic
        external fun saveFcitxStateWithoutRime()

        @JvmStatic
        external fun reloadFcitxConfig()

        @JvmStatic
        external fun reloadFcitxLuaPlugins(): String?

        @JvmStatic
        external fun validateFcitxLuaPlugin(id: String, source: ByteArray): String

        @JvmStatic
        external fun sendKeyToFcitxString(
            key: String,
            state: Int,
            code: Int,
            up: Boolean,
            timestamp: Int
        )

        @JvmStatic
        external fun sendKeyToFcitxChar(c: Char, state: Int, code: Int, up: Boolean, timestamp: Int)

        @JvmStatic
        external fun sendKeySymToFcitx(sym: Int, state: Int, code: Int, up: Boolean, timestamp: Int)

        @JvmStatic
        external fun selectCandidate(idx: Int): Boolean

        @JvmStatic
        external fun setCandidateCursorNative(idx: Int): Boolean

        @JvmStatic
        external fun isInputPanelEmpty(): Boolean

        @JvmStatic
        external fun resetInputContext()

        @JvmStatic
        external fun repositionCursor(position: Int)

        @JvmStatic
        external fun toggleInputMethod()

        @JvmStatic
        external fun nextInputMethod(forward: Boolean)

        @JvmStatic
        external fun listInputMethods(): Array<InputMethodEntry>?

        @JvmStatic
        external fun inputMethodStatus(): InputMethodEntry?

        @JvmStatic
        external fun setInputMethod(ime: String)

        @JvmStatic
        external fun availableInputMethods(): Array<InputMethodEntry>?

        @JvmStatic
        external fun setEnabledInputMethods(array: Array<String>)

        @JvmStatic
        external fun renameEnabledInputMethod(previousName: String, name: String)

        @JvmStatic
        external fun getFcitxGlobalConfig(): RawConfig?

        @JvmStatic
        external fun getFcitxAddonConfig(addon: String): RawConfig?

        @JvmStatic
        external fun getFcitxAddonSubConfig(addon: String, path: String): RawConfig?

        @JvmStatic
        external fun getFcitxInputMethodConfig(im: String): RawConfig?

        @JvmStatic
        external fun setFcitxGlobalConfig(config: RawConfig)

        @JvmStatic
        external fun setFcitxAddonConfig(addon: String, config: RawConfig)

        @JvmStatic
        external fun setFcitxAddonSubConfig(addon: String, path: String, config: RawConfig)

        @JvmStatic
        external fun setFcitxInputMethodConfig(im: String, config: RawConfig)

        @JvmStatic
        external fun getFcitxAddons(): Array<AddonInfo>?

        @JvmStatic
        external fun setFcitxAddonState(name: Array<String>, state: BooleanArray)

        @JvmStatic
        external fun triggerQuickPhraseInput()

        @JvmStatic
        external fun typeQuickPhraseInput(text: ByteArray): Boolean

        @JvmStatic
        external fun triggerUnicodeInput()

        @JvmStatic
        external fun setFcitxClipboard(string: String, password: Boolean)

        @JvmStatic
        external fun focusInputContext(focus: Boolean)

        @JvmStatic
        external fun focusInputContextOutIn()

        @JvmStatic
        external fun activateInputContext(uid: Int, pkgName: String)

        @JvmStatic
        external fun deactivateInputContext(uid: Int)

        @JvmStatic
        external fun setCapabilityFlags(flags: Long)

        @JvmStatic
        external fun getFcitxStatusAreaActions(): Array<Action>?

        @JvmStatic
        external fun activateUserInterfaceAction(id: Int)

        @JvmStatic
        external fun deployFcitxRime(): Boolean

        @JvmStatic
        external fun getFcitxRimeSchemaActions(): Array<Action>?

        @JvmStatic
        external fun activateFcitxRimeSchemaAction(id: Int): Boolean

        @JvmStatic
        external fun getFcitxCandidates(offset: Int, limit: Int): Array<CandidateWord>?

        @JvmStatic
        external fun getFcitxWubiCodes(text: ByteArray): Array<String>?

        @JvmStatic
        external fun getFcitxExpandedCandidates(
            offset: Int,
            limit: Int,
            firstHiddenIndex: Int,
            excludedIndices: IntArray,
            visibleIndices: IntArray,
        ): Array<CandidateWord>?

        @JvmStatic
        external fun getFcitxCandidateViewportSnapshot(limit: Int, eligibleOnly: Boolean): CandidateViewportSnapshot?

        @JvmStatic
        external fun setFcitxCandidateViewportIfCurrent(
            revision: Long,
            firstPageSize: Int,
            firstPageIndices: IntArray,
            firstSymbolIndex: Int,
        ): Boolean

        @JvmStatic
        external fun loadBlockedCandidates(configDir: String)

        @JvmStatic
        external fun blockedWordRevision(): Long

        @JvmStatic
        external fun readFcitxBlockedCandidates(
            scheme: ByteArray, prediction: Boolean, words: Boolean, rules: Boolean,
        ): Array<String>?

        @JvmStatic
        external fun prepareFcitxBlockedWordReplacement(
            scheme: ByteArray, prediction: Boolean, replacement: ByteArray, inPhrases: Boolean
        ): Boolean

        @JvmStatic
        external fun prepareFcitxBlockedCandidates(
            scheme: ByteArray, regular: Boolean, prediction: Boolean, add: Boolean
        ): Boolean

        @JvmStatic
        external fun persistBlockedCandidates(
            words: Array<ByteArray>, replacements: Array<ByteArray?>?, inPhrases: BooleanArray?,
            renameFrom: ByteArray?,
        ): Boolean

        @JvmStatic
        external fun publishBlockedCandidates()

        @JvmStatic
        external fun releaseBlockedCandidateUpdate()

        @JvmStatic
        external fun getFcitxCandidateActions(idx: Int): Array<CandidateAction>?

        @JvmStatic
        external fun triggerFcitxCandidateAction(idx: Int, actionIdx: Int, isOnFirstPage: Int)

        // UTF-8 bytes preserve supplementary emoji when comparing native text.
        @JvmStatic
        external fun getFcitxCandidateActionsIfCurrent(
            idx: Int, candidateText: ByteArray, allowOffPage: Boolean
        ): Array<CandidateAction>?

        @JvmStatic
        external fun triggerFcitxCandidateActionIfCurrent(
            idx: Int,
            candidateText: ByteArray,
            actionId: Int,
            actionText: ByteArray,
            actionIcon: ByteArray,
            allowOffPage: Boolean,
        ): Boolean

        @JvmStatic
        external fun setFcitxCandidatePagingMode(mode: Int)

        @JvmStatic
        external fun offsetFcitxCandidatePage(delta: Int)

        @JvmStatic
        external fun triggerFcitxCandidateListTabAction(id: Int)

        @JvmStatic
        external fun loopOnce()

        @JvmStatic
        external fun scheduleEmpty()

        /**
         * Called from native-lib
         */
        @Suppress("unused")
        @JvmStatic
        fun handleFcitxEvent(type: Int, params: Array<Any>) {
            val event = FcitxEvent.create(type, params)
            // Decorate before dispatching: consumers of eventFlow receive the
            // event object directly, so decorating only the cached entry here
            // would still let a raw native name overwrite the UI (e.g. the
            // custom shuangpin space-key label).
            val dispatched = when (event) {
                is FcitxEvent.IMChangeEvent ->
                    FcitxEvent.IMChangeEvent(decorateInputMethod(event.data))
                else -> event
            }
            fcitxEventHandlers.forEach { it.invoke(dispatched) }
            eventFlow_.tryEmit(dispatched)
        }

        // will be called in fcitx main thread
        private fun onFirstRun() {
            Timber.i("onFirstRun")
        }

        /**
         * register a [FcitxEvent] handler that will fire before events go into [eventFlow_]
         */
        private fun registerFcitxEventHandler(handler: (FcitxEvent<*>) -> Unit) {
            if (fcitxEventHandlers.contains(handler)) return
            fcitxEventHandlers.add(handler)
        }

        private fun unregisterFcitxEventHandler(handler: (FcitxEvent<*>) -> Unit) {
            fcitxEventHandlers.remove(handler)
        }

    }

    private val dispatcher = FcitxDispatcher(object : FcitxDispatcher.FcitxController {
        override suspend fun nativeStartup() {
            DataManager.sync()
            // The dispatcher serializes restarts. No addon is accessed until
            // this load has finished and the ready event can safely be emitted.
            withContext(Dispatchers.IO) {
                loadBlockFile()
                releaseBlockedCandidateUpdate()
            }
            CustomShuangpinSchemeStore.ensureInitialized()
            val locale = Locales.fcitxLocale
            val dataDir = DataManager.dataDir.absolutePath
            val plugins = DataManager.getLoadedPlugins()
            val nativeLibDir = StringBuilder(context.applicationInfo.nativeLibraryDir)
            val extDomains = arrayListOf<String>()
            plugins.forEach {
                if (it.nativeLibraryDir.isNotBlank()) {
                    nativeLibDir.append(':')
                    nativeLibDir.append(it.nativeLibraryDir)
                }
                it.domain?.let { d ->
                    extDomains.add(d)
                }
            }
            Timber.d(
                """
               Starting fcitx with:
               locale=$locale
               dataDir=$dataDir
               nativeLibDir=$nativeLibDir
               extDomains=${extDomains.joinToString()}
            """.trimIndent()
            )
            with(FcitxApplication.getInstance().directBootAwareContext) {
                setRecentFlagRegion(CountryFlagHistory.shared.recentRegion)
                startupFcitx(
                    locale,
                    FlagEmoji.regionForLanguageTag(AppLanguage.currentLocaleTag(this)),
                    dataDir,
                    nativeLibDir.toString(),
                    (getExternalFilesDir(null) ?: filesDir).absolutePath,
                    (externalCacheDir ?: cacheDir).absolutePath,
                    extDomains.toTypedArray()
                )
            }
            migrateLegacyShuangpinInputMethod()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                lifecycle.launchWhenReady {
                    SubtypeManager.syncWith(enabledIme())
                }
            }
        }

        override fun nativeLoopOnce() {
            loopOnce()
        }

        override fun nativeScheduleEmpty() {
            scheduleEmpty()
        }

        override fun nativeExit() {
            exitFcitx()
        }

    })

    private suspend inline fun <T> withFcitxContext(crossinline block: suspend () -> T): T =
        withContext(dispatcher) {
            block()
        }

    @Keep
    private val onClipboardUpdate = ClipboardManager.OnClipboardUpdateListener { entry ->
        lifecycle.launchWhenReady { setClipboard(entry.text, entry.sensitive) }
        if (entry.source == ClipboardEntry.SOURCE_LOCAL && entry.text.isNotBlank()) {
            FcitxPluginServices.sendMessage(
                Message.obtain().apply {
                    what = PluginMessage.WHAT_LOCAL_CLIPBOARD_UPDATED
                    data = Bundle().apply {
                        putString(PluginMessage.KEY_CLIPBOARD_TEXT, entry.text)
                    }
                }
            )
        }
    }

    private val onCountryFlagSelected = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == CountryFlagHistory.PREFERENCE_KEY) {
            lifecycle.launchWhenReady {
                withFcitxContext { setRecentFlagRegion(CountryFlagHistory.shared.recentRegion) }
            }
        }
    }

    private fun computeAddonGraph() = runBlocking {
        addons().flatMap { a ->
            a.dependencies.map {
                ImmutableGraph.Edge(it, a.uniqueName, FcitxAPI.AddonDep.Required)
            } + a.optionalDependencies.map {
                ImmutableGraph.Edge(it, a.uniqueName, FcitxAPI.AddonDep.Optional)
            }
        }.let { ImmutableGraph(it) }
    }

    private var firstRun by AppPrefs.getInstance().internal.firstRun

    private fun handleFirstRunReadyEvent(event: FcitxEvent<*>) {
        if (event is FcitxEvent.ReadyEvent && firstRun) {
            firstRun = false
            // this method runs in same thread with `startupFcitx`
            // block it will also block fcitx
            onFirstRun()
            unregisterFcitxEventHandler(::handleFirstRunReadyEvent)
        }
    }

    private fun handleFcitxEvent(event: FcitxEvent<*>) {
        when (event) {
            is FcitxEvent.ReadyEvent -> lifecycleRegistry.postEvent(FcitxLifecycle.Event.ON_READY)
            is FcitxEvent.IMChangeEvent -> inputMethodEntryCached = decorateInputMethod(event.data)
            is FcitxEvent.StatusAreaEvent -> {
                val (actions, im) = event.data
                statusAreaActionsCached = actions
                // Engine subMode update won't trigger IMChangeEvent, but usually updates StatusArea
                val decorated = decorateInputMethod(im)
                if (decorated != inputMethodEntryCached) {
                    inputMethodEntryCached = decorated
                    // notify downstream consumers that engine subMode has changed
                    eventFlow_.tryEmit(FcitxEvent.IMChangeEvent(decorated))
                }
            }
            is FcitxEvent.ClientPreeditEvent -> clientPreeditCached = event.data
            is FcitxEvent.InputPanelEvent -> inputPanelCached = event.data
            is FcitxEvent.PagedCandidateEvent -> predictionCandidateSnapshot.update(event.data)
            else -> {}
        }
    }

    /**
     * The old single "双拼" entry selected its scheme through a hidden config
     * option. Replace it once with the matching per-scheme input method so
     * existing users keep the same behaviour after the add-dialog refactor.
     */
    private fun migrateLegacyShuangpinInputMethod() {
        val enabled = listInputMethods()?.map { it.uniqueName } ?: return
        val legacyIndex = enabled.indexOf(ShuangpinSchemeMigration.LEGACY_UNIQUE_NAME)
        if (legacyIndex < 0) return

        val available = availableInputMethods()?.map { it.uniqueName }?.toSet() ?: return
        val legacyProfile = getFcitxInputMethodConfig(ShuangpinSchemeMigration.LEGACY_UNIQUE_NAME)
            ?.findByName("cfg")
            ?.findByName("ShuangpinProfile")
            ?.value
        val target =
            if (legacyProfile == ShuangpinSchemeMigration.LEGACY_CUSTOM_PROFILE) {
                // The custom scheme entry may have been renamed by the user.
                CustomShuangpinSchemeStore.currentUniqueName()
            } else {
                ShuangpinSchemeMigration.targetForLegacyProfile(legacyProfile)
            }
        if (target !in available) return

        val migrated = enabled.toMutableList()
        migrated[legacyIndex] = target
        setEnabledInputMethods(migrated.distinct().toTypedArray())
    }

    fun start() {
        if (lifecycle.currentState != FcitxLifecycle.State.STOPPED) {
            Timber.w("Skip starting fcitx: not at stopped state!")
            return
        }
        if (firstRun) {
            registerFcitxEventHandler(::handleFirstRunReadyEvent)
        }
        registerFcitxEventHandler(::handleFcitxEvent)
        lifecycleRegistry.postEvent(FcitxLifecycle.Event.ON_START)
        ClipboardManager.addOnUpdateListener(onClipboardUpdate)
        CountryFlagHistory.shared.preferences.registerOnSharedPreferenceChangeListener(onCountryFlagSelected)
        DataManager.addOnNextSyncedCallback {
            FcitxPluginServices.connectAll()
        }
        setupLogStream(AppPrefs.getInstance().internal.verboseLog.getValue())
        dispatcher.start()
    }

    fun stop() {
        if (lifecycle.currentState != FcitxLifecycle.State.READY) {
            Timber.w("Skip stopping fcitx: not at ready state!")
            return
        }
        lifecycleRegistry.postEvent(FcitxLifecycle.Event.ON_STOP)
        Timber.i("Fcitx stop()")
        ClipboardManager.removeOnUpdateListener(onClipboardUpdate)
        CountryFlagHistory.shared.preferences.unregisterOnSharedPreferenceChangeListener(onCountryFlagSelected)
        FcitxPluginServices.disconnectAll()
        // Pending writes resume on IO and the Fcitx dispatcher, never the caller
        // thread. Drain them before the dispatcher can drop a finalization job.
        runBlocking { blockedCandidateMutex.withLock { dispatcher.stop() } }.let {
            if (it.isNotEmpty())
                Timber.w("${it.size} job(s) didn't get a chance to run!")
        }
        lifecycleRegistry.postEvent(FcitxLifecycle.Event.ON_STOPPED)
        unregisterFcitxEventHandler(::handleFcitxEvent)
        // clear addon graph
        addonGraph = null
        addonReverseDependencies.clear()
    }

}
