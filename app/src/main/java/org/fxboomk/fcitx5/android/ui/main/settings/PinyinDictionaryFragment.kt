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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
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
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryTransfer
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
                if (entry is LibIMEDictionary) {
                    isChecked = entry.isEnabled
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) entry.enable() else entry.disable()
                        ui.updateItem(ui.indexItem(entry), entry)
                    }
                } else {
                    isChecked = true
                    isEnabled = false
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

            override fun showEntry(x: PinyinDictionary): String = x.name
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
                deleteButtonAction = { ui.deleteSelected(); ui.exitMultiSelect() },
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
            .setItems(arrayOf(getString(R.string.remote_dict_local_file), getString(R.string.remote_dict_from_url))) { _, which ->
                if (which == 0) launcher.launch("*/*") else showUrlImportDialog()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showUrlImportDialog() {
        val ctx = requireContext()
        if (ctx.checkCallingOrSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED) {
            lifecycleScope.launch { ctx.importErrorDialog(R.string.remote_dict_network_unavailable) }
            return
        }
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
                    PinyinDictionaryTransfer.withDownload(url, ctx.cacheDir, { jobContext.ensureActive() }) {
                        PinyinDictManager.importFromFile(it).getOrElse { error ->
                            when (error) {
                                is PinyinDictionaryTransfer.DuplicateDictionaryException, is CancellationException -> throw error
                                else -> throw RemoteDictionaryContentException(error)
                            }
                        }
                    }
                }
            }
        }
        importDialog = dialog
        dialog.show()
    }

    private fun importFromUri(uri: Uri) {
        val cr = requireContext().contentResolver
        importDictionary(getString(R.string.remote_dict_local_file)) {
            val fileName = cr.queryFileName(uri) ?: throw IllegalArgumentException("Missing dictionary filename")
            val stream = cr.openInputStream(uri) ?: throw IllegalArgumentException("Cannot open dictionary")
            PinyinDictManager.importFromInputStream(stream, fileName).getOrThrow()
        }
    }

    private class RemoteDictionaryContentException(cause: Throwable) : RuntimeException(cause)

    private fun logRemoteImportFailure(error: Throwable) {
        // Keep the exception chain and stack, but redact endpoint credentials and query tokens.
        Timber.w("Remote dictionary import failed:\n%s",
            error.stackTraceToString().replace(Regex("(?i)https?://\\S+"), "[URL]"))
    }

    private fun importDictionary(label: String, remote: Boolean = false, load: suspend () -> LibIMEDictionary) {
        if (importJob?.isActive == true) return
        val ctx = requireContext()
        val nm = ctx.notificationManager
        val model = viewModel
        val title = getString(R.string.pinyin_dict)
        val importing = getString(R.string.importing)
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
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        currentUi?.let {
                            it.addItem(item = imported)
                            // This reload includes prior enabled/disabled changes as well.
                            resetDustman()
                        }
                        model.viewModelScope.launch {
                            model.fcitx.runOnReady { reloadPinyinDict() }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PinyinDictionaryTransfer.DuplicateDictionaryException) {
                if (isAdded && view != null) ctx.importErrorDialog(R.string.dict_already_exists)
            } catch (e: PinyinDictionaryTransfer.DownloadTooLargeException) {
                if (isAdded && view != null) ctx.importErrorDialog(R.string.remote_dict_too_large)
            } catch (e: RemoteDictionaryContentException) {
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
        item.file.delete()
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
