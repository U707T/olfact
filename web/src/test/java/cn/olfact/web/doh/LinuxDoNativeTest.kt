package cn.olfact.web.doh

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LinuxDoNativeTest {
    @Test
    fun `native proxy config enables ECH race and browser fingerprint only for linux flow`() {
        val cfg = DohConfig(
            enableIpv6 = true,
            linuxAcceleration = true,
            linuxRouteSeedJson = "{\"generated\":1,\"routes\":[]}"
        )
        val json = JSONObject(buildLinuxDoNativeConfig(
            cfg = cfg,
            upstreamUrl = DohUpstream.ALI.url,
            upstreamBootstrap = DohUpstream.ALI.bootstrap,
            fingerprintCachePath = "/tmp/fingerprint.json",
            webViewUserAgent = "Mozilla/5.0 Chrome/149.0.0.0 Mobile Safari/537.36"
        ))
        assertTrue(json.getBoolean("enable_doh"))
        assertTrue(json.getBoolean("gateway_mode"))
        assertEquals("local_atlas", json.getString("select_mode"))
        assertEquals("https://atlas.1molchuan.top/v1/routes", json.getString("atlas_routes_url"))
        assertEquals(cfg.linuxRouteUrl, json.getString("doh_routes_url"))
        assertTrue(json.getBoolean("browser_tls"))
        assertTrue(json.getBoolean("mitm_connect"))
        assertTrue(json.getBoolean("h2_mitm"))
        // MITM 范围只给 linux.do 主域，避免把其它站点也终结在本地。
        assertEquals(1, json.getJSONArray("mitm_hosts").length())
        assertEquals("linux.do", json.getJSONArray("mitm_hosts").getString(0))
        assertEquals(0, json.getJSONArray("extra_covered_hosts").length())
        assertEquals("linux.do", json.getJSONArray("preconnect_hosts").getString(0))
        assertEquals("https://doh.pub/dns-query", json.getJSONArray("public_doh").getJSONObject(0).getString("url"))
        assertEquals("https://dns.alidns.com/dns-query", json.getJSONArray("public_doh").getJSONObject(1).getString("url"))
        assertEquals("1.12.12.12", json.getJSONArray("public_doh").getJSONObject(0)
            .getJSONArray("bootstrap_ips").getString(0))
        assertTrue(json.getBoolean("ipv6_auto"))
        assertFalse(json.getBoolean("share_measurements"))
        assertEquals("/tmp/fingerprint.json", json.getString("fingerprint_cache_path"))
        assertEquals("Mozilla/5.0 Chrome/149.0.0.0 Mobile Safari/537.36", json.getString("webview_user_agent"))
        assertEquals("{\"generated\":1,\"routes\":[]}", json.getString("doh_route_table_json"))
    }

    @Test
    fun `native config can force IPv4 when olfact IPv6 option is off`() {
        val json = JSONObject(buildLinuxDoNativeConfig(
            DohConfig(enableIpv6 = false),
            DohUpstream.TENCENT.url,
            DohUpstream.TENCENT.bootstrap,
            null,
            null
        ))
        assertFalse(json.getBoolean("ipv6_auto"))
        assertFalse(json.has("fingerprint_cache_path"))
        assertFalse(json.has("webview_user_agent"))
    }

    @Test
    fun `native config receives warm winner network signature and verified seed caches`() {
        val seeds = LinuxDoNativeSeeds(
            routeTableJson = "{\"routes\":[]}",
            nodeListJson = "{\"kid\":\"k\",\"payload\":\"p\",\"sig\":\"s\"}",
            selectStateJson = "{\"v\":1,\"network_sig\":\"wifi\"}"
        )
        val json = JSONObject(buildLinuxDoNativeConfig(
            DohConfig(linuxRouteSeedJson = "{\"old\":true}"),
            DohUpstream.ALI.url,
            DohUpstream.ALI.bootstrap,
            null,
            null,
            seeds = seeds,
            networkSignature = "wifi"
        ))
        assertEquals("wifi", json.getString("network_sig"))
        assertEquals("{\"routes\":[]}", json.getString("doh_route_table_json"))
        assertEquals(seeds.nodeListJson, json.getString("doh_node_list_json"))
        assertEquals(seeds.selectStateJson, json.getString("select_state_json"))
    }

    @Test
    fun `state store atomically roundtrips native updates and tolerates corrupt cache`() {
        val dir = File("web/build/linuxdo-state-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "state.json")
            val store = LinuxDoStateStore(file)
            assertEquals(LinuxDoNativeSeeds(), store.load())
            val route = "{\"serial\":7,\"routes\":[]}"
            val state = "{\"v\":1,\"winner\":{\"ip\":\"104.25.1.2\"}}"
            assertTrue(store.applyUpdate(
                "{\"ok\":true,\"route_table\":${JSONObject.quote(route)},\"nodes\":\"payload\"," +
                    "\"nodes_envelope\":{\"kid\":\"k\",\"payload\":\"p\",\"sig\":\"s\"}," +
                    "\"select_state\":${JSONObject.quote(state)}}"
            ))
            val loaded = store.load()
            assertEquals(route, loaded.routeTableJson)
            // JSONObject 序列化不保证字段顺序，比较语义而不是原始字节顺序。
            assertEquals("k", JSONObject(loaded.nodeListJson).getString("kid"))
            assertEquals("p", JSONObject(loaded.nodeListJson).getString("payload"))
            assertEquals("s", JSONObject(loaded.nodeListJson).getString("sig"))
            assertEquals(state, loaded.selectStateJson)
            // null 字段不抹掉已有缓存，无变化不重写。
            assertFalse(store.applyUpdate("{\"ok\":true,\"route_table\":null,\"select_state\":null}"))
            assertEquals(loaded, store.load())
            assertTrue(store.applyUpdate("{\"ok\":true,\"select_state\":\"{\\\"v\\\":1,\\\"last_race_at\\\":9}\"}"))
            assertEquals("{\"v\":1,\"last_race_at\":9}", store.load().selectStateJson)
            assertEquals(route, store.load().routeTableJson)

            file.writeText("not json")
            assertEquals(LinuxDoNativeSeeds(), store.load())
            assertTrue(store.applyUpdate("{\"ok\":true,\"route_table\":\"r\"}"))
            assertEquals("r", store.load().routeTableJson)
            assertFalse(store.applyUpdate("not json"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `native status exposes verified winner ECH key and WebView fingerprint`() {
        val select = """
            {"ok":true,"mode":"local_atlas","phase":"ready",
             "winner":{"ip":"104.21.0.5","latency_ms":87,"verified_at":1000,
                       "source":"atlas","ech_source":"table"},
             "last_error":null,"fail_streak":0,"keys":1,"busy":false}
        """.trimIndent()
        val stats = """
            {"ok":true,"stats":{"ech_accepted":4,"ech_rejected":1,"ech_retry_adopted":1,
                                "gw_requests":12,"connect":{"n":9,"avg_ms":80}},
             "fingerprint":{"enabled":true,"source":"sampled","preset":null,
                            "generation":2,"h2":true,"probe_pending":0}}
        """.trimIndent()
        val status = parseLinuxDoNativeStatus(select, stats)
        assertTrue(status.enabled)
        assertTrue(status.ready)
        assertEquals("104.21.0.5", status.winnerIp)
        assertEquals(87, status.latencyMs)
        assertEquals("table", status.echSource)
        assertEquals("sampled", status.fingerprintSource)
        assertTrue(status.h2Fingerprint)
        assertEquals(4, status.echAccepted.toInt())
        assertEquals(12, status.upstreamRequests.toInt())
        assertFalse(status.busy)
    }

    @Test
    fun `native status surfaces failure and linux delegation stays inside linux do`() {
        val failed = parseLinuxDoNativeStatus("{\"ok\":false,\"error\":\"no selector\"}")
        assertEquals("failed", failed.phase)
        assertEquals("no selector", failed.lastError)
        assertFalse(failed.ready)
        assertTrue(LinuxDoNativeHosts.shouldDelegate("linux.do"))
        assertTrue(LinuxDoNativeHosts.shouldDelegate("CDN.Linux.Do."))
        assertFalse(LinuxDoNativeHosts.shouldDelegate("ldstatic.com"))
        assertFalse(LinuxDoNativeHosts.shouldDelegate("challenges.cloudflare.com"))
        assertFalse(LinuxDoNativeHosts.shouldDelegate("example.com"))
        assertFalse(LinuxDoNativeHosts.shouldDelegate("linux.do.evil"))
    }
}
