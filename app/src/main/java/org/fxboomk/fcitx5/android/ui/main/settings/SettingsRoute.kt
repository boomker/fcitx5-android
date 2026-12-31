/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.ui.main.settings

import android.net.Uri
import android.os.Parcelable
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.createGraph
import androidx.navigation.fragment.fragment
import androidx.savedstate.SavedState
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.data.quickphrase.QuickPhrase
import org.fxboomk.fcitx5.android.ui.main.AboutFragment
import org.fxboomk.fcitx5.android.ui.main.DeveloperFragment
import org.fxboomk.fcitx5.android.ui.main.LicensesFragment
import org.fxboomk.fcitx5.android.ui.main.MainFragment
import org.fxboomk.fcitx5.android.ui.main.PluginFragment
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigFragment
import org.fxboomk.fcitx5.android.ui.main.settings.addon.FuzzyConfigFragment
import org.fxboomk.fcitx5.android.ui.main.settings.addon.PinyinTextConfigFragment
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonListFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.AdvancedSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.ClipboardSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.KeyboardBasicSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.KeyboardKeyAndGestureSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.KeyboardLayoutAndSplitSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.KeyboardSettingsHomeFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.KeyboardTouchAndSoundSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.KeyboardVoiceSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.LlmAdvancedSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.LlmSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.SymbolSettingsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.global.GlobalConfigFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.BlockedWordsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.CustomShuangpinFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.InputMethodConfigFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.InputMethodListFragment
import org.fxboomk.fcitx5.android.ui.main.settings.rime.RimeDataDirectoryFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeAnimationFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeAppearanceFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeCandidateStyleFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeKeyStyleFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeModeFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeOtherStyleFragment
import org.fxboomk.fcitx5.android.ui.main.settings.theme.ThemeToolbarStyleFragment
import org.fxboomk.fcitx5.android.utils.AppUtil
import org.fxboomk.fcitx5.android.utils.config.ConfigDescriptor
import org.fxboomk.fcitx5.android.utils.parcelable
import kotlin.reflect.typeOf

@Parcelize
sealed class SettingsRoute : Parcelable {

    /* ========== Index ========== */

    @Serializable
    data object Index : SettingsRoute()

    /* ========== Fcitx ========== */

    @Serializable
    data object GlobalConfig : SettingsRoute()

    @Serializable
    data object InputMethodList : SettingsRoute()

    @Serializable
    data class InputMethodConfig(val name: String, val uniqueName: String) : SettingsRoute()

    @Serializable
    data class BlockedWords(val uniqueName: String) : SettingsRoute()

    @Serializable
    data object CustomShuangpin : SettingsRoute()

    @Serializable
    data object AddonList : SettingsRoute()

    @Serializable
    data class AddonConfig(val name: String, val uniqueName: String) : SettingsRoute()

    @Serializable
    data class ConfigSection(
        val pageTitle: String,
        val uniqueName: String,
        val isAddon: Boolean,
        val sectionIndex: Int,
        val sectionTitle: String
    ) : SettingsRoute()

    @Serializable
    data class FuzzyConfig(
        val pageTitle: String,
        val uniqueName: String,
        val isAddon: Boolean,
        val sectionTitle: String
    ) : SettingsRoute()

    @Serializable
    data class PinyinTextConfig(val sectionTitle: String) : SettingsRoute()

    @Serializable
    data object RimeDataDirectory : SettingsRoute()

    /* ========== Android ========== */

    @Serializable
    data object Theme : SettingsRoute()

    @Serializable
    data object Language : SettingsRoute()

    @Serializable
    data object ThemeList : SettingsRoute()

    @Serializable
    data object ThemeKeyStyle : SettingsRoute()

    @Serializable
    data object ThemeToolbarStyle : SettingsRoute()

    @Serializable
    data object ThemeCandidateStyle : SettingsRoute()

    @Serializable
    data object ThemeAnimation : SettingsRoute()

    @Serializable
    data object ThemeMode : SettingsRoute()

    @Serializable
    data object ThemeOtherStyle : SettingsRoute()

    @Serializable
    data object VirtualKeyboard : SettingsRoute()

    @Serializable
    data object VirtualKeyboardBasic : SettingsRoute()

    @Serializable
    data object VirtualKeyboardVoice : SettingsRoute()

    @Serializable
    data object VirtualKeyboardTouchAndSound : SettingsRoute()

    @Serializable
    data object VirtualKeyboardKeyAndGesture : SettingsRoute()

    @Serializable
    data object VirtualKeyboardLayoutAndSplit : SettingsRoute()

