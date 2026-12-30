package observatorio

import com.sun.net.httpserver.HttpExchange
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Serves the built browser client from [directory], and nothing outside it. GET and HEAD only. */
class StaticFiles(private val directory: Path) {
    fun serve(exchange: HttpExchange) {
        if (exchange.requestMethod != "GET" && exchange.requestMethod != "HEAD") {
            exchange.responseHeaders.set("Allow", "GET, HEAD")
            return exchange.text(405, "Method not allowed")
        }
        // Resolved on each request, so a client built after the server started is served.
        val root = real(directory)
        val index = root?.let { inside(it, it.resolve("index.html")) }
        if (root == null || index == null) return exchange.text(503, "The browser client is not built: no index.html in the web directory. Run: npm run build, in web/")

        val path = exchange.requestURI.path.orEmpty()
        val names = path.split('/').filter { it.isNotEmpty() }
        // No "..", no hidden files, nothing that another platform could read as a separator.
        if (!path.startsWith('/') || names.any { it.startsWith('.') || '\\' in it || '\u0000' in it }) return exchange.text(404, "Not found")
        val asked = if (names.isEmpty()) index else runCatching { inside(root, root.resolve(names.joinToString("/"))) }.getOrNull()
        val file = asked ?: index.takeIf { '.' !in names.last() } ?: return exchange.text(404, "Not found")

        val name = file.fileName.toString()
        val hashed = asked != null && names.firstOrNull() == "assets"
        exchange.responseHeaders.set("Cache-Control", if (hashed) "public, max-age=31536000, immutable" else "no-cache")
        exchange.send(200, TYPES[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream", Files.readAllBytes(file))
    }

    private fun real(path: Path) = try {
        path.toRealPath()
    } catch (_: IOException) {
        null
    }

    /** The file behind [path] once every link is followed, if it is an ordinary file under [root]. */
    private fun inside(root: Path, path: Path) = real(path)?.takeIf { it.startsWith(root) && Files.isRegularFile(it) }

    private companion object {
        val TYPES = mapOf(
            "html" to "text/html; charset=utf-8", "js" to "text/javascript; charset=utf-8", "mjs" to "text/javascript; charset=utf-8",
            "css" to "text/css; charset=utf-8", "json" to "application/json; charset=utf-8", "map" to "application/json; charset=utf-8",
            "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "ico" to "image/x-icon", "woff" to "font/woff",
            "woff2" to "font/woff2", "ttf" to "font/ttf", "txt" to "text/plain; charset=utf-8", "wasm" to "application/wasm",
        )
    }
}
