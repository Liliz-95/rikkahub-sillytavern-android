package me.rerere.search

import org.junit.Assert.*
import org.junit.Test

class BackgroundTavilyTest {
    @Test fun perResultImageKeepsItsExactPageAndUnassociatedImagesAreNotInvented() {
        val result=BackgroundTavily.parse("""{"images":["https://example.com/unassociated.png"],"results":[{"title":"Museum","url":"https://museum.example.org/page","content":"Untrusted external material","images":[{"url":"https://photos.example.org/real.jpg"}]}],"usage":{"credits":1},"request_id":"r-1"}""",true)
        assertEquals(1,result.images.size)
        assertEquals("https://museum.example.org/page",result.images.single().originalPage)
        assertEquals("r-1",result.requestId)
        assertEquals(1,result.credits)
        assertTrue(BackgroundTavily.parse("""{"images":["https://example.com/orphan.png"],"results":[]}""",true).images.isEmpty())
    }
    @Test fun privateSourcesAndCredentialUrlsAreNotReturnedToTheApp() {
        val result=BackgroundTavily.parse("""{"results":[{"url":"https://127.0.0.1/private","images":[{"url":"https://example.com/a.jpg"}]},{"url":"https://a.example.org","images":[{"url":"https://localhost/private.png"}]}]}""",true)
        assertTrue(result.images.isEmpty())
        assertEquals(1,result.sources.size)
        assertFalse(BackgroundPublicNetwork.url("https://secret:password@example.org/a"))
        assertThrows(IllegalArgumentException::class.java) { BackgroundPublicNetwork.dns.lookup("localhost") }
    }
}
