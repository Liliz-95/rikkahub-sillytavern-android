package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeMediaPolicyTest {
    @Test fun publicQueriesAndUrlsRejectPrivateNetworkCredentialsAndSensitiveInputs() {
        listOf("http://example.com","https://127.0.0.1/a","https://a.local/a","https://user:secret@example.com","file:///tmp/a","https://example.com:444/a").forEach { assertFalse(it,LifeMediaPolicy.publicUrl(it)) }
        assertTrue(LifeMediaPolicy.publicUrl("https://images.example.com/a.png"))
        listOf("用户地址 上海123456789","medical record","a@example.com","https://example.com","经期记录","api_key secret").forEach { assertFalse(it,LifeMediaPolicy.publicQuery(it)) }
        assertTrue(LifeMediaPolicy.publicQuery("Shanghai public art exhibition"))
    }
    @Test fun privateAndWorkEventsAreNotAutomaticPhotosAndGroupsAreLocal() {
        val event=LifeEvent("event","role","工作安排",1,2,photoCategory="PRIVATE")
        assertEquals("NONE",LifeMediaPolicy.category(event))
        assertEquals(0,LifeMediaConfiguration().probabilities["WORK"])
        val p=LifePhoto("p","role","event",0,1,"EXHIBITION",0,simulatedAt=1793491200000,tripId="trip",placeId="poi")
        assertTrue(LifeMediaPolicy.groups(p,"Asia/Shanghai").containsAll(setOf("EXHIBITION","行程:trip","地点:poi")))
    }
    @Test fun permissionsAndBudgetConfigurationAreValidatedAndCacheKeysSeparateRoutes() {
        val config=LifeMediaConfiguration()
        assertNotEquals(LifeMediaPolicy.cacheKey("museum","WEB","a",config),LifeMediaPolicy.cacheKey("museum","IMAGE","a",config))
        assertNotEquals(LifeMediaPolicy.cacheKey("museum","WEB","a",config),LifeMediaPolicy.cacheKey("museum","WEB","b",config))
        assertTrue(config.authorizedImageHosts.isEmpty() && config.amapPhotoRights.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { LifeMediaConfiguration(dailyQueries=-1) }
    }
}
