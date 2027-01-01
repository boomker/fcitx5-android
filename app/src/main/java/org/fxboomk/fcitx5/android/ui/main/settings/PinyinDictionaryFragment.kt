/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.PopupMenu
import androidx.core.app.NotificationCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.reloadPinyinDict
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictManager
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryMetadata
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryMetadata.Source
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryTransfer
import org.fxboomk.fcitx5.android.data.pinyin.RecommendedPinyinDictionary
import org.fxboomk.fcitx5.android.data.pinyin.dict.BuiltinDictionary
import org.fxboomk.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fxboomk.fcitx5.android.data.pinyin.dict.PinyinDictionary
import org.fxboomk.fcitx5.android.ui.common.BaseDynamicListUi
import org.fxboomk.fcitx5.android.ui.common.OnItemChangedListener
import org.fxboomk.fcitx5.android.ui.main.EditDeleteMenuProvider
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import org.fxboomk.fcitx5.android.ui.main.MainViewModel.ButtonMode
import org.fxboomk.fcitx5.android.utils.importErrorDialog
import org.fxboomk.fcitx5.android.utils.lazyRoute
import org.fxboomk.fcitx5.android.utils.notificationManager
import org.fxboomk.fcitx5.android.utils.queryFileName
import splitties.dimensions.dp
import timber.log.Timber

class PinyinDictionaryFragment : Fragment(), OnItemChangedListener<PinyinDictionary> {

    internal var recommendedDictionaryLoader:
        (RecommendedPinyinDictionary, RecommendedPinyinDictionary.BatchIndex, () -> Unit) -> LibIMEDictionary =
        { recommendation, index, checkCancelled ->
            checkNotNull(PinyinDictManager.importRecommended(recommendation, checkCancelled, index = index))
        }

    private val args by lazyRoute<SettingsRoute.PinyinDict>()

    private val viewModel: MainViewModel by activityViewModels()

