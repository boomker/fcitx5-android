/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings.rime

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.input.config.RimeProfileArchiveImporter
import org.fxboomk.fcitx5.android.input.config.RimeProfileStore
import org.fxboomk.fcitx5.android.input.config.UserConfigFiles
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import java.io.File
import java.io.IOException
import timber.log.Timber

class RimeDataDirectoryFragment : Fragment() {

    private val viewModel: MainViewModel by activityViewModels()
    private val store by lazy(LazyThreadSafetyMode.NONE) {
        RimeProfileStore(
            UserConfigFiles.fcitxDataDir() ?: File(requireContext().filesDir, "data")
        )
    }

    private var profilesContainer: LinearLayout? = null
    private var createFab: FloatingActionButton? = null
    private var profiles = emptyList<RimeProfileStore.Profile>()
    private var busy = false
    private var importProfileId: String? = null

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val profileId = importProfileId
            importProfileId = null
            if (uri != null && profileId != null) {
                importZip(profileId, uri)
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val context = requireContext()
        val root = FrameLayout(context)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(88))
        }
        root.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        body.addView(
            TextView(context).apply {
                text = getString(R.string.rime_data_directory_hint)
                textSize = 14f
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
        }
        profilesContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(profilesContainer)
        body.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        createFab = FloatingActionButton(context).apply {
            setImageResource(R.drawable.ic_baseline_add_24)
            contentDescription = getString(R.string.rime_data_directory_create)
            size = FloatingActionButton.SIZE_NORMAL
            setOnClickListener { showNameDialog(profile = null) }
        }
        root.addView(
            createFab,
            FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(16)
                bottomMargin = dp(16)
            }
        )
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        refreshProfiles()
    }

    override fun onDestroyView() {
        profilesContainer = null
        createFab = null
        importProfileId = null
        busy = false
        super.onDestroyView()
    }

    private fun refreshProfiles() {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                profiles = loadProfiles()
                renderProfiles(profiles)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showError(error, refresh = false)
            }
        }
    }

    private fun renderProfiles(profiles: List<RimeProfileStore.Profile>) {
        val container = profilesContainer ?: return
        createFab?.isEnabled = !busy
        container.removeAllViews()
        if (profiles.isEmpty()) {
            container.addView(TextView(requireContext()).apply {
                text = getString(R.string.rime_data_directory_empty)
                textSize = 16f
                setPadding(0, dp(16), 0, dp(16))
            })
            return
        }
        profiles.forEach { profile ->
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(RadioButton(requireContext()).apply {
                text = profile.name
                isChecked = profile.isActive
                minHeight = dp(48)
                isEnabled = !busy
                contentDescription = profile.name
                setOnClickListener { selectProfile(profile) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageButton(requireContext()).apply {
                setImageResource(R.drawable.ic_baseline_more_vert_24)
                contentDescription = getString(R.string.rime_data_directory_actions, profile.name)
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                isEnabled = !busy
                setOnClickListener { showProfileMenu(this, profile) }
            })
            container.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun showProfileMenu(anchor: View, profile: RimeProfileStore.Profile) {
        PopupMenu(requireContext(), anchor).apply {
            menu.add(0, MENU_IMPORT, 0, R.string.rime_data_directory_import_zip)
            if (!profile.isDefault) menu.add(0, MENU_RENAME, 1, R.string.rename)
            if (!profile.isDefault && !profile.isActive) {
                menu.add(0, MENU_DELETE, 2, R.string.delete)
            }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_IMPORT -> chooseImport(profile)
                    MENU_RENAME -> showNameDialog(profile)
                    MENU_DELETE -> confirmDelete(profile)
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
            show()
        }
    }

    private fun chooseImport(profile: RimeProfileStore.Profile) {
        if (busy) return
        importProfileId = profile.id
        importLauncher.launch(
            arrayOf(
                "application/zip",
                "application/octet-stream",
                "application/x-zip-compressed"
            )
        )
    }

    private fun showNameDialog(profile: RimeProfileStore.Profile?) {
        val input = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            hint = getString(R.string.rime_data_directory_name_hint)
            setSingleLine(true)
            profile?.let { setText(it.name) }
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(
                if (profile == null) R.string.rime_data_directory_create_title
                else R.string.rime_data_directory_rename_title
            )
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                input.error = null
                if (!RimeProfileStore.isValidDirectoryName(name)) {
                    input.error = getString(R.string.rime_data_directory_invalid_name)
                    return@setOnClickListener
                }
                if (profiles.any {
                        it.id != profile?.id && it.name.equals(name, ignoreCase = true)
                    }
                ) {
                    input.error = getString(R.string.rime_data_directory_duplicate_name)
                    return@setOnClickListener
                }
                dialog.dismiss()
                runStoreOperation(operation = {
                    if (profile == null) {
                        withContext(Dispatchers.IO) {
                            store.create(name, getString(R.string.rime_data_directory_default))
                        }
                    } else {
                        renameProfile(profile, name)
                    }
                })
            }
        }
        dialog.show()
        input.requestFocus()
    }

    private fun confirmDelete(profile: RimeProfileStore.Profile) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.rime_data_directory_delete_confirm, profile.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                runStoreOperation(operation = {
                    withContext(Dispatchers.IO) {
                        store.delete(profile.id, getString(R.string.rime_data_directory_default))
                    }
                })
            }
            .show()
    }

    private fun selectProfile(profile: RimeProfileStore.Profile) {
        if (busy || profile.isActive) return
        runStoreOperation(R.string.rime_data_directory_switched, operation = {
            withContext(NonCancellable) { switchProfile(profile.id) }
        })
    }

    private suspend fun renameProfile(profile: RimeProfileStore.Profile, name: String) {
        withContext(NonCancellable) {
            val restoreSelection = profile.isActive && !profile.isDefault
            // Release Rime's sessions before moving a directory it is using.
            if (restoreSelection) switchProfile(RimeProfileStore.DEFAULT_ID)
            try {
                withContext(Dispatchers.IO) {
                    store.rename(profile.id, name, getString(R.string.rime_data_directory_default))
                }
                if (restoreSelection) switchProfile(profile.id)
            } catch (error: Throwable) {
                if (restoreSelection) {
                    try {
                        switchProfile(profile.id)
                    } catch (restoreError: Throwable) {
                        error.addSuppressed(restoreError)
                    }
                }
                throw error
            }
        }
    }

    private fun importZip(profileId: String, uri: Uri) {
        if (busy) return
        val resolver = requireContext().contentResolver
        val defaultName = getString(R.string.rime_data_directory_default)
        runStoreOperation(
            successMessage = R.string.rime_data_directory_imported,
            operation = {
                withContext(Dispatchers.IO) {
                    val profile = store.list(defaultName).firstOrNull { it.id == profileId }
                        ?: throw IOException("Unknown Rime profile")
                    val input = resolver.openInputStream(uri)
                        ?: throw IOException("Could not open ZIP archive")
                    RimeProfileArchiveImporter.extract(input, profile.dataDir)
                }
            },
            onSuccess = { showDeployPrompt(profileId) }
        )
    }

    private fun showDeployPrompt(profileId: String) {
        if (!isAdded) return
        val profile = profiles.firstOrNull { it.id == profileId } ?: return
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.rime_data_directory_deploy_title)
            .setMessage(getString(R.string.rime_data_directory_deploy_message, profile.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.rime_data_directory_deploy_now) { _, _ ->
                deployProfile(profileId)
            }
            .show()
    }

    private fun deployProfile(profileId: String) {
        if (busy) return
        runStoreOperation(
            successMessage = R.string.rime_data_directory_deployed,
            operation = {
                withContext(NonCancellable) {
                    switchProfile(profileId)
                    deployRime()
                }
            }
        )
    }

    private suspend fun switchProfile(profileId: String) {
        val defaultName = getString(R.string.rime_data_directory_default)
        val previousId = withContext(Dispatchers.IO) {
            val available = store.list(defaultName)
            require(available.any { it.id == profileId }) { "Unknown Rime profile" }
            available.single { it.isActive }.id
        }
        if (previousId == profileId) return

        withContext(Dispatchers.IO) { store.select(profileId, defaultName) }
        try {
            reloadRime()
        } catch (error: Throwable) {
            withContext(Dispatchers.IO) { store.select(previousId, defaultName) }
            try {
                reloadRime()
            } catch (rollbackError: Throwable) {
                error.addSuppressed(rollbackError)
            }
            throw error
        }
    }

    private suspend fun deployRime() {
        viewModel.fcitx.runOnReady {
            if (!this.deployRime()) {
                throw IOException("Rime deploy action is unavailable")
            }
        }
    }

    private fun runStoreOperation(
        successMessage: Int = R.string.done,
        operation: suspend () -> Unit,
        onSuccess: () -> Unit = {}
    ) {
        if (busy) return
        busy = true
        renderProfiles(profiles)
        viewLifecycleOwner.lifecycleScope.launch {
            var succeeded = false
            try {
                RimeSchemeUpdates.profileLock.withLock { operation() }
                profiles = loadProfiles()
                renderProfiles(profiles)
                Toast.makeText(requireContext(), successMessage, Toast.LENGTH_SHORT).show()
                succeeded = true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                profiles = runCatching { loadProfiles() }.getOrDefault(profiles)
                showError(error)
            } finally {
                busy = false
                renderProfiles(profiles)
                if (succeeded && isAdded) onSuccess()
            }
        }
    }

    private suspend fun reloadRime() {
        viewModel.fcitx.runOnReady {
            val config = getAddonConfig("rime").findByName("cfg")
                ?: throw IllegalStateException("Rime addon configuration is unavailable")
            setAddonConfig("rime", config)
        }
    }

    private suspend fun loadProfiles(): List<RimeProfileStore.Profile> {
        val defaultName = getString(R.string.rime_data_directory_default)
        return withContext(Dispatchers.IO) { store.list(defaultName) }
    }

    private fun showError(error: Throwable, refresh: Boolean = true) {
        if (!isAdded) return
        Timber.tag(TAG).e(error, "Rime data directory operation failed")
        Toast.makeText(
            requireContext(),
            getString(R.string.rime_data_directory_operation_failed),
            Toast.LENGTH_LONG
        ).show()
        if (refresh) refreshProfiles()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "RimeDataDirectory"
        const val MENU_IMPORT = 1
        const val MENU_RENAME = 2
        const val MENU_DELETE = 3
    }
}
