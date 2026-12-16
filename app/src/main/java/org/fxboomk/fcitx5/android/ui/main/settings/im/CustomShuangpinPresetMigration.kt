/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.daemon.FcitxConnection

/** Save a preset and migrate its live input method entry only after Fcitx is ready. */
internal suspend fun FcitxConnection.applyShuangpinPresetWhenReady(
    savePreset: () -> Result<Unit>,
    migrateInputMethod: suspend FcitxAPI.() -> Unit
) {
    runOnReady {
        savePreset().getOrThrow()
        migrateInputMethod()
    }
}
