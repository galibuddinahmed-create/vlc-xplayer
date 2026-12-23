package com.vlcxplayer.app.data.media

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** The original address is for playback only. In UI, use the origin-only [label]. */
class StreamAddress private constructor(val url: String, val label: String) {
    override fun toString(): String = label

    companion object {
        private val supportedSchemes = setOf("http", "https", "rtsp", "rtsps", "rtmp", "rtmps", "udp", "rtp")
        private val hostLabelRegex = Regex("""^[A-Za-z0-9_](?:[A-Za-z0-9_-]*[A-Za-z0-9_])?$""")
        private val ipv6ZoneRegex = Regex("""^25[A-Za-z0-9._~-]+$""")

        fun parse(input: String): StreamAddress? {
            val clean = input.trim()
            if (clean.isEmpty() || clean.any { it.isISOControl() }) return null
            val schemeSep = clean.indexOf("://")
            if (schemeSep <= 0) return null
            val scheme = clean.substring(0, schemeSep).lowercase(Locale.ROOT)
            if (scheme !in supportedSchemes) return null

            val afterScheme = clean.substring(schemeSep + 3)
            val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
            val authority = if (authorityEnd >= 0) afterScheme.substring(0, authorityEnd) else afterScheme
            val rest = if (authorityEnd >= 0) afterScheme.substring(authorityEnd) else ""
            if (authority.isEmpty() || authority.any { it.isWhitespace() }) return null

            val (host, port) = parseAuthority(authority) ?: return null

            // Validate path/query/fragment syntax while allowing unencoded spaces in playable URLs.
            val sanitizedRest = rest.replace(" ", "%20")
            try {
                URI("http://placeholder$sanitizedRest")
            } catch (_: URISyntaxException) {
                return null
            }

            // Signing credentials may live in *any* path component, user info, query or fragment.
            val origin = "$scheme://${host.lowercase(Locale.ROOT)}" + if (port != -1) ":$port" else ""
            return StreamAddress(clean, origin)
        }

        private fun parseAuthority(authority: String): Pair<String, Int>? {
            val hostPort = authority.substringAfterLast('@')
            if (hostPort.isEmpty()) return null
            return if (hostPort.startsWith('[')) {
                val closeBracket = hostPort.indexOf(']')
                if (closeBracket <= 1) return null
                val inner = hostPort.substring(1, closeBracket)
                val zoneIdx = inner.indexOf('%')
                val ipv6Address = if (zoneIdx >= 0) {
                    val zone = inner.substring(zoneIdx + 1)
                    if (!ipv6ZoneRegex.matches(zone)) return null
                    inner.substring(0, zoneIdx)
                } else {
                    inner
                }
                if (ipv6Address.isEmpty()) return null
                val validIpv6 = try {
                    URI("http://[$ipv6Address]").parseServerAuthority().host != null
                } catch (_: URISyntaxException) {
                    false
                }
                if (!validIpv6) return null
                val port = parseOptionalPort(hostPort.substring(closeBracket + 1)) ?: return null
                "[$inner]" to port
            } else {
                if (hostPort.contains('[') || hostPort.contains(']')) return null
                val firstColon = hostPort.indexOf(':')
                if (firstColon >= 0 && hostPort.indexOf(':', firstColon + 1) >= 0) return null
                val host = if (firstColon >= 0) hostPort.substring(0, firstColon) else hostPort
                val port = if (firstColon >= 0) {
                    parseOptionalPort(hostPort.substring(firstColon)) ?: return null
                } else -1
                if (!isValidHostname(host)) return null
                host to port
            }
        }

        private fun parseOptionalPort(portPart: String): Int? {
            if (portPart.isEmpty()) return -1
            if (!portPart.startsWith(':')) return null
            val digits = portPart.substring(1)
            if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
            val port = digits.toIntOrNull() ?: return null
            return if (port in 1..65535) port else null
        }

        private fun isValidHostname(host: String): Boolean {
            if (host.isEmpty()) return false
            val trimmed = host.removeSuffix(".")
            if (trimmed.isEmpty()) return false
            return trimmed.split('.').all { label -> label.isNotEmpty() && hostLabelRegex.matches(label) }
        }

        fun redactedLabel(input: String): String = parse(input)?.label ?: "Network stream"
    }
}
