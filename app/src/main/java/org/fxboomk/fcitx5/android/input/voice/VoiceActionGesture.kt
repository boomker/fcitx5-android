/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

/** The recognizer becomes ready after DOWN. Only a pointer already on space can own a slide. */
internal class VoiceActionGesture<T : Any> {
    private val downX = FloatArray(32)
    private val downY = FloatArray(32)
    private var pointers = 0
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
    }

    fun startHold(onSpace: (Float, Float) -> Boolean) {
        owner = downX.indices.singleOrNull { id ->
            pointers and (1 shl id) != 0 && onSpace(downX[id], downY[id])
        } ?: -1
    }

    fun select(id: Int, target: T?, enabled: Boolean): Boolean {
        if (owner < 0 || id != owner) return false
        return target != null && enabled
    }

    inline fun release(id: Int, target: T?, enabled: Boolean, activate: (T) -> Boolean): Boolean {
        if (owner < 0 || id != owner) return false
        owner = -1
        if (target == null || !enabled) return false
        return activate(target)
    }
}
