package com.thomas.carspeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaiduMapWebApiTest {
    @Test
    fun build_signed_url_appends_sn_when_sk_present() {
        val urlWithoutSk = BaiduMapWebApi.buildSignedUrl(
            path = "/place/v2/suggestion",
            params = listOf("query" to "杭州东站", "region" to "全国"),
            ak = "test_ak",
            sk = ""
        )
        assertTrue(urlWithoutSk.contains("ak=test_ak"))
        assertTrue(!urlWithoutSk.contains("sn="))

        val urlWithSk = BaiduMapWebApi.buildSignedUrl(
            path = "/place/v2/suggestion",
            params = listOf("query" to "杭州东站", "region" to "全国"),
            ak = "test_ak",
            sk = "test_sk"
        )
        assertTrue(urlWithSk.contains("ak=test_ak"))
        assertTrue(urlWithSk.contains("sn="))
    }

    @Test
    fun parse_suggestions_extracts_places_in_gcj02() {
        val raw = """
            {
              "status": 0,
              "message": "ok",
              "result": [
                {
                  "name": "杭州东站",
                  "province": "浙江省",
                  "city": "杭州市",
                  "district": "上城区",
                  "address": "天城路1号",
                  "uid": "uid-1",
                  "location": { "lat": 30.2909, "lng": 120.2127 }
                },
                {
                  "name": "无效点位"
                }
              ]
            }
        """.trimIndent()
        val list = BaiduMapWebApi.parseSuggestionsJson(raw)
        assertEquals(1, list.size)
        assertEquals("杭州东站", list[0].name)
        assertEquals("浙江省 杭州市 上城区 天城路1号", list[0].detail)
        assertEquals(30.2909, list[0].latitude, 1e-6)
        assertEquals(120.2127, list[0].longitude, 1e-6)
        assertEquals("uid-1", list[0].poiId)
    }

    @Test
    fun parse_reverse_geocode_extracts_poi_and_address() {
        val raw = """
            {
              "status": 0,
              "result": {
                "formatted_address": "浙江省杭州市西湖区文一西路",
                "pois": [{ "name": "西溪园区" }]
              }
            }
        """.trimIndent()
        val place = BaiduMapWebApi.parseReverseGeocodeJson(raw)
        assertNotNull(place)
        assertEquals("西溪园区", place?.name)
        assertEquals("浙江省杭州市西湖区文一西路", place?.detail)

        assertNull(BaiduMapWebApi.parseReverseGeocodeJson("""{"status": 2}"""))
    }

    @Test
    fun parse_driving_routes_builds_polyline_and_metrics() {
        val raw = """
            {
              "status": 0,
              "result": {
                "routes": [
                  {
                    "tag": "推荐方案",
                    "distance": 12500,
                    "duration": 960,
                    "toll": 10,
                    "steps": [
                      { "path": "120.150000,30.250000;120.160000,30.260000" },
                      { "path": "120.160000,30.260000;120.175000,30.270000" }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val routes = BaiduMapWebApi.parseDrivingRoutesJson(raw)
        assertEquals(1, routes.size)
        val r = routes[0]
        assertEquals("百度·推荐方案", r.label)
        assertEquals(12500, r.distanceMeters)
        assertEquals(960, r.durationSeconds)
        assertEquals(10, r.tollYuan)
        assertEquals(3, r.points.size)
        assertEquals(30.25, r.points.first().latitude, 1e-6)
        assertEquals(120.175, r.points.last().longitude, 1e-6)
    }

    @Test
    fun build_signed_url_handles_baidu_suggestion_bias_location_params() {
        val url = BaiduMapWebApi.buildSignedUrl(
            path = "/place/v2/suggestion",
            params = listOf(
                "query" to "涂鸦",
                "region" to "全国",
                "ret_coordtype" to "gcj02ll",
                "location" to "30.250000,120.150000",
                "coord_type" to "2"
            ),
            ak = "demo_ak"
        )
        assertTrue(url.contains("coord_type=2"))
        assertTrue(url.contains("ret_coordtype=gcj02ll"))
        assertTrue(url.contains("location=30.250000%2C120.150000"))
    }
}
