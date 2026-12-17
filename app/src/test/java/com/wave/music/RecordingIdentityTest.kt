package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingIdentityTest {
    private val record = Record("album", "Álbum", "Artista", "", ArtKey.Night)
    private fun track(
        id: String,
        title: String,
        artist: String = "Artista",
        artists: List<String> = listOf(artist),
        album: String = "Álbum",
        seconds: Int = 200
    ) = Track(id, title, record.copy(name = album, artist = artist), seconds, artists)

    private fun merges(a: Track, b: Track) =
        assertEquals(DiversityEngine.canonicalTrackKey(a), DiversityEngine.canonicalTrackKey(b))

    private fun differs(a: Track, b: Track) =
        assertNotEquals(DiversityEngine.canonicalTrackKey(a), DiversityEngine.canonicalTrackKey(b))

    @Test fun unicodeTitlesAreNotErasedAndEditorialNoiseIsRemoved() {
        val cjkA = track("a", "夜に駆ける")
        val cjkEdited = track("b", "夜に駆ける (Official Audio)")
        merges(cjkA, cjkEdited)
        differs(cjkA, track("c", "夜に駆ける (Ao Vivo)"))
        val arabic = track("d", "قلبي")
        assertTrue(DiversityEngine.canonicalTrackKey(arabic).contains("قلبي"))
        differs(arabic, track("e", "قلبي (Live)"))
        val latin = track("f", "Coração")
        merges(latin, track("g", "Coracao (Official Music Video)"))
        val official = track("h", "Luz (Vídeo Oficial)", album = "Luz")
        merges(track("i", "Luz - Official Audio", album = "Luz"), official)
    }

    @Test fun studioAndAllVersionFamiliesRemainDistinct() {
        val studio = track("s", "Horizonte", album = "Álbum")
        listOf(
            track("l", "Horizonte (Ao Vivo)", album = "Álbum"),
            track("ac", "Horizonte (Acústico)", album = "Álbum"),
            track("inst", "Horizonte (Instrumental)", album = "Álbum"),
            track("pb", "Horizonte (Playback)", album = "Álbum"),
            track("rm", "Horizonte (Rematered / Remastered 2024)", album = "Álbum"),
            track("rx", "Horizonte (Remix)", album = "Álbum")
        ).forEach { differs(studio, it) }
        differs(track("l1", "Horizonte (Ao Vivo)", album = "Álbum"), track("l2", "Horizonte (Ao Vivo em Recife)", album = "Álbum"))
        differs(track("l3", "Horizonte (Instrumental)", album = "Álbum"), track("l4", "Horizonte (Playback)", album = "Álbum"))
        differs(track("l5", "Horizonte (Remastered 2024)", album = "Álbum"), track("l6", "Horizonte (Remastered 2025)", album = "Álbum"))
    }

    @Test fun liveLocationYearTourAndRemixerArePreserved() {
        val live = track("live", "Horizonte (Ao Vivo)", artists = listOf("Boogarins"), album = "Ao Vivo")
        val recife = track("recife", "Horizonte (Ao Vivo em Recife)", artists = listOf("Boogarins"), album = "Ao Vivo em Recife")
        val natal = track("natal", "Horizonte (Ao Vivo em Natal)", artists = listOf("Boogarins"), album = "Ao Vivo em Natal")
        val tour2024 = track("tour", "Horizonte (Ao Vivo - Turnê 2024)", artists = listOf("Boogarins"), album = "Turnê 2024")
        differs(live, recife)
        differs(recife, natal)
        differs(tour2024, recife)
        // The album can carry the location while the title carries only "Ao Vivo".
        val split = track("split", "Horizonte (Ao Vivo)", artists = listOf("Boogarins"), album = "Ao Vivo em Recife")
        merges(recife, split)
        merges(recife, track("dash-recife", "Horizonte - Ao Vivo em Recife", artists = listOf("Boogarins"), album = "Álbum"))
        merges(tour2024, track("dash-tour", "Horizonte - Ao Vivo - Turnê 2024", artists = listOf("Boogarins"), album = "Álbum"))
        val remixA = track("ra", "Horizonte (DJ A Remix)", artists = listOf("Boogarins"), album = "Álbum")
        val remixADash = track("rad", "Horizonte - DJ A Remix", artists = listOf("Boogarins"), album = "Álbum")
        val remixB = track("rb", "Horizonte (DJ B Remix)", artists = listOf("Boogarins"), album = "Álbum")
        merges(remixA, remixADash)
        differs(remixA, remixB)
    }

    @Test fun ambiguousLiveWordAloneDoesNotCreateAVersion() {
        val a = track("a", "Live Forever", artists = listOf("Oasis"), album = "Definitely Maybe")
        val b = track("b", "Live Forever (Live)", artists = listOf("Oasis"), album = "Definitely Maybe")
        differs(a, b)
        val c = track("c", "Live Forever", artists = listOf("Outra Banda"), album = "Definitely Maybe")
        differs(a, c)
        // A clear version in the album still distinguishes the studio recording.
        val studio = track("s", "Horizonte", artists = listOf("Boogarins"), album = "Álbum")
        val albumLive = track("al", "Horizonte", artists = listOf("Boogarins"), album = "Ao Vivo em Recife")
        differs(studio, albumLive)
    }

    @Test fun featAndPartFormattingDoesNotCreateClonesButRealCreditsDo() {
        val base = track("base", "Horizonte (part. Céu)", artists = listOf("Boogarins"))
        merges(base, track("plain", "Horizonte", artists = listOf("Boogarins")))
        val dashPart = track("dash", "Horizonte - part. Céu", artists = listOf("Boogarins"))
        merges(base, dashPart)
        val featBase = track("feat-base", "Luz (feat. Céu)", artists = listOf("Boogarins", "Céu"))
        val featDash = track("feat-dash", "Luz - part. Céu", artists = listOf("Céu", "Boogarins"))
        merges(featBase, featDash)
        val collaboration = track("collab", "Luz", artists = listOf("Boogarins", "Céu"))
        differs(collaboration, track("solo", "Luz", artists = listOf("Boogarins")))
        differs(track("cover", "Luz", artists = listOf("Outra Banda")), track("solo2", "Luz", artists = listOf("Boogarins")))
        differs(track("part2", "Luz Part 2", artists = listOf("Boogarins")), track("part2-live", "Luz Part 2 (Live)", artists = listOf("Boogarins")))
    }

    @Test fun explicitVersionAndUploadLengthDoNotSplitTheSameRecording() {
        merges(track("one", "Horizonte (Ao Vivo)", seconds = 240), track("two", "HORIZONTE - AO VIVO", seconds = 400))
        merges(track("three", "MARAVILHADO - NÍVEA SOARES | AO VIVO", artist = "Nívea Soares", album = "Ao Vivo", seconds = 455),
            track("four", "Maravilhado (Ao Vivo)", artist = "Nívea Soares", album = "Ao Vivo", seconds = 458))
        differs(track("five", "Horizonte", seconds = 240), track("six", "Horizonte (Live)", seconds = 240))
    }

    @Test fun missingArtistFallsBackToIdAndMissingDurationIsNotAnIdentity() {
        val noArtistA = track("a", "Horizonte", artist = "", artists = emptyList())
        val noArtistB = track("b", "Horizonte", artist = "", artists = emptyList())
        assertEquals(noArtistA.id, DiversityEngine.canonicalTrackKey(noArtistA))
        differs(noArtistA, noArtistB)
        val unknownOne = track("u1", "Horizonte (Live)", artists = listOf("Boogarins"), seconds = 0)
        val unknownTwo = track("u2", "Horizonte (Live)", artists = listOf("Boogarins"), seconds = 0)
        merges(unknownOne, unknownTwo)
        val identity = RecordingIdentitySet()
        assertTrue(identity.add(track("b1", "Horizonte (Live)", seconds = 200)))
        assertTrue(identity.add(track("b2", "Horizonte (Acústico)", seconds = 200)))
        assertTrue(identity.add(track("b3", "Outra", seconds = 200)))
        // Equal ID cannot be inserted twice; equal recording key is a duplicate even with another duration.
        assertTrue(!identity.add(track("b1", "Horizonte (Live)", seconds = 200)))
        assertTrue(!identity.add(track("b4", "Horizonte (Ao Vivo)", seconds = 400)))
    }
}
