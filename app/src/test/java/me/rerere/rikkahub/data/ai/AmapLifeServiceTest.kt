package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class AmapLifeServiceTest {
    @Test fun coordinatesAreValidatedWithoutDeviceLocation() {
        assertEquals("116.000000,39.000000", AmapLifeService.coordinates(116.0, 39.0))
        assertThrows(IllegalArgumentException::class.java) { AmapLifeService.coordinates(Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { AmapLifeService.coordinates(181.0, 0.0) }
    }
    @Test fun parseVerifiedPoiAndAllowEmptyAddressArray() {
        val data = Json.parseToJsonElement("""{"pois":[{"id":"synthetic-poi","name":"测试地点","address":[],"location":"116,39"}]}""").jsonObject
        val place = AmapLifeService.places(data).single()
        assertEquals("synthetic-poi", place.id)
        assertEquals(116.0, place.longitude, 0.00001)
        assertEquals("", place.address)
        assertTrue(AmapLifeService.places(Json.parseToJsonElement("""{"pois":[]}""").jsonObject).isEmpty())
    }
}
