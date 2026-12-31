/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.preedit

import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.FormattedText

internal fun FcitxEvent.InputPanelEvent.Data.localizedQuickPhraseAuxUp(prompt: String): FormattedText {
    if (!quickPhraseActive || auxUp.isEmpty()) return auxUp
    // QuickPhraseTempMode keeps the gettext mode label in the first Text segment;
    // its optional hint follows in separate segments. Preserve those verbatim.
    val oldLength = auxUp.strings[0].length
    val strings = auxUp.strings.copyOf().also { it[0] = prompt }
    val cursor = if (auxUp.cursor < 0) auxUp.cursor else {
        if (auxUp.cursor < oldLength) auxUp.cursor.coerceAtMost(prompt.length)
        else auxUp.cursor + prompt.length - oldLength
    }
    return auxUp.copy(strings = strings, cursor = cursor)
}
