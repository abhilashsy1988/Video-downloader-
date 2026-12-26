package com.videovault.app

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

data class Video(val url: String, val name: String, val size: Long, val mime: String)

object Links {
    private val types = mapOf("mp4" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska", "mov" to "video/quicktime")

    fun isPublic(a: InetAddress): Boolean {
        val uniqueLocal = a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc
        return !(a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress ||
            a.isSiteLocalAddress || a.isMulticastAddress || uniqueLocal)
    }

    fun check(link: String): URI {
        val uri = URI(link.trim().replace(" ", "%20"))
        require(uri.scheme.equals("https", true) && uri.host != null) { "Use a full https:// link" }
        require(InetAddress.getAllByName(uri.host).all(::isPublic)) { "Private network addresses are blocked" }
        return uri
    }

    fun safeName(raw: String, ext: String): String {
        val base = raw.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9 _-]"), "_").take(60)
        return base.ifBlank { "video" } + "." + ext
    }

    /** Follows redirects one at a time, checking each, then confirms the link is a video. */
    fun analyze(link: String): Video {
        var uri = check(link)
        repeat(6) {
            val c = URL(uri.toASCIIString()).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.requestMethod = "HEAD"
                c.connectTimeout = 15000
                c.readTimeout = 15000
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: error("Broken redirect")
                    uri = check(uri.resolve(next).toString())
                } else {
                    require(code == 200) { "The server answered with error $code" }
                    val mime = c.contentType.orEmpty().substringBefore(';').trim().lowercase()
                    val last = uri.path.orEmpty().substringAfterLast('/')
                    val fromPath = last.substringAfterLast('.', "").lowercase()
                    val ext = types.entries.firstOrNull { it.value == mime }?.key
                        ?: fromPath.takeIf { mime == "application/octet-stream" && it in types }
                        ?: error("This is not a direct video file link")
                    return Video(uri.toASCIIString(), safeName(last, ext), c.contentLengthLong, types.getValue(ext))
                }
            } finally { c.disconnect() }
        }
        error("Too many redirects")
    }
}
