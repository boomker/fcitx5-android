/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.core

/** Display and commit behavior for a blocked word. Empty text is never valid. */
data class BlockedWordReplacement(val text: String, val inPhrases: Boolean)
