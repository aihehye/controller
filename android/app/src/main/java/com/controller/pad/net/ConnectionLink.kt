package com.controller.pad.net

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

internal data class ConnectionLink(
    val candidates: List<String>,
    val port: Int,
    val name: String?,
) {
    companion object {
        private val ipv4 = Regex("""(?:[0-9]{1,3}\.){3}[0-9]{1,3}""")

        fun parse(raw: String): ConnectionLink? {
            val uri = try {
                URI(raw)
            } catch (_: URISyntaxException) {
                return null
            }
            if (uri.scheme != "controller" || uri.rawAuthority != "connect") return null

            val query = uri.rawQuery ?: return null
            val parameters = query.split('&').associate { entry ->
                entry.substringBefore('=') to decodeQueryValue(entry.substringAfter('=', ""))
            }
            val candidates = parameters["h"].orEmpty().split(',')
                .map(String::trim)
                .filter { ip ->
                    ipv4.matches(ip) && ip.split('.').all { octet ->
                        octet.toInt() <= 255 && (octet.length == 1 || octet[0] != '0')
                    }
                }
                .distinct()
                .sortedByDescending { it.startsWith("192.168.137.") || it.startsWith("192.168.42.") }
            if (candidates.isEmpty()) return null

            val port = parameters["p"]?.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: Protocol.INPUT_PORT
            return ConnectionLink(candidates, port, parameters["n"]?.trim()?.takeIf(String::isNotEmpty))
        }

        // QR producers can use either percent escapes or form-style + for spaces.
        private fun decodeQueryValue(value: String): String =
            URLDecoder.decode(value, Charsets.UTF_8.name())
    }
}
