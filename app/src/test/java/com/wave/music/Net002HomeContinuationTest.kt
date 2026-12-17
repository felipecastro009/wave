package com.wave.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class Net002HomeContinuationTest {
    private fun page(vararg titles: String, continuation: String? = null) = RemoteHomeFeed(
        shelves = titles.map { RemoteHomeShelf(it, null, emptyList()) },
        continuation = continuation
    )

    @Test fun terminalEmptyPageStopsTheCycle() = runBlocking {
        var calls = 0
        val result = mergeHomeContinuations(page("inicial", continuation = "A"), 2, {
            calls++
            page(continuation = null)
        })
        assertEquals(1, calls)
        assertEquals(listOf("inicial"), result.shelves.map { it.title })
    }

    @Test fun aRepeatedCursorIsNotFetchedTwice() = runBlocking {
        var calls = 0
        val result = mergeHomeContinuations(page("inicial", continuation = "A"), 2, {
            calls++
            page("A", continuation = "A")
        })
        assertEquals(1, calls)
        assertEquals(listOf("inicial", "A"), result.shelves.map { it.title })
    }

    @Test fun twoValidPagesAreStillMerged() = runBlocking {
        var calls = 0
        val pages = mutableListOf<String>()
        val result = mergeHomeContinuations(
            initial = page("inicial", continuation = "A"),
            maxPages = 2,
            fetch = { token ->
                calls++
                when (token) {
                    "A" -> page("A", continuation = "B")
                    "B" -> page("B", continuation = "C")
                    else -> page("C", continuation = null)
                }
            },
            onMerged = { pages += it.shelves.last().title }
        )
        assertEquals(2, calls)
        assertEquals(listOf("inicial", "A", "B"), result.shelves.map { it.title })
        assertEquals(listOf("A", "B"), pages)
    }

    @Test fun missingPageStopsWithoutLosingTheFirstPage() = runBlocking {
        var calls = 0
        val result = mergeHomeContinuations(page("inicial", continuation = "A"), 2, {
            calls++
            null
        })
        assertEquals(1, calls)
        assertEquals(listOf("inicial"), result.shelves.map { it.title })
    }
}
