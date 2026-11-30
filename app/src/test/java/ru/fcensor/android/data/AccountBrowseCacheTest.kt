package ru.fcensor.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountBrowseCacheTest {
    @Test
    fun retainsRecentlyViewedPageAndBoundsAllBrowsePagesToTwentyEntries() {
        val cache = AccountBrowseCache<String, String>(20)
        val account = cache.capture("account:a")
        repeat(20) { cache.put(account, "page:$it", "result:$it") }
        assertEquals("result:0", cache.get(account, "page:0"))
        cache.put(account, "page:20", "result:20")

        assertNull(cache.get(account, "page:1"))
        assertEquals("result:0", cache.get(account, "page:0"))
        assertEquals(20, (0..20).mapNotNull { cache.get(account, "page:$it") }.size)
    }

    @Test
    fun ignoresOldResponsesEvenWhenUserReconnectsTheOriginalAccount() {
        val cache = AccountBrowseCache<String, String>(20)
        val firstA = cache.capture("account:a")
        cache.put(firstA, "artist:1", "old-a")
        cache.reset("account:b")
        val accountB = cache.capture("account:b")
        assertNull(cache.get(accountB, "artist:1"))
        assertFalse(cache.put(firstA, "artist:1", "stale-response"))

        cache.reset("account:a")
        val newA = cache.capture("account:a")
        assertFalse(cache.put(firstA, "artist:1", "late-response-from-first-a"))
        assertNull(cache.get(newA, "artist:1"))
        assertTrue(cache.put(newA, "artist:1", "fresh-a"))
        assertEquals("fresh-a", cache.get(newA, "artist:1"))
    }
}
