package com.astream.app

import com.astream.app.stream.StreamUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamUrlsTest {
    @Test
    fun joinAddsKey() {
        assertEquals(
            "rtmp://ingest.global-contribute.live-video.net/app/live_abc",
            StreamUrls.join("rtmp://ingest.global-contribute.live-video.net/app/", "live_abc"),
        )
    }

    @Test
    fun joinDoesNotDuplicateKey() {
        val url = "rtmp://a.rtmp.youtube.com/live2/abcd"
        assertEquals(url, StreamUrls.join(url, "abcd"))
    }

    @Test
    fun acceptsRtmpAndRtmps() {
        assertTrue(StreamUrls.isRtmp("rtmps://example.com/x"))
        assertFalse(StreamUrls.isRtmp("https://example.com"))
    }
}