    @Serializable
    data object Symbol : SettingsRoute()

    @Serializable
    data object Clipboard : SettingsRoute()

    @Serializable
    data object Plugin : SettingsRoute()

    @Serializable
    data object Llm : SettingsRoute()

    @Serializable
    data object LlmAdvanced : SettingsRoute()

    @Serializable
    data object Advanced : SettingsRoute()

    @Serializable
    data object Developer : SettingsRoute()

    @Serializable
    data object License : SettingsRoute()

    @Serializable
    data object About : SettingsRoute()

    /* ========== External ========== */

    @Serializable
    data class ListConfig(val params: Params) : SettingsRoute() {
        @Parcelize
        @Serializable
        data class Params(
            val cfg: RawConfig,
            val desc: ConfigDescriptor<*, *>,
            val title: String? = null
        ) : Parcelable {
            companion object {
                // https://developer.android.com/guide/navigation/design/kotlin-dsl#custom-types
                val NavType = object : NavType<Params>(isNullableAllowed = false) {
                    override fun put(bundle: SavedState, key: String, value: Params) {
                        bundle.putParcelable(key, value)
                    }

                    override fun get(bundle: SavedState, key: String): Params? {
                        return bundle.parcelable<Params>(key)
                    }

                    override fun serializeAsValue(value: Params): String {
                        // Serialized values must always be Uri encoded
                        return Uri.encode(Json.encodeToString(value))
                    }

                    override fun parseValue(value: String): Params {
                        // Navigation decodes the string before passing it to parseValue()
                        return Json.decodeFromString(value)
                    }
                }
            }
        }

        constructor(cfg: RawConfig, desc: ConfigDescriptor<*, *>, title: String? = null) :
            this(Params(cfg, desc, title))

        val desc: ConfigDescriptor<*, *>
            get() = params.desc
        val cfg: RawConfig
            get() = params.cfg
    }

    @Serializable
    data class PinyinDict(val uri: String? = null) : SettingsRoute() {
        constructor(uri: Uri) : this(uri.toString())
    }

    @Serializable
    data class Punctuation(val title: String, val lang: String? = null) : SettingsRoute()

    @Serializable
    data object QuickPhraseList : SettingsRoute()

    @Serializable
    data class QuickPhraseEdit(val param: Param) : SettingsRoute() {
        constructor(quickPhrase: QuickPhrase) : this(Param(quickPhrase))

        @Serializable
        @Parcelize
        data class Param(val quickPhrase: QuickPhrase) : Parcelable {
            companion object {
                val NavType = object : NavType<Param>(isNullableAllowed = false) {
                    override fun put(bundle: SavedState, key: String, value: Param) {
                        bundle.putParcelable(key, value)
                    }

                    override fun get(bundle: SavedState, key: String): Param? {
                        return bundle.parcelable<Param>(key)
                    }

                    override fun serializeAsValue(value: Param): String {
                        return Uri.encode(Json.encodeToString(value))
                    }

                    override fun parseValue(value: String): Param {
                        return Json.decodeFromString(value)
                    }
                }
            }
        }
    }

    @Serializable
    data object PinyinCustomPhrase : SettingsRoute()

    @Serializable
    data class AddPinyinCustomPhrase(val candidateText: String) : SettingsRoute()

    @Serializable
    data class MultiSelect(
        val title: String,
        val addon: String,
        val path: String,
        val option: String,
        val min: Int = 0
    ) : SettingsRoute()