    private val launcher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) viewLifecycleOwner.lifecycleScope.launch {
            loadJob?.join()
            importFromUri(uri)
        }
    }

    private var loadJob: Job? = null
    private var mutationJob: Job? = null
    private var reloadPending = false

    private var importJob: Job? = null
    private var importDialog: AlertDialog? = null
    private var sharedUriHandled = false

    private var currentUi: BaseDynamicListUi<PinyinDictionary>? = null

    private val ui: BaseDynamicListUi<PinyinDictionary>
        get() = checkNotNull(currentUi)

    private fun createUi(entries: List<PinyinDictionary>): BaseDynamicListUi<PinyinDictionary> =
        object : BaseDynamicListUi<PinyinDictionary>(
            requireContext(),
            Mode.Custom(),
            entries,
            initCheckBox = { entry ->
                setOnCheckedChangeListener(null)
                if (entry is LibIMEDictionary) {
                    isEnabled = true
                    isChecked = entry.isEnabled
                    setOnCheckedChangeListener { _, isChecked ->
                        val list = currentUi ?: return@setOnCheckedChangeListener
                        if (importJob?.isActive == true) {
                            list.indexItem(entry).takeIf { it >= 0 }?.let { list.notifyItemChanged(it) }
                            return@setOnCheckedChangeListener
                        }
                        mutate(reload = true, work = {
                            if (isChecked) entry.enable() else entry.disable()
                            check(entry.isEnabled == isChecked)
                        }) { success ->
                            val index = list.indexItem(entry)
                            if (index < 0) return@mutate
                            if (success) {
                                list.updateItem(index, entry)
                            } else {
                                list.notifyItemChanged(index)
                                Snackbar.make(list.root, R.string.save_failed, Snackbar.LENGTH_SHORT).show()
                            }
                        }
                    }
                } else {
                    isChecked = true
                    isEnabled = false
                }
            },
            initSettingsButton = { entry ->
                if (entry is LibIMEDictionary && !entry.metadataUnavailable) {
                    visibility = View.VISIBLE
                    contentDescription = getString(R.string.remote_dict_actions, entry.displayName)
                    setOnClickListener {
                        if (!busy) showDictionaryActions(this, entry)
                    }
                } else {
                    visibility = View.GONE
                    contentDescription = null
                    setOnClickListener(null)
                }
            }
        ) {
            init {
                enableUndo = false
                addTouchCallback()
                // since FAB is always shown in this fragment,
                // set shouldShowFab to true to hide it when entering multi select mode
                shouldShowFab = true
                fab.setOnClickListener {
                    showImportSourceDialog()
                }
                setViewModel(viewModel)
                removable = { e -> e !is BuiltinDictionary && importJob?.isActive != true }
            }

            override fun updateFAB() {
                // do nothing
            }

            override fun showEntry(x: PinyinDictionary): String = when {
                x !is LibIMEDictionary -> x.name
                x.metadataUnavailable -> ctx.getString(R.string.remote_dict_metadata_unavailable, x.name)
                else -> x.displayName
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        createNotificationChannel()
        return FrameLayout(requireContext())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        sharedUriHandled = sharedUriHandled || savedInstanceState?.getBoolean("pinyin_dictionary_shared_uri_handled") == true
        viewModel.toolbarButton.value = ButtonMode.NONE
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            mutationJob?.join()
            importJob?.join()
            val entries = withContext(Dispatchers.IO) { PinyinDictManager.listDictionaries() }
            currentUi = createUi(entries)
            ui.addOnItemChangedListener(this@PinyinDictionaryFragment)
            (view as FrameLayout).addView(ui.root)
            bindList()
        }
    }

    private fun bindList() {
        if (!sharedUriHandled) {
            sharedUriHandled = true
            args.uri?.takeIf { it.isNotBlank() }?.let { importFromUri(Uri.parse(it)) }
        }
        viewModel.toolbarButton.value =
            if (ui.entries.isNotEmpty()) ButtonMode.EDIT else ButtonMode.NONE
        requireActivity().addMenuProvider(
            EditDeleteMenuProvider(
                buttonMode = viewModel.toolbarButton,
                editButtonAction = {
                    if (importJob?.isActive != true) ui.enterMultiSelect(requireActivity().onBackPressedDispatcher)
                },
                deleteButtonAction = {
                    if (importJob?.isActive != true) {
                        ui.deleteSelected()
                        ui.exitMultiSelect()
                    }
                },
                menuHost = requireActivity(),
                lifecycleOwner = viewLifecycleOwner,
            ),
            viewLifecycleOwner,
            Lifecycle.State.STARTED
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getText(R.string.pinyin_dict),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = CHANNEL_ID }
            requireContext().notificationManager.createNotificationChannel(channel)
        }
    }

    private fun showImportSourceDialog() {
        if (busy) return
        val ctx = requireContext()
        importDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.remote_dict_add_title)
            .setItems(arrayOf(
                getString(R.string.remote_dict_recommended),
                getString(R.string.remote_dict_local_file),
                getString(R.string.remote_dict_from_url)
            )) { _, which ->
                when (which) {
                    0 -> showRecommendations()
                    1 -> launcher.launch("*/*")
                    2 -> showUrlImportDialog()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun hasNetworkPermission(): Boolean {
        val ctx = requireContext()
        if (ctx.checkCallingOrSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED) {
            lifecycleScope.launch { ctx.importErrorDialog(R.string.remote_dict_network_unavailable) }
            return false
        }
        return true
    }

    private fun showUrlImportDialog() {
        if (!hasNetworkPermission()) return
        val ctx = requireContext()
        val input = AppCompatEditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setHint(R.string.remote_dict_url_hint)
        }
        val content = LinearLayout(ctx).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(input, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.remote_dict_from_url)
            .setMessage(R.string.remote_dict_url_description)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.remote_dict_download, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text?.toString().orEmpty().trim()
                if (runCatching { PinyinDictionaryTransfer.validateUrl(url) }.isFailure) {
                    input.error = getString(R.string.remote_dict_invalid_url)
                    return@setOnClickListener
                }
                dialog.dismiss()
                importDictionary(getString(R.string.remote_dict_from_url), remote = true) {
                    val jobContext = currentCoroutineContext()
                    PinyinDictManager.importFromUrl(url, { jobContext.ensureActive() })
                }
            }
        }
        importDialog = dialog
        dialog.show()
    }

    private fun showRecommendations() {
        val builder = MaterialAlertDialogBuilder(requireContext())
        val ctx = builder.context
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(TextView(ctx).apply {
                text = getString(R.string.remote_dict_recommended_description, RecommendedPinyinDictionary.REPOSITORY)
                setPadding(0, 0, 0, dp(8))
            })
        }
        val choices = RecommendedPinyinDictionary.entries.associateWith { recommendation ->
            MaterialCheckBox(ctx).apply {
                text = recommendation.alias
                minimumHeight = dp(48)
                isEnabled = ui.entries.none { entry ->
                    entry is LibIMEDictionary && entry.name == recommendation.stableName &&
                        (entry.metadata?.source as? Source.Recommendation)?.id == recommendation.alias
                }
                content.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
        val dialog = builder.setTitle(R.string.remote_dict_recommended)
            .setView(ScrollView(ctx).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.remote_dict_download, null)
            .create()
        dialog.setOnShowListener {
            val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirm.isEnabled = false
            choices.values.filter { it.isEnabled }.forEach { choice ->
                choice.setOnCheckedChangeListener { _, _ ->
                    confirm.isEnabled = choices.values.any { it.isEnabled && it.isChecked }
                }
            }
            confirm.setOnClickListener {
                val selected = choices.filterValues { it.isEnabled && it.isChecked }.keys
                if (selected.isEmpty()) return@setOnClickListener
                dialog.dismiss()
                if (!hasNetworkPermission()) return@setOnClickListener
                var index: RecommendedPinyinDictionary.BatchIndex? = null
                importDictionaries(selected.map { recommendation ->
                    DictionaryImport(recommendation.alias) {
                        val jobContext = currentCoroutineContext()
                        val shared = index ?: RecommendedPinyinDictionary.batchIndex { jobContext.ensureActive() }
                            .also { index = it }
                        recommendedDictionaryLoader(recommendation, shared) { jobContext.ensureActive() }
                    }
                }, remote = true)
            }
        }
        importDialog = dialog
        dialog.show()
    }

    private fun showDictionaryActions(anchor: View, dictionary: LibIMEDictionary) {
        PopupMenu(requireContext(), anchor).apply {
            menu.add(R.string.remote_dict_alias).setOnMenuItemClickListener {
                showAliasDialog(dictionary)
                true
            }
            if (dictionary.metadata?.source != null) {
                menu.add(R.string.remote_dict_check_update).setOnMenuItemClickListener {
                    showUpdateConfirmation(dictionary)
                    true
                }
            }
            show()
        }
    }

    private fun showAliasDialog(dictionary: LibIMEDictionary) {
        val ctx = requireContext()
        val input = AppCompatEditText(ctx).apply {
            setSingleLine(true)
            setText(dictionary.metadata?.alias.orEmpty())
            setHint(dictionary.name)
            selectAll()
        }
        val content = LinearLayout(ctx).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(input, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.remote_dict_alias)
            .setView(content)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val alias = try {
                    PinyinDictionaryMetadata.alias(input.text?.toString().orEmpty())
                } catch (_: IllegalArgumentException) {
                    input.error = getString(R.string.remote_dict_invalid_alias)
                    return@setOnClickListener
                }
                val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                save.isEnabled = false
                mutate(reload = false, work = { PinyinDictManager.rename(dictionary, alias) }) { success ->
                    if (success) {
                        ui.indexItem(dictionary).takeIf { it >= 0 }?.let { ui.updateItem(it, dictionary) }
                        dialog.dismiss()
                    } else {
                        save.isEnabled = true
                        input.error = getString(R.string.remote_dict_alias_failed)
                    }
                }
            }
        }
        importDialog = dialog
        dialog.show()
    }

    private fun showUpdateConfirmation(dictionary: LibIMEDictionary) {
        val source = dictionary.metadata?.source ?: return
        if (!hasNetworkPermission()) return
        importDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.remote_dict_check_update)
            .setMessage(getString(R.string.remote_dict_update_description, dictionary.displayName))
            .setPositiveButton(R.string.remote_dict_check_update) { _, _ ->
                importDictionary(dictionary.displayName, remote = true, updating = true) {
                    val jobContext = currentCoroutineContext()
                    when (source) {
                        is PinyinDictionaryMetadata.Source.Url -> PinyinDictManager.importFromUrl(
                            source.address, { jobContext.ensureActive() }, dictionary.name
                        )
                        is PinyinDictionaryMetadata.Source.Recommendation -> {
                            val recommendation = RecommendedPinyinDictionary.entries.single { it.alias == source.id }
                            PinyinDictManager.importRecommended(recommendation, { jobContext.ensureActive() }, source)
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun importFromUri(uri: Uri, replaceName: String? = null) {
        val ctx = requireContext()
        val cr = ctx.contentResolver
        importDictionary(getString(R.string.remote_dict_local_file), onDuplicate = { name ->
            importDialog = MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.remote_dict_replace)
                .setMessage(getString(R.string.remote_dict_replace_description, name))
                .setPositiveButton(R.string.remote_dict_replace) { _, _ -> importFromUri(uri, name) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }) {
            val jobContext = currentCoroutineContext()
            val fileName = cr.queryFileName(uri) ?: throw IllegalArgumentException("Missing dictionary filename")
            val stream = cr.openInputStream(uri) ?: throw IllegalArgumentException("Cannot open dictionary")
            PinyinDictManager.importFromInputStream(stream, fileName, replaceName) { jobContext.ensureActive() }.getOrThrow()
        }
    }

    private fun logRemoteImportFailure(error: Throwable) {
        // Keep the exception chain and stack, but redact endpoint credentials and query tokens.
        Timber.w("Remote dictionary import failed:\n%s",
            error.stackTraceToString().replace(Regex("(?i)https?://\\S+"), "[URL]"))
    }

    private data class DictionaryImport(val label: String, val load: suspend () -> LibIMEDictionary?)

    private fun importDictionary(
        label: String,
        remote: Boolean = false,
        updating: Boolean = false,
        onDuplicate: ((String) -> Unit)? = null,
        load: suspend () -> LibIMEDictionary?
    ) = importDictionaries(listOf(DictionaryImport(label, load)), remote, updating, onDuplicate)

    private fun importDictionaries(
        imports: List<DictionaryImport>,
        remote: Boolean,
        updating: Boolean = false,
        onDuplicate: ((String) -> Unit)? = null
    ) {
        if (importJob?.isActive == true || imports.isEmpty()) return
        currentUi?.takeIf { it.multiselect }?.exitMultiSelect()
        val ctx = requireContext()
        val nm = ctx.notificationManager
        val title = getString(R.string.pinyin_dict)
        val importing = getString(if (updating) R.string.remote_dict_check_update else R.string.importing)
        importJob = lifecycleScope.launch {
            mutationJob?.join()
            val id = IMPORT_ID++
            val failures = mutableListOf<String>()
            var needsReload = false
            try {
                val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_baseline_library_books_24)
                    .setContentTitle(title)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                imports.forEachIndexed { index, item ->
                    ensureActive()
                    try {
                        notification.setContentText("$importing ${item.label}")
                            .setProgress(imports.size, index, imports.size == 1)
                            .build().let { nm.notify(id, it) }
                        withContext(Dispatchers.IO) {
                            val imported = item.load()
                            // Publish a completed install even if cancellation races with conversion.
                            withContext(NonCancellable + Dispatchers.Main.immediate) publish@{
                                if (imported == null) {
                                    currentUi?.let {
                                        Toast.makeText(ctx, R.string.remote_dict_up_to_date, Toast.LENGTH_SHORT).show()
                                    }
                                    return@publish
                                }
                                needsReload = true
                                currentUi?.let { list ->
                                    val idx = list.entries.indexOfFirst { it is LibIMEDictionary && it.name == imported.name }
                                    if (idx < 0) list.addItem(item = imported) else list.updateItem(idx, imported)
                                    reloadPending = false
                                }
                                if (updating && currentUi != null) {
                                    Toast.makeText(ctx, R.string.remote_dict_updated, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (remote && e !is PinyinDictionaryTransfer.DuplicateDictionaryException &&
                            e !is PinyinDictionaryTransfer.DownloadTooLargeException) logRemoteImportFailure(e)
                        val message = when (e) {
                            is PinyinDictionaryTransfer.DuplicateDictionaryException -> {
                                val name = e.replaceableName
                                if (name != null && onDuplicate != null && isAdded && view != null) {
                                    onDuplicate(name)
                                    return@forEachIndexed
                                }
                                R.string.dict_already_exists
                            }
                            is PinyinDictionaryTransfer.DownloadTooLargeException -> R.string.remote_dict_too_large
                            is PinyinDictManager.RemoteDictionaryContentException -> R.string.remote_dict_invalid_content
                            is IllegalArgumentException -> if (remote) R.string.remote_dict_invalid_content else R.string.invalid_dict
                            else -> if (remote) R.string.remote_dict_download_failed else {
                                if (isAdded && view != null) ctx.importErrorDialog(e)
                                return@forEachIndexed
                            }
                        }
                        val reason = ctx.getString(message)
                        failures += if (imports.size == 1) reason else item.label + " — " + reason
                    }
                }
                if (failures.isNotEmpty() && isAdded && view != null) {
                    ctx.importErrorDialog(failures.joinToString("\n"))
                }
            } finally {
                nm.cancel(id)
                if (needsReload) reloadInstalledDictionaries()
            }
        }
    }

    override fun onDestroyView() {
        importDialog?.dismiss()
        importDialog = null
        currentUi?.removeItemChangedListener()
        currentUi = null
        loadJob = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pinyin_dictionary_shared_uri_handled", sharedUriHandled)
        super.onSaveInstanceState(outState)
    }

    private val busy: Boolean
        get() = importJob?.isActive == true || mutationJob?.isActive == true

    private fun mutate(reload: Boolean, work: () -> Unit, publish: (Boolean) -> Unit) {
        val owner = currentUi ?: return
        val previous = mutationJob
        if (reload) reloadPending = true
        mutationJob = FcitxApplication.getInstance().coroutineScope.launch {
            previous?.join()
            val success = try {
                withContext(Dispatchers.IO) { work() }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Timber.w("Pinyin dictionary change failed")
                false
            }
            if (currentUi === owner) publish(success)
        }
    }

    override fun onItemRemoved(idx: Int, item: PinyinDictionary) {
        onItemRemovedBatch(listOf(idx to item))
    }

    override fun onItemRemovedBatch(indexed: List<Pair<Int, PinyinDictionary>>) {
        val failed = mutableListOf<Pair<Int, PinyinDictionary>>()
        mutate(reload = true, work = {
            for (item in indexed) {
                try {
                    PinyinDictManager.delete(item.second as LibIMEDictionary)
                } catch (_: Exception) {
                    failed.add(item)
                }
            }
        }) {
            if (failed.isNotEmpty()) {
                ui.addItemsBatch(failed)
                Toast.makeText(requireContext(), R.string.import_error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onStop() {
        if (reloadPending) {
            reloadPending = false
            val pending = mutationJob
            FcitxApplication.getInstance().coroutineScope.launch {
                pending?.join()
                reloadInstalledDictionaries()
            }
        }
        currentUi?.exitMultiSelect()
        super.onStop()
    }

    companion object {
        private val reloadLock = Mutex()

        // A completed install must reach the engine even if the activity has been cleared.
        private suspend fun reloadInstalledDictionaries() = withContext(NonCancellable + Dispatchers.IO) {
            reloadLock.withLock {
                val client = PinyinDictionaryFragment::class.java.name
                try {
                    FcitxDaemon.connect(client).runOnReady { reloadPinyinDict() }
                } finally {
                    FcitxDaemon.disconnect(client)
                }
            }
        }

        private var IMPORT_ID = 0
        const val CHANNEL_ID = "pinyin_dict"
    }
}
