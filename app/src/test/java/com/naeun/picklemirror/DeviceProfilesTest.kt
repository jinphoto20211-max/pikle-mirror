package com.naeun.picklemirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.2.2 다중 공기계 프로필 — 직렬화·목록 조작. */
class DeviceProfilesTest {

    private val samples = listOf(
        DeviceProfile("sub1", "서브폰", "192.168.55.84:8765", "100.64.0.5:8765", "http://100.64.0.5:8080/mcp"),
        DeviceProfile("sub2", "공기계 B", "192.168.55.90:8765", "", ""),
        DeviceProfile("sub3", "탭", "", "100.64.9.9:8765", "")
    )

    @Test
    fun encodeAndDecodeRoundTrip() {
        val encoded = ProfileCodec.encode(samples)
        val decoded = ProfileCodec.decode(encoded)
        assertEquals(samples, decoded)
    }

    @Test
    fun valuesWithTabsNewlinesBackslashesAndKoreanRoundTrip() {
        val tricky = listOf(
            DeviceProfile(
                id = "sub1",
                name = "공기계\t\"1\"\n줄바꿈",
                wsHome = "192.168.0.5:8765",
                wsExt = "100.64.0.1:8765",
                mcpUrl = "http://x/mcp?q=a\\b"
            )
        )
        val decoded = ProfileCodec.decode(ProfileCodec.encode(tricky))
        assertEquals(1, decoded.size)
        assertEquals(tricky[0].name, decoded[0].name)
        assertEquals(tricky[0].mcpUrl, decoded[0].mcpUrl)
        assertEquals(tricky[0].wsHome, decoded[0].wsHome)
        assertEquals(tricky[0].wsExt, decoded[0].wsExt)
    }

    @Test
    fun decodeIsTolerantOfBlankAndMalformedLines() {
        val raw = "\n" +
            "sub1\t서브폰\t192.168.1.2:8765\t100.64.0.2:8765\t\n" +
            "broken-line-without-tabs\n" +
            "\t이름없음\t1\t2\t3\n" +
            "sub1\t중복\t9\t9\t9\n" +
            "sub2\t둘째\t\t100.64.0.9:8765\n"
        val decoded = ProfileCodec.decode(raw)
        assertEquals(2, decoded.size)
        assertEquals("sub1", decoded[0].id)
        assertEquals("서브폰", decoded[0].name)
        assertEquals("", decoded[0].mcpUrl)
        assertEquals("sub2", decoded[1].id)
        assertEquals("", decoded[1].wsHome)
    }

    @Test
    fun decodeNullOrEmptyGivesEmptyList() {
        assertTrue(ProfileCodec.decode(null).isEmpty())
        assertTrue(ProfileCodec.decode("").isEmpty())
    }

    @Test
    fun blankNameFallsBackToDefault() {
        val decoded = ProfileCodec.decode("sub1\t   \t\t\t")
        assertEquals(1, decoded.size)
        assertEquals("서브폰", decoded[0].name)
    }

    @Test
    fun pickActiveFallsBackToFirst() {
        assertEquals("sub2", DeviceProfiles.pickActive(samples, "sub2")?.id)
        assertEquals("sub1", DeviceProfiles.pickActive(samples, "missing")?.id)
        assertNull(DeviceProfiles.pickActive(emptyList(), "sub1"))
    }

    @Test
    fun upsertReplacesByIdOrAppends() {
        val list = samples.toMutableList()
        DeviceProfiles.upsert(list, samples[0].copy(name = "새 이름"))
        assertEquals(3, list.size)
        assertEquals("새 이름", list[0].name)
        DeviceProfiles.upsert(list, DeviceProfile("sub4", "넷째", "", "", ""))
        assertEquals(4, list.size)
        assertEquals("sub4", list.last().id)
    }

    @Test
    fun removeKeepsAtLeastOneProfile() {
        val list = samples.toMutableList()
        assertTrue(DeviceProfiles.remove(list, "sub2"))
        assertEquals(2, list.size)
        assertTrue(DeviceProfiles.remove(list, "sub3"))

        val last = list.toMutableList()
        assertEquals(1, last.size)
        assertFalse(DeviceProfiles.remove(last, "sub1"))
        assertEquals(1, last.size)
        // 없는 id 를 지우는 건 목록이 1개일 때도 false
        assertFalse(DeviceProfiles.remove(last, "nope"))
    }

    @Test
    fun newIdSkipsUsedIds() {
        val list = listOf(
            DeviceProfile("sub1", "a", "", ""),
            DeviceProfile("sub3", "b", "", "")
        )
        val id = DeviceProfiles.newId(list)
        assertFalse(list.any { it.id == id })
        assertEquals(2, list.size)
        assertTrue(id.startsWith("sub"))
    }
}
