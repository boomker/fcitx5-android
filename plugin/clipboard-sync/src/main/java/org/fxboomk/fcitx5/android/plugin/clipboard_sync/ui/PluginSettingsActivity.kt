package org.fxboomk.fcitx5.android.plugin.clipboard_sync.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.Toolbar
import androidx.core.os.LocaleListCompat
import org.fxboomk.fcitx5.android.common.ipc.FcitxRemoteConnection
import org.fxboomk.fcitx5.android.common.ipc.IFcitxRemoteService
import org.fxboomk.fcitx5.android.common.ipc.bindFcitxRemoteService
import org.fxboomk.fcitx5.android.plugin.clipboard_sync.BuildConfig
import org.fxboomk.fcitx5.android.plugin.clipboard_sync.R

class PluginSettingsActivity : AppCompatActivity() {

    private var hostConnection: FcitxRemoteConnection? = null

    override fun onStart() {
        super.onStart()
        // Query the host for every entry point, including the launcher and notification.
        hostConnection = runCatching {
            bindFcitxRemoteService(BuildConfig.MAIN_APPLICATION_ID, onConnected = ::updateHostLanguage)
        }.getOrNull()
    }

    override fun onResume() {
        super.onResume()
        hostConnection?.remoteService?.let(::updateHostLanguage)
    }

    override fun onStop() {
        hostConnection?.let { runCatching { unbindService(it) } }
        hostConnection = null
        super.onStop()
    }

    private fun updateHostLanguage(service: IFcitxRemoteService) {
        // Older hosts do not implement the language query; retain the current language.
        val tag = runCatching { service.appLanguageTag }.getOrNull() ?: return
        val locales = LocaleListCompat.forLanguageTags(tag)
        if (AppCompatDelegate.getApplicationLocales() != locales) {
            AppCompatDelegate.setApplicationLocales(locales)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_plugin_settings)

        findViewById<Toolbar>(R.id.toolbar).also {
            setSupportActionBar(it)
        }
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.settings_title)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settings_container, SettingsActivity.SettingsFragment())
                .commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStack()
        } else {
            finish()
        }
        return true
    }
}
