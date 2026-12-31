/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.testing

import android.os.Build
import android.view.WindowInsets
import android.widget.EditText
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService

/** A previous input view can still report isShown before the new editor has a keyboard. */
internal fun isImeVisibleForEditor(service: FcitxInputMethodService?, editor: EditText): Boolean =
    editor.hasWindowFocus() && editor.hasFocus() && service?.isInputViewShown == true &&
        service.currentInputEditorInfo?.fieldId == editor.id && service.currentInputConnection != null &&
        service.inputView?.isShown == true && (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
        editor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true)
