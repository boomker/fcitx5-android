/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.isEmpty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.data.prefs.CandidateBarHeightSettings
import org.fxboomk.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fxboomk.fcitx5.android.ui.common.withLoadingDialog
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import org.fxboomk.fcitx5.android.ui.main.settings.im.shuangpinKeyboardLayoutPreference
import org.fxboomk.fcitx5.android.utils.addPreference
import org.fxboomk.fcitx5.android.utils.navigateWithAnim

internal fun ConfigLayout.hasQuotaSettings(section: Int?): Boolean =
    firstPageQuotas.isNotEmpty() && section != null &&
        (section == quotaSectionIndex || sections.getOrNull(section)?.options?.contains("PageSize") == true)

abstract class FcitxPreferenceFragment : PaddingPreferenceFragment() {
    abstract fun getPageTitle(): String
    protected open val shouldUpdateToolbarTitle = true

    /**
     * Index of the tab holding the preferences, for pages that host their preferences
     * in a ViewPager. Null when the page has a single tab.
     */
    protected open val preferenceTabIndex: Int? = null

    protected open val preferenceFragmentManager: FragmentManager
        get() = parentFragmentManager

    /**
     * Optional presentation layout for the generated preference screen.
     */
    protected open fun getConfigLayout(context: Context): ConfigLayout? = null

    /** Optional section index when this page displays one config group. */
    protected open fun getConfigSection(): Int? = null

    /** Route used when a grouped config page opens one of its sections. */
    protected open fun getConfigSectionRoute(context: Context, sectionIndex: Int): SettingsRoute? = null

    /** Scope used to store the app-level preedit style independently. */
    protected open fun getPreeditStyleScope(): PreeditStyleScope? = null

    protected open fun getShuangpinKeyboardInputMethod(): String? = null

    /** Refresh view-only state after the asynchronous preference creation. */
    protected open fun onPreferenceScreenReady() = Unit

    abstract suspend fun obtainConfig(fcitx: FcitxAPI): RawConfig
    abstract suspend fun saveConfig(fcitx: FcitxAPI, newConfig: RawConfig)

    private lateinit var raw: RawConfig
    private var configLoaded = false

    private val supervisorJob = SupervisorJob()
    private val scope = CoroutineScope(supervisorJob)
    private var lastSave: Job? = null
    private var quotaNavigation: Job? = null
    private var hasQuotaSettings = false

    private val viewModel: MainViewModel by activityViewModels()

    private val fcitx: FcitxConnection
        get() = viewModel.fcitx

    private fun save() {
        if (!configLoaded) return
        val previous = lastSave
        // Snapshot the scalar values on the UI thread. A later edit can happen
        // while the previous save reads the scheme's current quota values.
        val snapshot = if (hasQuotaSettings) {
            val cfg = raw["cfg"]
            cfg.copy(subItems = cfg.subItems?.map { it.copy() }?.toTypedArray())
        } else null
        val job = scope.launch {
            previous?.join()
            fcitx.runOnReady {
                saveConfig(this, snapshot ?: raw["cfg"])
                PreeditStyleResolver.applyActive(this)
                CandidateBarHeightSettings.refresh(this)
            }
        }
        if (hasQuotaSettings) lastSave = job
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requireActivity().onBackPressedDispatcher
            .addCallback(this, object : OnBackPressedCallback(true) {
                // prevent "back" from navigating away from this Fragment when it's still saving
                override fun handleOnBackPressed() {
                    quotaNavigation?.cancel()
                    lifecycleScope.withLoadingDialog(requireContext(), R.string.saving) {
                        // complete the parent job and wait all "saveConfig" jobs to finish
                        supervisorJob.complete()
                        supervisorJob.join()
                        scope.cancel()
                        findNavController().popBackStack()
                    }
                }
            })
    }

