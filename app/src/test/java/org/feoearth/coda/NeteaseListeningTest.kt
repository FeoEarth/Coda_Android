package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class NeteaseListeningTest {
    @Test
    fun onlineHistorySortsNumericAndStringTimestampsAndKeepsRepeatPlays() {
        val content = JSONObject("""{"data":{"list":[
            {"data":{"id":7,"name":"Song"},"playTime":"1700000000"},
            {"data":{"id":8,"name":"Other"},"playTime":1700000000100},
            {"data":{"id":7,"name":"Song"},"playTime":1700000001200},
            {"data":{"name":"Missing id"},"playTime":1700000002000}
        ]}}""")
        val rows = NeteaseListening.recent(content)
        assertEquals(listOf("7", "8", "7"), rows.map { it.track.id })
        assertEquals(listOf(1700000001200L, 1700000000100L, 1700000000000L), rows.map { it.playedAtMillis })
    }

    @Test
    fun eachRankingPeriodUsesItsOwnOrderAndCounts() {
        val content = JSONObject("""{
          "weekData":[{"song":{"id":3},"playCount":12},{"song":{"id":1},"playCount":"7"},{"song":{"id":3},"playCount":5}],
          "allData":[{"song":{"id":1},"playCount":99},{"song":{"id":3},"playCount":75}]
        }""")
        val week = NeteaseListening.rank(content, week = true)
        val lifetime = NeteaseListening.rank(content, week = false)
        assertEquals(listOf("3", "1"), week.map { it.track.id })
        assertEquals(listOf(12, 7), week.map(ListeningEntry::count))
        assertEquals(listOf("1", "3"), lifetime.map { it.track.id })
        assertEquals(listOf(99, 75), lifetime.map(ListeningEntry::count))
    }
}
