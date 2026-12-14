/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePermissionRequestsTest {
    @Test
    fun holdReportsEachDenialOnceAndNeverRestartsAfterConsent() {
        val requests = VoicePermissionRequests()
        var errors = 0
        repeat(2) {
            val id = requests.begin(onDenied = { errors++ })
            requests.complete(id, false)
            requests.complete(id, false)
            assertFalse(requests.isPending)
        }
        requests.complete(requests.begin(onDenied = { errors++ }), true)
        assertEquals(2, errors)
        assertFalse(requests.isPending)
    }

    @Test
    fun lateResultsCannotConsumeANewerRequest() {
        val requests = VoicePermissionRequests()
        val old = requests.begin({ error("stale denial") }, { error("stale retry") })
        requests.clear()
        var starts = 0
        val id = requests.begin({ error("unexpected denial") }, { starts++ })
        requests.complete(old, true)
        requests.complete(old, false)
        assertTrue(requests.isPending)
        requests.complete(id, true)
        requests.complete(id, true)
        assertEquals(1, starts)
        assertFalse(requests.isPending)
    }
}
