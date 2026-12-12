package com.vlcxplayer.app.data.media

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** The original address is for playback only. In UI, use the origin-only [label]. */
class StreamAddress private constructor(val url: String, val label: String) {
    override fun toString(): String = label

    companion object {
        private val supportedSchemes = setOf("http", "https", "rtsp", "rtsps", "rtmp", "rtmps", "udp", "rtp")

        fun parse(input: String): StreamAddress? {
            val clean = input.trim()
            if (clean.isEmpty() || clean.any { it.isISOControl() }) return null
            val uri = try {
                URI(clean).parseServerAuthority()
            } catch (_: URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme !in supportedSchemes) return null
            val host = uri.host?.takeIf(String::isNotBlank) ?: return null
            val port = uri.port
            if (port != -1 && port !in 1..65535) return null

            // Signing credentials may live in *any* path component, user info, query or fragment.
            val origin = "$scheme://${host.lowercase(Locale.ROOT)}" + if (port != -1) ":$port" else ""
            return StreamAddress(clean, origin)
        }

        fun redactedLabel(input: String): String = parse(input)?.label ?: "Network stream"
    }
}
