package com.boxvpn.app

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Parses share links (vless/vmess/trojan/ss/hysteria2) into sing-box outbound JSON. */
object LinkParser {

    private val regex =
        Regex("""(?:vless|vmess|trojan|ss|hysteria2|hy2)://[^\s"'<>\\]+""", RegexOption.IGNORE_CASE)

    // ---------- extraction (links / subscriptions / .v2box files) ----------

    fun extractLinks(text: String): List<String> {
        val out = LinkedHashSet<String>()
        collect(text, out, 0)
        return out.toList()
    }

    private fun collect(text: String, out: MutableSet<String>, depth: Int) {
        val t = text.trim()
        if (depth > 3 || t.isEmpty()) return
        if (t.startsWith("{") || t.startsWith("[")) {
            try {
                walk(JSONTokener(t).nextValue(), out, depth)
                return
            } catch (_: Exception) {
            }
        }
        val found = regex.findAll(t).map { it.value.trimEnd(',', ';', ')') }.toList()
        if (found.isNotEmpty()) {
            out.addAll(found)
            return
        }
        val decoded = b64(t) ?: return
        collect(decoded, out, depth + 1)
    }

    private fun walk(v: Any?, out: MutableSet<String>, depth: Int) {
        when (v) {
            is JSONObject -> v.keys().forEach { walk(v.opt(it), out, depth) }
            is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), out, depth)
            is String -> collect(v, out, depth + 1)
        }
    }

    // ---------- helpers ----------

    fun protocol(link: String): String =
        link.substringBefore("://").lowercase().let { if (it == "hy2") "hysteria2" else it }

    fun name(link: String): String = try {
        if (link.startsWith("vmess://", true)) {
            val j = JSONObject(b64(link.substring(8).substringBefore('#'))!!)
            j.optString("ps").ifBlank { j.optString("add") }
        } else {
            Uri.decode(link.substringAfter('#', "")).ifBlank {
                Uri.parse(link).host ?: link.take(24)
            }
        }
    } catch (_: Exception) {
        link.take(24)
    }

    private fun b64(s: String): String? = try {
        var x = s.trim().replace('-', '+').replace('_', '/')
        while (x.length % 4 != 0) x += "="
        String(Base64.decode(x, Base64.NO_WRAP), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    // ---------- outbound builders ----------

    fun toOutbound(link: String): JSONObject = when (protocol(link)) {
        "vmess" -> vmess(link)
        "vless" -> vless(link)
        "trojan" -> trojan(link)
        "ss" -> shadowsocks(link)
        "hysteria2" -> hysteria2(link)
        else -> throw IllegalArgumentException("Unsupported link")
    }

    private fun tls(
        security: String?, sni: String?, fp: String?, alpn: String?,
        insecure: Boolean, pbk: String?, sid: String?, fallbackHost: String
    ): JSONObject? {
        if (security != "tls" && security != "reality") return null
        val t = JSONObject()
            .put("enabled", true)
            .put("server_name", if (sni.isNullOrBlank()) fallbackHost else sni)
            .put("insecure", insecure)
        if (!alpn.isNullOrBlank()) {
            t.put("alpn", JSONArray(alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }))
        }
        val fpv = if (fp.isNullOrBlank()) (if (security == "reality") "chrome" else null) else fp
        if (fpv != null) t.put("utls", JSONObject().put("enabled", true).put("fingerprint", fpv))
        if (security == "reality") {
            t.put(
                "reality",
                JSONObject().put("enabled", true).put("public_key", pbk ?: "").put("short_id", sid ?: "")
            )
        }
        return t
    }

    private fun transport(net: String?, host: String?, path: String?, service: String?): JSONObject? {
        return when (net) {
            "ws" -> {
                var p = if (path.isNullOrBlank()) "/" else path
                val o = JSONObject().put("type", "ws")
                val ed = Regex("""[?&]ed=(\d+)""").find(p)
                if (ed != null) {
                    o.put("max_early_data", ed.groupValues[1].toInt())
                    o.put("early_data_header_name", "Sec-WebSocket-Protocol")
                    p = p.replace(ed.value, "").trimEnd('?', '&')
                }
                o.put("path", p)
                if (!host.isNullOrBlank()) o.put("headers", JSONObject().put("Host", host))
                o
            }
            "grpc" -> JSONObject().put("type", "grpc").put("service_name", service ?: "")
            "h2", "http" -> JSONObject().put("type", "http")
                .put("host", JSONArray(if (host.isNullOrBlank()) emptyList() else host.split(",")))
                .put("path", if (path.isNullOrBlank()) "/" else path)
            "httpupgrade" -> JSONObject().put("type", "httpupgrade")
                .put("host", host ?: "").put("path", if (path.isNullOrBlank()) "/" else path)
            else -> null
        }
    }

    private fun vmess(link: String): JSONObject {
        val j = JSONObject(b64(link.substring(8).substringBefore('#'))!!)
        val server = j.getString("add")
        val net = j.optString("net", "tcp")
        val host = j.optString("host")
        val o = JSONObject()
            .put("type", "vmess").put("tag", "proxy")
            .put("server", server)
            .put("server_port", j.get("port").toString().toInt())
            .put("uuid", j.getString("id"))
            .put("security", j.optString("scy").ifBlank { "auto" })
            .put("alter_id", j.opt("aid")?.toString()?.toIntOrNull() ?: 0)
            .put("packet_encoding", "xudp")
        tls(
            if (j.optString("tls") == "tls") "tls" else null,
            j.optString("sni").ifBlank { host }, j.optString("fp"), j.optString("alpn"),
            j.optString("allowInsecure") == "1", null, null, server
        )?.let { o.put("tls", it) }
        transport(net, host, j.optString("path"), j.optString("path"))?.let { o.put("transport", it) }
        return o
    }

    private fun vless(link: String): JSONObject {
        val u = Uri.parse(link)
        val server = u.host ?: throw IllegalArgumentException("No host")
        val q = { k: String -> u.getQueryParameter(k) }
        val o = JSONObject()
            .put("type", "vless").put("tag", "proxy")
            .put("server", server)
            .put("server_port", if (u.port > 0) u.port else 443)
            .put("uuid", u.userInfo ?: "")
            .put("packet_encoding", "xudp")
        q("flow")?.takeIf { it.isNotBlank() }?.let { o.put("flow", it) }
        tls(
            q("security"), q("sni"), q("fp"), q("alpn"),
            q("allowInsecure") == "1" || q("insecure") == "1", q("pbk"), q("sid"), server
        )?.let { o.put("tls", it) }
        transport(q("type") ?: "tcp", q("host"), q("path"), q("serviceName"))
            ?.let { o.put("transport", it) }
        return o
    }

    private fun trojan(link: String): JSONObject {
        val u = Uri.parse(link)
        val server = u.host ?: throw IllegalArgumentException("No host")
        val q = { k: String -> u.getQueryParameter(k) }
        val o = JSONObject()
            .put("type", "trojan").put("tag", "proxy")
            .put("server", server)
            .put("server_port", if (u.port > 0) u.port else 443)
            .put("password", Uri.decode(u.userInfo ?: ""))
        tls(
            q("security") ?: "tls", q("sni") ?: q("peer"), q("fp"), q("alpn"),
            q("allowInsecure") == "1" || q("insecure") == "1", q("pbk"), q("sid"), server
        )?.let { o.put("tls", it) }
        transport(q("type") ?: "tcp", q("host"), q("path"), q("serviceName"))
            ?.let { o.put("transport", it) }
        return o
    }

    private fun shadowsocks(link: String): JSONObject {
        var body = link.substring(5).substringBefore('#').substringBefore('?')
        val userInfo: String
        val hostPort: String
        if (body.contains('@')) {
            val ui = body.substringBeforeLast('@')
            userInfo = if (ui.contains(':')) Uri.decode(ui) else (b64(ui) ?: ui)
            hostPort = body.substringAfterLast('@')
        } else {
            body = b64(body) ?: throw IllegalArgumentException("Bad ss link")
            userInfo = body.substringBeforeLast('@')
            hostPort = body.substringAfterLast('@')
        }
        val server = hostPort.substringBeforeLast(':').trim('[', ']')
        val port = hostPort.substringAfterLast(':').trim('/').toInt()
        return JSONObject()
            .put("type", "shadowsocks").put("tag", "proxy")
            .put("server", server).put("server_port", port)
            .put("method", userInfo.substringBefore(':'))
            .put("password", userInfo.substringAfter(':'))
    }

    private fun hysteria2(link: String): JSONObject {
        val u = Uri.parse(link)
        val server = u.host ?: throw IllegalArgumentException("No host")
        val q = { k: String -> u.getQueryParameter(k) }
        val o = JSONObject()
            .put("type", "hysteria2").put("tag", "proxy")
            .put("server", server)
            .put("server_port", if (u.port > 0) u.port else 443)
            .put("password", Uri.decode(u.userInfo ?: ""))
        val t = JSONObject().put("enabled", true)
            .put("server_name", q("sni") ?: server)
            .put("insecure", q("insecure") == "1")
        q("alpn")?.takeIf { it.isNotBlank() }?.let { t.put("alpn", JSONArray(it.split(","))) }
        o.put("tls", t)
        q("obfs")?.takeIf { it.isNotBlank() }?.let {
            o.put("obfs", JSONObject().put("type", it).put("password", q("obfs-password") ?: ""))
        }
        return o
    }
}
