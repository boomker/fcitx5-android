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
import android.widget.LinearLayout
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
import androidx.lifecycle.viewModelScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.reloadPinyinDict
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictManager
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryMetadata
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
import org.fxboomk.fcitx5.android.utils.NaiveDustman
import org.fxboomk.fcitx5.android.utils.importErrorDialog
import org.fxboomk.fcitx5.android.utils.lazyRoute
import org.fxboomk.fcitx5.android.utils.notificationManager
import org.fxboomk.fcitx5.android.utils.queryFileName
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

class PinyinDictionaryFragment : Fragment(), OnItemChangedListener<PinyinDictionary> {

    private val args by lazyRoute<SettingsRoute.PinyinDict>()

    private val viewModel: MainViewModel by activityViewModels()

    private val launcher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importFromUri(uri)
    }

    private val dustman = NaiveDustman<Boolean>()

    private val busy: AtomicBoolean = AtomicBoolean(false)

    private var uiInitialized = false

    private var importJob: Job? = null
    private var importDialog: AlertDialog? = null
    private var sharedUriHandled = false

    private var currentUi: BaseDynamicListUi<PinyinDictionary>? = null

    private val ui: BaseDynamicListUi<PinyinDictionary>
        get() = currentUi ?: createUi().also { currentUi = it }

    private fun createUi(): BaseDynamicListUi<PinyinDictionary> =
        object : BaseDynamicListUi<PinyinDictionary>(
            requireContext(),
            Mode.Custom(),
            PinyinDictManager.listDictionaries(),
            initCheckBox = { entry ->
                setOnCheckedChangeListener(null)
                if (entry is LibIMEDictionary) {
                    isEnabled = true
                    isChecked = entry.isEnabled
                    setOnCheckedChangeListener { _, isChecked ->
                        val index = ui.indexItem(entry)
                        if (index < 0) return@setOnCheckedChangeListener
                        if (importJob?.isActive != true) {
                            if (isChecked) entry.enable() else entry.disable()
                        }
                        ui.updateItem(index, entry)
                    }
                } else {
                    isChecked = true
                    isEnabled = false
                }
            },
            initSettingsButton = { entry ->
                if (entry is LibIMEDictionary) {
                    visibility = View.VISIBLE
                    contentDescription = getString(R.string.remote_dict_actions, entry.displayName)
                    setOnClickListener {
                        if (importJob?.isActive != true) showDictionaryActions(this, entry)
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
                removable = { e -> e !is BuiltinDictionary }
            }

            override fun updateFAB() {
                // do nothing
            }

            override fun showEntry(x: PinyinDictionary): String = (x as? LibIMEDictionary)?.displayName ?: x.name
        }.also {
            uiInitialized = true
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        createNotificationChannel()
        ui.addOnItemChangedListener(this)
        resetDustman()
        return ui.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        sharedUriHandled = sharedUriHandled || savedInstanceState?.getBoolean("pinyin_dictionary_shared_uri_handled") == true
        if (!sharedUriHandled) {
            sharedUriHandled = true
            args.uri?.takeIf { it.isNotBlank() }?.let { importFromUri(Uri.parse(it)) }
        }
        super.onViewCreated(view, savedInstanceState)
        viewModel.toolbarButton.value =
            if (ui.entries.isNotEmpty()) ButtonMode.EDIT else ButtonMode.NONE
        requireActivity().addMenuProvider(
            EditDeleteMenuProvider(
                buttonMode = viewModel.toolbarButton,
                editButtonAction = { ui.enterMultiSelect(requireActivity().onBackPressedDispatcher) },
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
        if (importJob?.isActive == true) return
        val ctx = requireContext()
        importDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.remote_dict_add_title)
            .setItems(arrayOf(
                getString(R.string.remote_dict_local_file),
                getString(R.string.remote_dict_from_url),
                getString(R.string.remote_dict_recommended)
            )) { _, which ->
                when (which) {
                    0 -> launcher.launch("*/*")
                    1 -> showUrlImportDialog()
                    2 -> showRecommendations()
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
        val recommendations = RecommendedPinyinDictionary.entries
        importDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.remote_dict_recommended)
            .setItems(recommendations.map { it.alias }.toTypedArray()) { _, which ->
                val recommendation = recommendations[which]
                val installed = ui.entries.filterIsInstance<LibIMEDictionary>().firstOrNull {
                    it.name == recommendation.stableName &&
                        (it.metadata?.source as? PinyinDictionaryMetadata.Source.Recommendation)?.id == recommendation.alias
                }
                if (installed != null) showUpdateConfirmation(installed)
                else if (hasNetworkPermission()) {
                    importDialog = MaterialAlertDialogBuilder(requireContext())
                        .setTitle(recommendation.alias)
                        .setMessage(getString(R.string.remote_dict_recommended_description, RecommendedPinyinDictionary.REPOSITORY))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.remote_dict_download) { _, _ ->
                            importDictionary(recommendation.alias, remote = true) {
                                val jobContext = currentCoroutineContext()
                                PinyinDictManager.importRecommended(recommendation, { jobContext.ensureActive() })
                            }
                        }
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
                try {
                    PinyinDictManager.rename(dictionary, alias)
                } catch (_: Exception) {
                    // Legacy filenames and damaged metadata may also fail validation.
                    input.error = getString(R.string.remote_dict_alias_failed)
                    return@setOnClickListener
                }
                ui.indexItem(dictionary).takeIf { it >= 0 }?.let { ui.updateItem(it, dictionary) }
                dialog.dismiss()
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

    private fun importDictionary(
        label: String,
        remote: Boolean = false,
        updating: Boolean = false,
        onDuplicate: ((String) -> Unit)? = null,
        load: suspend () -> LibIMEDictionary?
    ) {
        if (importJob?.isActive == true) return
        val ctx = requireContext()
        val nm = ctx.notificationManager
        val model = viewModel
        val title = getString(R.string.pinyin_dict)
        val importing = getString(if (updating) R.string.remote_dict_check_update else R.string.importing)
        importJob = lifecycleScope.launch {
            val id = IMPORT_ID++
            try {
                NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_baseline_library_books_24)
                    .setContentTitle(title)
                    .setContentText("$importing $label")
                    .setOngoing(true)
                    .setProgress(100, 0, true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build().let { nm.notify(id, it) }
                withContext(Dispatchers.IO) {
                    val imported = load()
                    // Conversion is synchronous. If the Fragment is destroyed just after install,
                    // still record the successful import and schedule the engine reload.
                    withContext(NonCancellable + Dispatchers.Main.immediate) publish@{
                        if (imported == null) {
                            currentUi?.let {
                                Toast.makeText(ctx, R.string.remote_dict_up_to_date, Toast.LENGTH_SHORT).show()
                            }
                            return@publish
                        }
                        currentUi?.let {
                            val idx = it.entries.indexOfFirst { entry -> entry is LibIMEDictionary && entry.name == imported.name }
                            if (idx < 0) it.addItem(item = imported) else it.updateItem(idx, imported)
                            // This reload includes prior enabled/disabled changes as well.
                            resetDustman()
                        }
                        model.viewModelScope.launch {
                            model.fcitx.runOnReady { reloadPinyinDict() }
                        }
                        if (updating && currentUi != null) {
                            Toast.makeText(ctx, R.string.remote_dict_updated, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PinyinDictionaryTransfer.DuplicateDictionaryException) {
                if (isAdded && view != null) {
                    val name = e.replaceableName
                    if (name != null && onDuplicate != null) onDuplicate(name)
                    else ctx.importErrorDialog(R.string.dict_already_exists)
                }
            } catch (e: PinyinDictionaryTransfer.DownloadTooLargeException) {
                if (isAdded && view != null) ctx.importErrorDialog(R.string.remote_dict_too_large)
            } catch (e: PinyinDictManager.RemoteDictionaryContentException) {
                logRemoteImportFailure(e)
                if (isAdded && view != null) ctx.importErrorDialog(R.string.remote_dict_invalid_content)
            } catch (e: IllegalArgumentException) {
                if (remote) logRemoteImportFailure(e)
                if (isAdded && view != null) ctx.importErrorDialog(
                    if (remote) R.string.remote_dict_invalid_content else R.string.invalid_dict)
            } catch (e: Exception) {
                if (remote) {
                    logRemoteImportFailure(e)
                    if (isAdded && view != null) ctx.importErrorDialog(R.string.remote_dict_download_failed)
                } else if (isAdded && view != null) ctx.importErrorDialog(e)
            } finally {
                nm.cancel(id)
            }
        }
    }

    override fun onDestroyView() {
        importDialog?.dismiss()
        importDialog = null
        currentUi?.removeItemChangedListener()
        currentUi = null
        uiInitialized = false
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pinyin_dictionary_shared_uri_handled", sharedUriHandled)
        super.onSaveInstanceState(outState)
    }

    private fun reloadDict() {
        if (!dustman.dirty) return
        resetDustman()
        // Save the reference to NotificationManager, because reloadDict() could be called
        // right before the Fragment detached from Activity, and at the time reload completes,
        // Fragment is no longer attached to a Context, thus unable to cancel the notification.
        val nm = requireContext().notificationManager
        lifecycleScope.launch {
            if (busy.compareAndSet(false, true)) {
                val id = RELOAD_ID++
                NotificationCompat.Builder(requireContext(), CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_baseline_library_books_24)
                    .setContentTitle(getString(R.string.pinyin_dict))
                    .setContentText(getString(R.string.reloading))
                    .setOngoing(true)
                    .setProgress(100, 0, true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build().let { nm.notify(id, it) }
                viewModel.fcitx.runOnReady {
                    reloadPinyinDict()
                }
                nm.cancel(id)
                busy.set(false)
            }
        }
    }

    private fun resetDustman() {
        dustman.reset(ui.entries.mapNotNull { it as? LibIMEDictionary }
            .associate { it.name to it.isEnabled })
    }

    override fun onItemAdded(idx: Int, item: PinyinDictionary) {
        item as LibIMEDictionary
        dustman.addOrUpdate(item.name, item.isEnabled)
    }

    override fun onItemRemoved(idx: Int, item: PinyinDictionary) {
        item as LibIMEDictionary
        PinyinDictManager.delete(item)
        dustman.remove(item.name)
    }

    override fun onItemRemovedBatch(indexed: List<Pair<Int, PinyinDictionary>>) {
        batchRemove(indexed)
    }

    override fun onItemUpdated(idx: Int, old: PinyinDictionary, new: PinyinDictionary) {
        new as LibIMEDictionary
        dustman.addOrUpdate(new.name, new.isEnabled)
    }

    override fun onStop() {
        reloadDict()
        if (uiInitialized) {
            ui.exitMultiSelect()
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (uiInitialized) {
            ui.removeItemChangedListener()
        }
        super.onDestroy()
    }

    companion object {
        private var RELOAD_ID = 0
        private var IMPORT_ID = 0
        const val CHANNEL_ID = "pinyin_dict"
    }
}
