/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

/** The recognizer becomes ready after DOWN. Only a pointer already on space can own a slide. */
internal class VoiceActionGesture<T : Any> {
    private val downX = FloatArray(32)
    private val downY = FloatArray(32)
    private var pointers = 0
    private var previousTarget: T? = null
    var owner = -1
        private set

    fun down(id: Int, x: Float, y: Float) {
        pointers = pointers or (1 shl id)
        downX[id] = x
        downY[id] = y
    }

    fun up(id: Int) {
        pointers = pointers and (1 shl id).inv()
        if (owner == id) owner = -1
    }

    fun reset() {
        pointers = 0
        owner = -1
        previousTarget = null
    }

    fun startHold(onSpace: (Float, Float) -> Boolean) {
        previousTarget = null
        owner = downX.indices.singleOrNull { id ->
            pointers and (1 shl id) != 0 && onSpace(downX[id], downY[id])
        } ?: -1
    }

    inline fun enter(id: Int, target: T?, enabled: Boolean, activate: (T) -> Boolean): Boolean {
        if (owner < 0 || id != owner || target === previousTarget) return false
        // Track disabled targets and exits too. Another pointer's MOVE can repeat the owner's hit.
        previousTarget = target
        if (target == null || !enabled || !activate(target)) return false
        owner = -1
        return true
    }
}
