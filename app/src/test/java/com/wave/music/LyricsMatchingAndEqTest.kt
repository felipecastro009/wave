package com.wave.music

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsMatchingAndEqTest {
    @Test fun lyricsMatchingRejectsWrongSongOrArtist() {
        assertTrue(lyricsMatchScore("Evidências", "Chitãozinho & Xororó", 280, "Evidencias", "Chitaozinho & Xororo", 279) >= 50)
        assertTrue(lyricsMatchScore("Evidências", "Outro Artista", 280, "Evidências", "Chitãozinho & Xororó", 280) < 0)
        assertTrue(lyricsMatchScore("Outra Música", "Chitãozinho & Xororó", 280, "Evidências", "Chitãozinho & Xororó", 280) < 0)
        assertTrue(lyricsMatchScore("Evidências", "Chitãozinho & Xororó", 120, "Evidências", "Chitãozinho & Xororó", 280) < 50)
    }

    @Test fun lyricsNormalizationIgnoresAccentsAndPunctuation() {
        assertTrue(lyricsNormalize("  Canção (Ao Vivo)! ") == "cancao ao vivo")
    }

    @Test fun parametricEqProcessesPcm16AndFloat() {
        val pcm16 = ByteBuffer.allocate(2 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        repeat(1024) { pcm16.putShort((4096).toShort()) }
        pcm16.flip()
        val eq16 = ParametricEqProcessor()
        eq16.setPreset(EqualizerPreset.BassBoost)
        eq16.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        eq16.queueInput(pcm16)
        val out16 = eq16.getOutput().order(ByteOrder.LITTLE_ENDIAN).duplicate()
        out16.position(0)
        var changed16 = false
        while (out16.remaining() >= 2) {
            if (out16.short != (4096).toShort()) changed16 = true
        }
        assertTrue("16-bit PCM should be equalized", changed16)

        val pcmFloat = ByteBuffer.allocate(4 * 512).order(ByteOrder.LITTLE_ENDIAN)
        repeat(512) { pcmFloat.putFloat(0.15f) }
        pcmFloat.flip()
        val eqFloat = ParametricEqProcessor()
        eqFloat.setPreset(EqualizerPreset.BassBoost)
        eqFloat.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        eqFloat.queueInput(pcmFloat)
        val outFloat = eqFloat.getOutput().order(ByteOrder.LITTLE_ENDIAN).duplicate()
        outFloat.position(0)
        var changedFloat = false
        while (outFloat.remaining() >= 4) {
            if (kotlin.math.abs(outFloat.float - 0.15f) > 0.0001f) changedFloat = true
        }
        assertTrue("float PCM should be equalized", changedFloat)
        assertFalse(eqFloat.isEnded)
    }

    @Test fun audioEffectsAppliesPresetBeforeSessionExists() {
        val shared = ParametricEqProcessor.shared
        shared.setPreset(EqualizerPreset.Off)
        val controller = AudioEffectsController()
        controller.apply(C.AUDIO_SESSION_ID_UNSET, EqualizerPreset.BassBoost)
        assertTrue(shared.exportProfileJson().contains("5.0"))
        controller.apply(C.AUDIO_SESSION_ID_UNSET, EqualizerPreset.Off)
        shared.setPreset(EqualizerPreset.Off)
    }

    @Test fun opusAndFlacPreferSoftwareDecoders() {
        assertTrue(UnsafePlatformDecoders.prefersSoftwareFor(androidx.media3.common.MimeTypes.AUDIO_OPUS))
        assertTrue(UnsafePlatformDecoders.prefersSoftwareFor(androidx.media3.common.MimeTypes.AUDIO_FLAC))
        assertFalse(UnsafePlatformDecoders.prefersSoftwareFor(androidx.media3.common.MimeTypes.AUDIO_AAC))
    }
}
