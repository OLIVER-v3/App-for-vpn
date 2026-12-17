package com.boxvpn.app

import org.json.JSONArray
import org.json.JSONObject

/** Builds the full sing-box config around a single proxy outbound. */
object ConfigBuilder {

    fun build(proxy: JSONObject, hotspot: Boolean, hotspotPort: Int): String {
        val root = JSONObject()

        root.put("log", JSONObject().put("level", "warn").put("timestamp", true))

        root.put(
            "dns", JSONObject()
                .put(
                    "servers", JSONArray()
                        .put(
                            JSONObject().put("tag", "remote")
                                .put("address", "https://1.1.1.1/dns-query")
                                .put("detour", "proxy")
                        )
                        .put(JSONObject().put("tag", "local").put("address", "8.8.8.8"))
                )
                .put("rules", JSONArray().put(JSONObject().put("outbound", "any").put("server", "local")))
                .put("final", "remote")
                .put("strategy", "prefer_ipv4")
        )

        val inbounds = JSONArray()
        inbounds.put(
            JSONObject()
                .put("type", "tun").put("tag", "tun-in")
                .put("address", JSONArray().put("172.19.0.1/30"))
                .put("mtu", 1400)
                .put("auto_route", true)
                .put("stack", "mixed")
                .put("sniff", true)
        )
        if (hotspot) {
            // Hotspot sharing: HTTP + SOCKS5 proxy reachable by devices on the phone's hotspot/Wi-Fi.
            inbounds.put(
                JSONObject()
                    .put("type", "mixed").put("tag", "hotspot-in")
                    .put("listen", "0.0.0.0").put("listen_port", hotspotPort)
                    .put("sniff", true)
            )
        }
        root.put("inbounds", inbounds)

        root.put(
            "outbounds", JSONArray()
                .put(proxy)
                .put(JSONObject().put("type", "direct").put("tag", "direct"))
                .put(JSONObject().put("type", "block").put("tag", "block"))
                .put(JSONObject().put("type", "dns").put("tag", "dns-out"))
        )

        root.put(
            "route", JSONObject()
                .put("auto_detect_interface", true)
                .put("final", "proxy")
                .put(
                    "rules", JSONArray()
                        .put(JSONObject().put("protocol", "dns").put("outbound", "dns-out"))
                        .put(JSONObject().put("ip_is_private", true).put("outbound", "direct"))
                )
        )
        return root.toString()
    }
}
