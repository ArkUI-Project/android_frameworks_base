/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.pipeline.mobile.data.repository.prod

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ArkUiSignalLevelTest {
    @Test
    fun nrThresholdsAndFallbacks() {
        assertThat(fuxiNrDisplayLevel(2, -84)).isEqualTo(4)
        assertThat(fuxiNrDisplayLevel(1, -96)).isEqualTo(3)
        assertThat(fuxiNrDisplayLevel(1, -87)).isEqualTo(4)
        assertThat(fuxiNrDisplayLevel(1, -88)).isEqualTo(3)
        assertThat(fuxiNrDisplayLevel(1, -97)).isEqualTo(3)
        assertThat(fuxiNrDisplayLevel(1, -98)).isEqualTo(2)
        assertThat(fuxiNrDisplayLevel(1, -105)).isEqualTo(2)
        assertThat(fuxiNrDisplayLevel(1, -106)).isEqualTo(1)
        assertThat(fuxiNrDisplayLevel(0, -75)).isEqualTo(0)
        assertThat(fuxiNrDisplayLevel(2, 2147483647)).isEqualTo(2)
        assertThat(fuxiNrDisplayLevel(1, 0)).isEqualTo(1)
        assertThat(fuxiNrDisplayLevel(3, -101)).isEqualTo(3)
    }
}
