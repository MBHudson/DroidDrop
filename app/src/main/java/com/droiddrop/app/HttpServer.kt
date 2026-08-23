package com.droiddrop.app

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A minimal, dependency-free static file + directory-listing HTTP server.
 *
 * It serves a Storage Access Framework (SAF) document tree [rootUri] over the
 * local network. Every request is handled on a short-lived worker thread so the
 * server can answer several clients at once. It runs while [start] is active
 * (foreground use only in this MVP).
 */
class HttpServer(
    private val context: Context,
    private val rootUri: Uri
) {
    private val contentResolver: ContentResolver get() = context.contentResolver
    companion object {
        const val DEFAULT_PORT = 8080

        // Common-ish content types. Anything unknown falls back to octet-stream.
        private val MIME_TYPES = mapOf(
            "html" to "text/html; charset=utf-8",
            "htm" to "text/html; charset=utf-8",
            "css" to "text/css; charset=utf-8",
            "js" to "application/javascript; charset=utf-8",
            "json" to "application/json; charset=utf-8",
            "xml" to "text/xml; charset=utf-8",
            "txt" to "text/plain; charset=utf-8",
            "md" to "text/markdown; charset=utf-8",
            "csv" to "text/csv; charset=utf-8",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "svg" to "image/svg+xml",
            "ico" to "image/x-icon",
            "mp3" to "audio/mpeg",
            "mp4" to "video/mp4",
            "webm" to "video/webm",
            "pdf" to "application/pdf",
            "zip" to "application/zip",
            "gz" to "application/gzip",
            "tar" to "application/x-tar",
            "apk" to "application/vnd.android.package-archive",
            "bin" to "application/octet-stream"
        )
    }

    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null

    @Volatile
    private var running = false

    /** The port the server is bound to (set by [start]). */
    var port: Int = DEFAULT_PORT
        private set

    val isRunning: Boolean get() = running

    /** A resolved document plus the normalized request path used to reach it. */
    private class Entry(val doc: DocumentFile, val path: String)

    /**
     * Starts the server on [port]. Throws [IOException] if the port cannot be
     * bound (e.g. already in use). If a server is already running it is stopped
     * first and restarted on the new port.
     */
    fun start(port: Int = DEFAULT_PORT) {
        stop()
        val ss = ServerSocket(port)
        serverSocket = ss
        this.port = ss.localPort
        running = true

        val pool = Executors.newCachedThreadPool { r ->
            Thread(r, "droiddrop-http").apply { isDaemon = true }
        }
        executor = pool
        pool.execute {
            while (running) {
                try {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                } catch (e: IOException) {
                    if (running) {
                        // Transient accept failure; keep serving.
                    }
                }
            }
        }
    }

    /** Stops the server and frees the port. Safe to call when not running. */
    fun stop() {
        running = false
        try { serverSocket?.close() } catch (ignored: IOException) {}
        serverSocket = null
        executor?.shutdownNow()
        executor = null
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return

            // Only GET/HEAD for a static hosting server.
            val method = parts[0]
            if (method != "GET" && method != "HEAD") {
                send(socket, "405", "Method Not Allowed", "text/plain; charset=utf-8", byteArrayOf())
                return
            }

            val rawTarget = parts[1]
            val queryIdx = rawTarget.indexOf('?')
            val rawPath = if (queryIdx >= 0) rawTarget.substring(0, queryIdx) else rawTarget

            // Drain request headers.
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            val decodedPath = try {
                URLDecoder.decode(rawPath, "UTF-8")
            } catch (e: Exception) {
                rawPath
            }

            val entry = resolvePath(decodedPath)
            when {
                entry == null -> send(socket, "404", "Not Found", "text/plain; charset=utf-8",
                    "404 Not Found".toByteArray())
                entry.doc.isDirectory -> sendListing(socket, entry, method == "HEAD")
                else -> sendFile(socket, entry, method == "HEAD")
            }
        } catch (e: Exception) {
            try { send(socket, "500", "Internal Server Error", "text/plain; charset=utf-8",
                "500 Internal Server Error".toByteArray()) } catch (ignored: Exception) {}
        } finally {
            try { socket.close() } catch (ignored: Exception) {}
        }
    }

    /** Walks from the root document through each path segment. Rejects "..". */
    private fun resolvePath(path: String): Entry? {
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return null
        val normalized = path.trimStart('/')
        if (normalized.isBlank()) return Entry(root, "/")

        var current = root
        val builder = StringBuilder("/")
        for (segment in normalized.split('/')) {
            if (segment.isEmpty() || segment == ".") continue
            if (segment == "..") return null // prevent directory traversal
            val child = current.findFile(segment) ?: return null
            current = child
            builder.append(segment).append('/')
        }
        return Entry(current, builder.toString())
    }

    private fun sendListing(socket: Socket, entry: Entry, headOnly: Boolean) {
        val children = entry.doc.listFiles()
        val body = buildString {
            append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
            append("<title>Index of ").append(htmlEscape(entry.path)).append("</title>")
            append("<style>body{font-family:sans-serif;margin:24px}a{text-decoration:none}")
            append(".size{color:#888;padding-left:16px}</style></head><body>")
            append("<h1>Index of ").append(htmlEscape(entry.path)).append("</h1><hr><ul>")

            // Parent link unless we're at the root.
            if (entry.path != "/") {
                val parentPath = entry.path.trimEnd('/').substringBeforeLast('/', "/")
                append("<li><a href=\"").append(htmlEscape(encodePath(parentPath)))
                append("\">../</a></li>")
            }

            // Children, directories first. SAF does not sort for us.
            val dirs = children.filter { it.isDirectory }.sortedBy { it.name.orEmpty().lowercase() }
            val files = children.filter { it.isFile }.sortedBy { it.name.orEmpty().lowercase() }

            for (dir in dirs) {
                val name = dir.name ?: "?"
                val link = joinPath(entry.path, name)
                append("<li><a href=\"").append(htmlEscape(encodePath(link))).append("\">")
                append(htmlEscape(name)).append("/</a></li>")
            }
            for (file in files) {
                val name = file.name ?: "?"
                val link = joinPath(entry.path, name)
                val size = file.length()
                append("<li><a href=\"").append(htmlEscape(encodePath(link))).append("\">")
                append(htmlEscape(name)).append("</a>")
                append("<span class=\"size\">").append(humanSize(size)).append("</span></li>")
            }

            append("</ul><hr><p><i>Served by DroidDrop</i></p></body></html>")
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        send(socket, "200", "OK", "text/html; charset=utf-8", if (headOnly) byteArrayOf() else bytes)
    }

    private fun sendFile(socket: Socket, entry: Entry, headOnly: Boolean) {
        val doc = entry.doc
        val name = doc.name.orEmpty()
        val mime = mimeFor(name)
        val size = doc.length()
        try {
            contentResolver.openInputStream(doc.uri)?.use { input ->
                if (headOnly) {
                    sendHeaders(socket, "200", "OK", mime, size)
                } else {
                    sendStream(socket, "200", "OK", mime, size, input)
                }
            } ?: send(socket, "404", "Not Found", "text/plain; charset=utf-8",
                "404 Not Found".toByteArray())
        } catch (e: Exception) {
            send(socket, "500", "Internal Server Error", "text/plain; charset=utf-8",
                "500 Internal Server Error".toByteArray())
        }
    }

    private fun send(socket: Socket, code: String, reason: String, mime: String, body: ByteArray) {
        sendHeaders(socket, code, reason, mime, body.size.toLong())
        socket.getOutputStream().write(body)
        socket.getOutputStream().flush()
    }

    private fun sendHeaders(socket: Socket, code: String, reason: String, mime: String, contentLength: Long) {
        val out = socket.getOutputStream()
        val head = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(mime).append("\r\n")
            if (contentLength >= 0) append("Content-Length: ").append(contentLength).append("\r\n")
            append("Connection: close\r\n")
            append("Server: DroidDrop/0.1\r\n")
            append("\r\n")
        }
        out.write(head.toByteArray(Charsets.ISO_8859_1))
    }

    private fun sendStream(socket: Socket, code: String, reason: String, mime: String,
                           contentLength: Long, input: java.io.InputStream) {
        sendHeaders(socket, code, reason, mime, contentLength)
        val out = socket.getOutputStream()
        val buffer = ByteArray(64 * 1024)
        var read = input.read(buffer)
        while (read >= 0) {
            if (read > 0) out.write(buffer, 0, read)
            read = input.read(buffer)
        }
        out.flush()
    }

    private fun joinPath(parent: String, child: String): String {
        val base = if (parent.endsWith("/")) parent else "$parent/"
        return base + child
    }

    private fun encodePath(path: String): String {
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        return "/" + segments.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    }

    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MIME_TYPES[ext] ?: "application/octet-stream"
    }

    private fun humanSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format("%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format("%.1f GB", bytes / (1024.0 * 1024 * 1024))
    }

    private fun htmlEscape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(c)
            }
        }
    }

}
