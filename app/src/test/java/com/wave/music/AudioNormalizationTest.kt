package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioNormalizationTest {
    @Test fun absentQuietAndInvalidMetadataDoNotBoost() {
        listOf(null, Float.NaN, Float.POSITIVE_INFINITY, -6f, 0f).forEach {
            assertEquals(1f, normalizationGain(true, it), 0f)
        }
    }

    @Test fun knownLoudnessAttenuatesWithoutChangingSilenceOrClippingPeaks() {
        val gain = normalizationGain(true, 6.0206f)
        assertEquals(0.5f, gain, 0.0001f)
        assertEquals(0f, 0f * gain, 0f)
        assertEquals(-0.4995f, -0.999f * gain, 0.0001f)
        assertTrue(0.999f * gain <= 1f)
    }

    @Test fun disabledNormalizationIsUnityAndAttenuationIsCapped() {
        assertEquals(1f, normalizationGain(false, 6f), 0f)
        assertEquals(0.25f, normalizationGain(true, 80f), 0f)
    }
}
