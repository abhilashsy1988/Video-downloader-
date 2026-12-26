package com.videovault.app

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import androidx.compose.runtime.*
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

fun chunks(total: Long, size: Long = 4L * 1024 * 1024): List<LongRange> =
    (0 until total step size).map { it..minOf(it + size, total) - 1 }

class FastService : Service() {
    companion object {
        var status by mutableStateOf("")
        var active by mutableStateOf(false)
        @Volatile var cancelled = false

        /** Returns the file's version tag ("" if none), or null when the server can't send parts. */
        fun probe(url: String): String? {
            val c = URL(url).openConnection() as HttpURLConnection
            return try {
                c.instanceFollowRedirects = false
                c.setRequestProperty("Range", "bytes=0-0")
                if (c.responseCode == 206) c.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }.orEmpty() else null
            } finally { c.disconnect() }
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra("url")
        if (url == null || active) return START_NOT_STICKY
        val name = intent.getStringExtra("name")!!
        val total = intent.getLongExtra("size", 0)
        val tag = intent.getStringExtra("tag").orEmpty()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("fast", "Fast downloads", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "fast").setContentTitle("Downloading $name")
            .setSmallIcon(android.R.drawable.stat_sys_download).build())
        active = true
        cancelled = false
        status = "Connecting…"
        thread {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videovault:fast")
            lock.acquire(6 * 60 * 60 * 1000L)
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "fast").apply { mkdirs() }
            val part = File(dir, "$name.part")
            val cm = getSystemService(ConnectivityManager::class.java)
            val callbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
            try {
                val networks = listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR).mapNotNull { type ->
                    val found = LinkedBlockingQueue<Network>()
                    val callback = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) { found.offer(network) }
                    }
                    cm.requestNetwork(NetworkRequest.Builder().addTransportType(type)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback)
                    callbacks.add(callback)
                    found.poll(8, TimeUnit.SECONDS)
                }
                check(networks.isNotEmpty()) { "No Wi-Fi or mobile network" }
                val queue = ConcurrentLinkedQueue(chunks(total))
                val done = AtomicLong()
                RandomAccessFile(part, "rw").use { file ->
                    file.setLength(total)
                    networks.flatMap { n -> List(2) { n } }.map { network ->
                        thread {
                            var failures = 0
                            while (!cancelled && failures < 3) {
                                val range = queue.poll() ?: break
                                try {
                                    val bytes = fetch(network, url, range, tag)
                                    synchronized(file) { file.seek(range.first); file.write(bytes) }
                                    status = "Fast download ${done.addAndGet(bytes.size.toLong()) * 100 / total}% using ${networks.size} network(s)"
                                } catch (e: Exception) { queue.add(range); failures++ }
                            }
                        }
                    }.forEach { it.join() }
                }
                check(!cancelled) { "Cancelled" }
                check(done.get() == total) { "Connection lost. Please try again" }
                var target = File(dir, name)
                var i = 1
                while (target.exists()) target = File(dir, "${i++}_$name")
                check(part.renameTo(target)) { "Could not save the file" }
                status = "Saved: ${target.name}"
            } catch (e: Exception) {
                status = e.message ?: "Fast download failed"
            } finally {
                part.delete()
                callbacks.forEach { cm.unregisterNetworkCallback(it) }
                if (lock.isHeld) lock.release()
                active = false
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun fetch(network: Network, url: String, range: LongRange, tag: String): ByteArray {
        val c = network.openConnection(URL(url)) as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.setRequestProperty("Range", "bytes=${range.first}-${range.last}")
            if (tag.isNotEmpty()) c.setRequestProperty("If-Range", tag)
            check(c.responseCode == 206 && c.getHeaderField("Content-Range").orEmpty().startsWith("bytes ${range.first}-${range.last}/"))
            val bytes = ByteArray((range.last - range.first + 1).toInt())
            java.io.DataInputStream(c.inputStream).use { it.readFully(bytes) }
            return bytes
        } finally { c.disconnect() }
    }

    override fun onTimeout(startId: Int, fgsType: Int) { cancelled = true; stopSelf() }
}
