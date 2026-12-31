/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.fragment.NavHostFragment
import com.google.android.material.snackbar.Snackbar
import org.fxboomk.fcitx5.android.BuildConfig
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.databinding.ActivityMainBinding
import org.fxboomk.fcitx5.android.ui.common.preference.PreferenceDialogFragmentFactory
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.ui.setup.SetupActivity
import org.fxboomk.fcitx5.android.utils.item
import org.fxboomk.fcitx5.android.utils.navigateWithAnim
import org.fxboomk.fcitx5.android.utils.parcelable
import org.fxboomk.fcitx5.android.utils.startActivity
import splitties.dimensions.dp
import splitties.resources.styledColor
import splitties.views.topPadding

class MainActivity : AppCompatActivity() {

    val viewModel: MainViewModel by viewModels()

    private lateinit var navController: NavController
    private lateinit var shareReceiveManager: ShareReceiveManager

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        supportFragmentManager.fragmentFactory =
            PreferenceDialogFragmentFactory(supportFragmentManager.fragmentFactory)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val statusBars = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            binding.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = navBars.left
                rightMargin = navBars.right
            }
            binding.jsVoiceAddFab.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = dp(20f).toInt() + navBars.bottom
            }
            binding.toolbar.topPadding = statusBars.top
            windowInsets
        }
        setContentView(binding.root)
        binding.toolbar.setTitleCentered(true)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)
        addMenuProvider(GlobalMenuProvider())
        navController = binding.navHostFragment.getFragment<NavHostFragment>().navController
        navController.graph = SettingsRoute.createGraph(navController)
        shareReceiveManager = ShareReceiveManager(this) { message, action ->
            Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).apply {
                action?.let { callback ->
                    setAction(R.string.edit) { callback() }
                }
            }.show()
        }
        viewModel.toolbarTitle.observe(this) {
            supportActionBar!!.title = it
        }
        viewModel.toolbarShadow.observe(this) {
            binding.toolbar.elevation = dp(if (it) 4f else 0f)
        }
        navController.addOnDestinationChangedListener { _, dest, _ ->
            dest.label?.let { viewModel.setToolbarTitle(it.toString()) }
            val isHome = navController.previousBackStackEntry == null
            binding.toolbar.setTitleCentered(isHome)
            supportActionBar?.setDisplayHomeAsUpEnabled(!isHome)
            if (dest.hasRoute<SettingsRoute.ThemeList>()) {
                viewModel.disableToolbarShadow()
            } else {
                viewModel.enableToolbarShadow()
            }
        }
        processIntent(intent, savedInstanceState)
        checkNotificationPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        processIntent(intent, null)
    }

    override fun onSupportNavigateUp(): Boolean {
        // prevent navigate up when child fragment has enabled `OnBackPressedCallback`
        if (onBackPressedDispatcher.hasEnabledCallbacks()) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        // "minimize" the activity if we can't go back
        return navController.navigateUp() || super.onSupportNavigateUp() || moveTaskToBack(false)
    }

    private fun processIntent(intent: Intent?, savedInstanceState: Bundle? = null) {
        val action = intent?.action ?: return
        when (action) {
            Intent.ACTION_MAIN -> if (SetupActivity.shouldShowUp()) {
                startActivity<SetupActivity>()
            }
            Intent.ACTION_VIEW -> intent.data?.let {
                AlertDialog.Builder(this)
                    .setTitle(R.string.pinyin_dict)
                    .setMessage(R.string.whether_import_dict)
                    .setNegativeButton(android.R.string.cancel) { _, _ -> }
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        navController.popBackStack(SettingsRoute.Index, false)
                        navController.navigateWithAnim(SettingsRoute.PinyinDict(it))
                    }
                    .show()
            }
            Intent.ACTION_RUN -> {
                val route = intent.parcelable<SettingsRoute>(EXTRA_SETTINGS_ROUTE) ?: return
                if (savedInstanceState != null && route is SettingsRoute.AddPinyinCustomPhrase) return
                navController.popBackStack(SettingsRoute.Index, false)
                navController.navigateWithAnim(route)
            }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                shareReceiveManager.handle(intent, savedInstanceState)
            }
        }
    }
    
    private inner class GlobalMenuProvider : MenuProvider {
        private val tint = styledColor(android.R.attr.colorControlNormal)

        init {
            viewModel.toolbarSaveButtonOnClickListener.observe(this@MainActivity) {
                invalidateMenu()
            }
            viewModel.pluginMenuVisible.observe(this@MainActivity) {
                invalidateMenu()
                updateJsVoiceAddFabVisibility()
            }
            viewModel.pluginJsTabVisible.observe(this@MainActivity) {
                updateJsVoiceAddFabVisibility()
            }
        }

        private fun updateJsVoiceAddFabVisibility() {
            binding.jsVoiceAddFab.visibility = if (
                viewModel.pluginMenuVisible.value == true && viewModel.pluginJsTabVisible.value == true
            ) View.VISIBLE else View.GONE
        }

        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            viewModel.toolbarSaveButtonOnClickListener.value?.let { listener ->
                menu.item(R.string.save, R.drawable.ic_baseline_save_24, tint, true) {
                    listener()
                }
            }
            if (viewModel.pluginMenuVisible.value == true) {
                menu.item(R.string.manage_plugins, R.drawable.ic_baseline_apps_24, tint, true) {
                    viewModel.triggerPluginMenu()
                }
            }
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean = false
    }

    private var needNotifications by AppPrefs.getInstance().internal.needNotifications

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                needNotifications = true
                return
            }
            // do not ask again if user denied the request
            if (!needNotifications) return
            // always show a dialog to explain why we need notification permission,
            // regardless of `shouldShowRequestPermissionRationale(...)`
            AlertDialog.Builder(this)
                .setIconAttribute(android.R.attr.alertDialogIcon)
                .setTitle(R.string.notification_permission_title)
                .setMessage(R.string.notification_permission_message)
                .setNegativeButton(R.string.i_do_not_need_it) { _, _ ->
                    // do not ask again if user denied the request
                    needNotifications = false
                }
                .setPositiveButton(R.string.grant_permission) { _, _ ->
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
                }
                .show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 0) return
        // do not ask again if user denied the request
        needNotifications = grantResults.getOrNull(0) == PackageManager.PERMISSION_GRANTED
    }

    override fun onStop() {
        try {
            // Persist non-Rime state; Rime's save would release all sessions
            // and sync user data, which delays the next keyboard pull-up.
            viewModel.fcitx.runIfReady {
                saveNonRimeState()
            }
        } catch (error: IllegalStateException) {
            if (error.message?.contains("is disconnected") != true) throw error
        } finally {
            super.onStop()
        }
    }

    companion object {
        const val EXTRA_SETTINGS_ROUTE = "${BuildConfig.APPLICATION_ID}.EXTRA_SETTINGS_ROUTE"
    }

}