    /**
     * **TLDR:**
     * Intentionally empty, since we need to create PreferenceScreen during onStart,
     * or it will crash when MainActivity relaunches.
     *
     * **Long version:**
     * When `MainActivity` relaunches, its `onCreate` get called, and somewhere in `super.onCreate`
     * decided to `restoreChildFragmentState` of `NavHostFragment`, thus recreate the child fragment.
     * If that fragment was derived from `FcitxPreferenceFragment`, it needs to call `obtainConfig`
     * which would need the route params, and in turn needs `NavGraph`.
     * But at this time it's still in `MainActivity`'s `super.onCreate`, the Activity did not have
     * chance to set up `NavGraph` on `navController`, so accessing `lazyRoute` would crash.
     *
     * That is to say, if we declare `app:navGraph` on `<FragmentContainerView />` in `activity_main.xml`,
     * the graph would have been initialized when `NavHostFragment` got inflated, and does not suffer
     * from this problem? But maintain navigation destinations in XML is too tedious ...
     */
    final override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // make sure to create preference only once since `onViewCreated` is also called on Fragment resume
        if (preferenceScreen?.isEmpty() == false) return
        val context = requireContext()
        lifecycleScope.withLoadingDialog(context) {
            raw = fcitx.runOnReady { obtainConfig(this) }
            configLoaded = raw.findByName("cfg") != null && raw.findByName("desc") != null
            val layout = if (configLoaded) {
                getConfigLayout(context)?.copy(preeditStyleScope = getPreeditStyleScope())
            } else null
            preferenceScreen = if (configLoaded) {
                val section = getConfigSection()
                hasQuotaSettings = layout?.hasQuotaSettings(section) == true
                PreferenceScreenFactory.create(
                    preferenceManager,
                    preferenceFragmentManager,
                    raw,
                    ::save,
                    layout,
                    section,
                    { index ->
                        getConfigSectionRoute(context, index)?.let { route ->
                            val host = preferenceFragmentManager.primaryNavigationFragment ?: return@let
                            if (!hasQuotaSettings || index != layout?.quotaSectionIndex) {
                                host.navigateWithAnim(route)
                            } else if (quotaNavigation?.isActive != true) {
                                val controller = host.findNavController()
                                val entry = controller.currentBackStackEntry
                                // Defer the navigation so a same-turn Back can still cancel it.
                                quotaNavigation = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
                                    do {
                                        val pending = lastSave
                                        pending?.join()
                                    } while (pending !== lastSave)
                                    if (controller.currentBackStackEntry === entry &&
                                        preferenceFragmentManager.primaryNavigationFragment === host
                                    ) host.navigateWithAnim(route)
                                }
                            }
                        }
                    }
                ).apply {
                    if (isEmpty()) {
                        addPreference(R.string.no_config_options)
                    }
                }
            } else {
                preferenceManager.createPreferenceScreen(context).apply {
                    addPreference(R.string.config_addon_not_loaded)
                }
            }
            getShuangpinKeyboardInputMethod()?.let { uniqueName ->
                shuangpinKeyboardLayoutPreference(context, uniqueName)?.let { preference ->
                    preference.order = -1
                    preferenceScreen.addPreference(preference)
                }
                if (uniqueName != "rime" && layout?.blockedWordsInputMethod == null) {
                    preferenceScreen.addPreference(R.string.manage_blocked_words, onClick = {
                        preferenceFragmentManager.primaryNavigationFragment
                            ?.navigateWithAnim(SettingsRoute.BlockedWords(uniqueName))
                    })
                    val count = preferenceScreen.preferenceCount
                    if (count > 1) {
                        val blockedWords = preferenceScreen.getPreference(count - 1)
                        val previous = preferenceScreen.getPreference(count - 2)
                        val previousOrder = previous.order
                        previous.order = blockedWords.order
                        blockedWords.order = previousOrder
                    }
                }
            }
            onPreferenceScreenReady()
            PreferenceScrollHelper.scrollToPendingPreference(
                this@FcitxPreferenceFragment,
                viewModel,
                preferenceTabIndex
            )
        }
    }

    override fun onResume() {
        super.onResume()
        PreferenceScrollHelper.scrollToPendingPreference(
            this,
            viewModel,
            preferenceTabIndex
        )
    }

    override fun onStart() {
        super.onStart()
        if (shouldUpdateToolbarTitle) {
            viewModel.setToolbarTitle(getPageTitle())
        }
    }
}
