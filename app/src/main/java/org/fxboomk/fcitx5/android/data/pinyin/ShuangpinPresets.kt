/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.pinyin

/**
 * 随应用内置的双拼方案预设。
 *
 * 引擎侧（libime / fcitx5-chinese-addons）只内置了自然码、微软、紫光、拼音加加、
 * 中文之星、智能 ABC、小鹤、国标这八套方案，其余方案一律走「自定义双拼」这一条
 * `pinyin/sp.dat` 通道。预设的作用就是把这套映射直接随应用发出去，用户在
 * 「自定义双拼 → 音节映射」里一键套用，不需要再手工逐键配置或从文件导入。
 *
 * 预设只是初始值：套用之后方案仍然完全可编辑，并按普通自定义方案保存。
 */
object ShuangpinPresets {

    /**
     * 一套内置预设。
     *
     * @param id 该方案建议的输入法 id（`shuangpin-<id>`），需满足
     *   [ShuangpinLayoutKeys.isValidCustomSuffix]。套用预设时不会自动改 id：
     *   改 id 牵涉已启用输入法条目的迁移，由「输入法列表」里的改名入口负责。
     * @param name 方案名称，不能与 [CustomShuangpinSchemeCodec.BUILTIN_NAMES] 重名。
     * @param scheme 完整映射；`id` 字段在这里留空，由调用方决定是否改名。
     */
    data class Preset(
        val id: String,
        val name: String,
        val scheme: CustomShuangpinScheme
    )

    /** 全部内置预设，按展示顺序排列。 */
    val presets: List<Preset> = listOf(shoudao())

    fun byId(id: String): Preset? = presets.firstOrNull { it.id == id }

    /**
     * 首道双拼。
     *
     * 键位依据首道双拼官方键位图与官方 Rime 词典
     * （github.com/shoudaoshuangpin/shoudaoshouyouplus 的 `shoudao_layout.jpg`
     * 与 `hnsd/hnsd.primary.dict.yaml`，词典里 5 万余条纯双拼词条全部可由本映射复现）：
     *
     * - 声母：zh=v、ch=i、sh=e
     * - 韵母：iu=q ua=w ia=k uan=t ue=l ü=v üe=b uai=g ing=g uo=o un=z
     *   iong=h ong=h uang=x iang=x en=k eng=f ang=y an=j ao=d ai=l ei=m
     *   ie=r iao=p ui=v ou=s in=c ian=n
     * - 特殊音节（零声母）：a=aa ai=ai an=an ang=ay ao=ao
     *   e=ue ei=ui en=en eng=uf er=er o=oo ou=ou
     *
     * 与手写 ini 相比有两处需要说明：
     *
     * 1. 零声母标识用 `o`（libime 默认值）。首道双拼的零声母是「双写首字母 / 照全拼 /
     *    u 引导」三套写法，不使用 `o`+韵母键，因此不能启用 `*` 规则——`*` 会自动生成
     *    `ee`、`ei`、`ef`，正好与 sh+e（she）、sh+i（shi）、sh+eng（sheng）撞码，
     *    而首道双拼正是为了避开这三处冲突才把 e/ei/eng 改成 ue/ui/uf。
     * 2. 官方键位图上的 üan / ün 不需要单独映射：libime 的拼音表里 juan/jun 等音节
     *    本来就是 j+uan、j+un，所以 uan=t、un=z 已经覆盖；`van` / `vn` 不是本应用
     *    [CustomShuangpinSchemeCodec.FINALS] 中的合法韵母名，保留会被跳过。
     * 3. 网上流传的手写 ini 常把零声母 ang 写成 `AJ`，与官方键位图、官方词典（昂=ay）
     *    都不符，正确键位是 `AY`（ang 的韵母键是 y）。
     */
    fun shoudao(): Preset = Preset(
        id = "shoudao",
        name = "首道双拼",
        scheme = CustomShuangpinScheme(
            name = "首道双拼",
            zeroInitial = "o",
            initials = mapOf(
                "zh" to "v",
                "ch" to "i",
                "sh" to "e"
            ),
            finals = mapOf(
                "iu" to "q",
                "ua" to "w",
                "ia" to "k",
                "uan" to "t",
                "ue" to "l",
                "v" to "v",
                "ve" to "b",
                "uai" to "g",
                "ing" to "g",
                "uo" to "o",
                "un" to "z",
                "iong" to "h",
                "ong" to "h",
                "uang" to "x",
                "iang" to "x",
                "en" to "k",
                "eng" to "f",
                "ang" to "y",
                "an" to "j",
                "ao" to "d",
                "ai" to "l",
                "ei" to "m",
                "ie" to "r",
                "iao" to "p",
                "ui" to "v",
                "ou" to "s",
                "in" to "c",
                "ian" to "n"
            ),
            syllables = mapOf(
                "a" to listOf("aa"),
                "ai" to listOf("ai"),
                "an" to listOf("an"),
                "ang" to listOf("ay"),
                "ao" to listOf("ao"),
                "e" to listOf("ue"),
                "ei" to listOf("ui"),
                "en" to listOf("en"),
                "eng" to listOf("uf"),
                "er" to listOf("er"),
                "o" to listOf("oo"),
                "ou" to listOf("ou")
            )
        )
    )
}
