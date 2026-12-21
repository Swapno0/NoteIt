package com.noteit.app

import com.noteit.app.sync.GzipCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GzipCodecTest {

    @Test
    fun compressesRepeatedStrokeJsonSignificantlyAndRoundTrips() {
        val sampleJson = buildString {
            append("""{"strokes":[""")
            repeat(80) { i ->
                if (i > 0) append(",")
                append("""{"id":"s-$i","toolType":"FOUNTAIN","colorArgb":4280166715,"strokeWidth":4.5,"points":[{"x":120.5,"y":340.2,"pressure":0.62,"timestampMs":1700000000}]}""")
            }
            append("""]}""")
        }.toByteArray(Charsets.UTF_8)

        val compressed = GzipCodec.compress(sampleJson)
        assertTrue(GzipCodec.isGzipped(compressed))
        assertTrue(
            "Expected compressed (${compressed.size}) < 40% of raw (${sampleJson.size})",
            compressed.size < sampleJson.size * 0.4
        )
        assertArrayEquals(sampleJson, GzipCodec.decompressIfGzipped(compressed))
    }

    @Test
    fun passesLegacyPlainJsonThroughUntouched() {
        val plain = """{"hello":"noteit"}""".toByteArray(Charsets.UTF_8)
        assertFalse(GzipCodec.isGzipped(plain))
        assertArrayEquals(plain, GzipCodec.decompressIfGzipped(plain))
    }
}
