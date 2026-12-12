/*
 * Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package android.content.pm.parsing;

import static android.content.pm.parsing.FrameworkParsingPackageUtils.matchesTreblePattern;

import static com.google.common.truth.Truth.assertThat;

import androidx.test.filters.SmallTest;

import org.junit.Test;

@SmallTest
public class TrebleOverlayPatternTest {
    @Test
    public void wildcardHonorsEndsAndSegmentOrder() {
        assertThat(matchesTreblePattern("Xiaomi/raphael/raphael:16", "+*iaomi/raphael*")).isTrue();
        assertThat(matchesTreblePattern("Infinix/abc/Infinix-X604", "+Infinix/*/Infinix-X604*"))
                .isTrue();
        assertThat(matchesTreblePattern("a.b", "+a.b")).isTrue();
        assertThat(matchesTreblePattern("axb", "+a.b")).isFalse();
        assertThat(matchesTreblePattern("xabc", "+abc*")).isFalse();
        assertThat(matchesTreblePattern("abcx", "+*abc")).isFalse();
        assertThat(matchesTreblePattern("abc", "+ab*bc")).isFalse();
    }

    @Test
    public void alternativesMatchWholeDeviceIdentifiers() {
        assertThat(matchesTreblePattern("sunny_global", "+(mojito*|sunny*)")).isTrue();
        assertThat(matchesTreblePattern("20852", "+(19825|20851|20852)")).isTrue();
        assertThat(matchesTreblePattern("208520", "+(19825|20851|20852)")).isFalse();
        assertThat(matchesTreblePattern("RMX3241", "+[RMX324](1|2)")).isTrue();
        assertThat(matchesTreblePattern("RMX3243", "+[RMX324](1|2)")).isFalse();
    }

    @Test
    public void missingAndMalformedValuesDoNotMatch() {
        assertThat(matchesTreblePattern("", "+*")).isFalse();
        assertThat(matchesTreblePattern("abc", "a*")).isFalse();
        assertThat(matchesTreblePattern("abc", "+(abc|def")).isFalse();
        assertThat(matchesTreblePattern("abc", "+[abc")).isFalse();
    }
}
