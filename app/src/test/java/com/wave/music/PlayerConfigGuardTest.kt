package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player cipher config is executable input from a third party. These cases pin the grammar the
 * app accepts so a hostile file cannot widen it silently.
 */
class PlayerConfigGuardTest {
    private fun config(
        schemaVersion: String = "1",
        players: String = """
            "9c249f6f": {"sig": "Tl(48,5831,INPUT)", "nClass": "W_", "sts": 20602, "aliases": ["a6fc27c5"]},
            "4f38b487": {"sig": "Qp(25,37,INPUT)", "nClass": "W1", "sts": 20606}
        """.trimIndent()
    ) = """{"schemaVersion": $schemaVersion, "players": { $players }}"""

    @Test fun acceptsTheShapeTheUpstreamFileActuallyHas() {
        assertTrue(PlayerConfigGuard.accepts(config()))
    }

    @Test fun acceptsAConfigWithoutAliases() {
        assertTrue(
            PlayerConfigGuard.accepts(
                """{"schemaVersion":1,"players":{"5cabb421":{"sig":"Qp(25,37,INPUT)","nClass":"W1","sts":20606}}}"""
            )
        )
    }

    @Test fun rejectsAnythingThatIsNotAConfig() {
        assertFalse(PlayerConfigGuard.accepts(""))
        assertFalse(PlayerConfigGuard.accepts("   "))
        assertFalse(PlayerConfigGuard.accepts("not json at all"))
        assertFalse(PlayerConfigGuard.accepts("[]"))
        assertFalse(PlayerConfigGuard.accepts("""{"players":{}}"""))
        assertFalse(PlayerConfigGuard.accepts("""{"schemaVersion":"1","players":{}}"""))
        assertFalse(PlayerConfigGuard.accepts("""{"schemaVersion":1,"players":{}}"""))
    }

    @Test fun rejectsAnUnsupportedSchemaVersion() {
        assertFalse(PlayerConfigGuard.accepts(config(schemaVersion = "2")))
        assertFalse(PlayerConfigGuard.accepts(config(schemaVersion = "0")))
        assertFalse(PlayerConfigGuard.accepts(config(schemaVersion = "-1")))
    }

    @Test fun rejectsUnknownKeysBecauseTheShapeMustNotDrift() {
        assertFalse(
            PlayerConfigGuard.accepts("""{"schemaVersion":1,"players":{},"extra":1}""")
        )
        assertFalse(
            PlayerConfigGuard.accepts(
                """{"schemaVersion":1,"players":{"9c249f6f":{"sig":"Tl(48,5831,INPUT)","nClass":"W_","sts":20602,"inject":"x"}}}"""
            )
        )
    }

    @Test fun rejectsASignatureExpressionOutsideTheGrammar() {
        val bad = listOf(
            "Tl(48,5831,INPUT) ; alert(1)",
            "eval(1)",
            "Tl(48,5831,OUTPUT)",
            "Tl(48,5831,INPUT",
            "",
            "Tl(48,5831,INPUT){}",
            "aVeryLongFunctionName(1,2,INPUT)"
        )
        bad.forEach { sig ->
            val raw = """{"schemaVersion":1,"players":{"9c249f6f":{"sig":"$sig","nClass":"W_","sts":20602}}}"""
            assertFalse("signature accepted: $sig", PlayerConfigGuard.accepts(raw))
        }
    }

    @Test fun rejectsAnNClassNameOutsideTheGrammar() {
        listOf("W.", "W/", "W_;drop", "aVeryLongClassName", "").forEach { nClass ->
            val raw = """{"schemaVersion":1,"players":{"9c249f6f":{"sig":"Tl(48,5831,INPUT)","nClass":"$nClass","sts":20602}}}"""
            assertFalse("nClass accepted: $nClass", PlayerConfigGuard.accepts(raw))
        }
    }

    @Test fun rejectsASignatureTimestampThatIsNotAPositiveInt() {
        listOf("0", "-5", "20602.5", "\"20602\"", "true").forEach { sts ->
            val raw = """{"schemaVersion":1,"players":{"9c249f6f":{"sig":"Tl(48,5831,INPUT)","nClass":"W_","sts":$sts}}}"""
            assertFalse("sts accepted: $sts", PlayerConfigGuard.accepts(raw))
        }
    }

    @Test fun rejectsAHashThatIsNotEightLowercaseHex() {
        listOf("9C249F6F", "9c249f6", "zzzzzzzz", "9c249f6f9c249f6f").forEach { hash ->
            val raw = """{"schemaVersion":1,"players":{"$hash":{"sig":"Tl(48,5831,INPUT)","nClass":"W_","sts":20602}}}"""
            assertFalse("hash accepted: $hash", PlayerConfigGuard.accepts(raw))
        }
    }

    @Test fun rejectsAliasesThatAreNotBoundedHashes() {
        val tooMany = (1..40).joinToString(",") { "\"${"%08x".format(it)}\"" }
        val cases = listOf(
            "[\"not-a-hash\"]",
            "[1,2,3]",
            "[$tooMany]",
            "{}"
        )
        cases.forEach { aliases ->
            val raw = """{"schemaVersion":1,"players":{"9c249f6f":{"sig":"Tl(48,5831,INPUT)","nClass":"W_","sts":20602,"aliases":$aliases}}}"""
            assertFalse("aliases accepted: $aliases", PlayerConfigGuard.accepts(raw))
        }
    }

    @Test fun rejectsAPayloadLargeEnoughToBeAnAttack() {
        val huge = "x".repeat(2 * 1024 * 1024 + 1)
        assertFalse(PlayerConfigGuard.accepts("""{"schemaVersion":1,"players":{"9c249f6f":{"sig":"$huge"}}}"""))
    }

    @Test fun theShippedUrlIsPinnedToACommitRatherThanABranch() {
        val source = MainSource.read("InnerTubeXResolver.kt")
        val url = source.lines().first { it.contains("raw.githubusercontent.com") }.trim()
        // .../zemer-cipher/<ref>/library/src/main/assets/player_configs.json
        val ref = url.substringAfter("zemer-cipher/").substringBefore("/")
        assertTrue(
            "the player config must be pinned to a commit, not a branch: $ref",
            Regex("^[0-9a-f]{40}$").matches(ref)
        )
    }
}