    companion object {
        fun createGraph(controller: NavController) = controller.createGraph(Index) {
            val ctx = controller.context
            val appLabel = AppUtil.appLabel(ctx)

            /* ========== Index ========== */

            fragment<MainFragment, Index> {
                label = appLabel
            }

            /* ========== Fcitx ========== */

            fragment<GlobalConfigFragment, GlobalConfig>()
            fragment<InputMethodListFragment, InputMethodList> {
                label = ctx.getString(R.string.input_methods)
            }
            fragment<InputMethodConfigFragment, InputMethodConfig>()
            fragment<BlockedWordsFragment, BlockedWords> {
                label = ctx.getString(R.string.manage_blocked_words)
            }
            fragment<CustomShuangpinFragment, CustomShuangpin> {
                label = ctx.getString(R.string.custom_shuangpin)
            }
            fragment<AddonListFragment, AddonList> {
                label = ctx.getString(R.string.addons)
            }
            fragment<AddonConfigFragment, AddonConfig>()
            fragment<ConfigSectionFragment, ConfigSection>()
            fragment<FuzzyConfigFragment, FuzzyConfig>()
            fragment<PinyinTextConfigFragment, PinyinTextConfig>()
            fragment<RimeDataDirectoryFragment, RimeDataDirectory> {
                label = ctx.getString(R.string.rime_data_directory_management)
            }

            /* ========== Android ========== */

            fragment<ThemeAppearanceFragment, Theme> {
                label = ctx.getString(R.string.theme_appearance)
            }
            fragment<LanguageFragment, Language> {
                label = ctx.getString(R.string.language)
            }
            fragment<ThemeFragment, ThemeList> {
                label = ctx.getString(R.string.keyboard_theme)
            }
            fragment<ThemeKeyStyleFragment, ThemeKeyStyle> {
                label = ctx.getString(R.string.theme_category_key_style)
            }
            fragment<ThemeToolbarStyleFragment, ThemeToolbarStyle> {
                label = ctx.getString(R.string.theme_category_toolbar_style)
            }
            fragment<ThemeCandidateStyleFragment, ThemeCandidateStyle> {
                label = ctx.getString(R.string.theme_category_candidate_style)
            }
            fragment<ThemeAnimationFragment, ThemeAnimation> {
                label = ctx.getString(R.string.theme_category_animation)
            }
            fragment<ThemeModeFragment, ThemeMode> {
                label = ctx.getString(R.string.theme_category_theme_mode)
            }
            fragment<ThemeOtherStyleFragment, ThemeOtherStyle> {
                label = ctx.getString(R.string.theme_category_other_style)
            }
            fragment<KeyboardSettingsHomeFragment, VirtualKeyboard> {
                label = ctx.getString(R.string.virtual_keyboard)
            }
            fragment<KeyboardBasicSettingsFragment, VirtualKeyboardBasic> {
                label = ctx.getString(R.string.keyboard_settings_basic_behavior)
            }
            fragment<KeyboardVoiceSettingsFragment, VirtualKeyboardVoice> {
                label = ctx.getString(R.string.keyboard_category_voice)
            }
            fragment<KeyboardTouchAndSoundSettingsFragment, VirtualKeyboardTouchAndSound> {
                label = ctx.getString(R.string.keyboard_settings_touch_and_sound)
            }
            fragment<KeyboardKeyAndGestureSettingsFragment, VirtualKeyboardKeyAndGesture> {
                label = ctx.getString(R.string.keyboard_settings_key_and_gesture)
            }
            fragment<KeyboardLayoutAndSplitSettingsFragment, VirtualKeyboardLayoutAndSplit> {
                label = ctx.getString(R.string.keyboard_settings_layout_and_split)
            }
            fragment<SymbolSettingsFragment, Symbol> {
                label = ctx.getString(R.string.emoji_and_symbols)
            }
            fragment<ClipboardSettingsFragment, Clipboard> {
                label = ctx.getString(R.string.clipboard)
            }
            fragment<PluginFragment, Plugin> {
                label = ctx.getString(R.string.plugins)
            }
            fragment<LlmSettingsFragment, Llm> {
                label = ctx.getString(R.string.llm_settings_title)
            }
            fragment<LlmAdvancedSettingsFragment, LlmAdvanced> {
                label = ctx.getString(R.string.llm_advanced)
            }
            fragment<AdvancedSettingsFragment, Advanced> {
                label = ctx.getString(R.string.advanced)
            }
            fragment<DeveloperFragment, Developer> {
                label = ctx.getString(R.string.developer)
            }
            fragment<LicensesFragment, License> {
                label = ctx.getString(R.string.license)
            }
            fragment<AboutFragment, About> {
                label = ctx.getString(R.string.about)
            }

            /* ========== External ========== */

            fragment<ListFragment, ListConfig>(
                typeMap = mapOf(typeOf<ListConfig.Params>() to ListConfig.Params.NavType)
            )
            fragment<PinyinDictionaryFragment, PinyinDict> {
                label = ctx.getString(R.string.pinyin_config_manage_dictionaries)
            }
            fragment<PunctuationEditorFragment, Punctuation>()
            fragment<QuickPhraseListFragment, QuickPhraseList> {
                label = ctx.getString(R.string.quickphrase_editor)
            }
            fragment<QuickPhraseEditFragment, QuickPhraseEdit>(
                typeMap = mapOf(typeOf<QuickPhraseEdit.Param>() to QuickPhraseEdit.Param.NavType)
            )
            fragment<PinyinCustomPhraseFragment, PinyinCustomPhrase>()
            fragment<PinyinCustomPhraseFragment, AddPinyinCustomPhrase>()
            fragment<GenericMultiSelectFragment, MultiSelect>()
        }
    }
}
