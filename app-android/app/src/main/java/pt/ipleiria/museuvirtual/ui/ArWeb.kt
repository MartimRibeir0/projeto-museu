package pt.ipleiria.museuvirtual.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

data class ArCollection(val title: String, val photos: List<String>)

/**
 * Realidade aumentada (T119–T121) em WebXR no Chrome, como o exemplo da pasta `exemplo`: o ARCore do Chrome segue
 * a parede de forma estável (no Unity e no SceneView os quadros piscavam e saltavam).
 *
 * O WebXR só abre em páginas seguras; `http://localhost` conta como segura, por isso a app serve a página
 * (`assets/ar`, three.js incluído: não precisa de Internet) e as fotografias escolhidas num servidor só de loopback.
 * Tudo fica debaixo de um caminho aleatório por processo, para outras apps do telemóvel não lerem as fotografias.
 */
object ArWeb {
    // Porta fixa: o Chrome lembra a autorização da câmara por origem (localhost:porta).
    private const val PORT = 47123
    private val token = UUID.randomUUID().toString()
    private var server: ServerSocket? = null

    @Volatile
    private var cols: List<ArCollection> = emptyList()

    /** [cols]: nome e fotografias (URL da API ou `file:///android_asset/...`) de cada exposição/coleção. */
    fun open(context: Context, cols: List<ArCollection>) {
        this.cols = cols
        val port = start(context.applicationContext)
        context.startForegroundService(Intent(context, ArWebService::class.java))  // senão o Android congela a app
        val uri = Uri.parse("http://localhost:$port/$token/index.html")
        val view = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(Intent(view).setPackage("com.android.chrome"))  // WebXR com ARCore: só no Chrome
        } catch (e: ActivityNotFoundException) {
            context.startActivity(view)
        }
    }

    @Synchronized
    private fun start(context: Context): Int {
        server?.let { return it.localPort }
        val loopback = InetAddress.getLoopbackAddress()
        val s = try {
            ServerSocket(PORT, 16, loopback)
        } catch (e: BindException) {
            ServerSocket(0, 16, loopback)  // porta ocupada: outra qualquer (o Chrome volta a pedir a câmara)
        }
        server = s
        // shortcut: um thread por pedido, sem limite; chega para uma página e algumas dezenas de fotografias.
        thread(isDaemon = true, name = "ar-web") {
            while (true) {
                val socket = try { s.accept() } catch (e: IOException) { break }
                thread(isDaemon = true) { serve(context, socket) }
            }
        }
        return s.localPort
    }

    private fun serve(context: Context, socket: Socket) = socket.use {
        try {
            val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val path = input.readLine()?.split(' ')?.getOrNull(1)?.substringBefore('?').orEmpty()
            while (input.readLine()?.isNotEmpty() == true) Unit  // cabeçalhos: não interessam (só GET)
            val (type, body) = route(context, path) ?: ("text/plain; charset=utf-8" to null)
            val head = if (body != null) "200 OK" else "404 Not Found"
            val bytes = body ?: "não encontrado".toByteArray()
            val out = it.getOutputStream()
            out.write(
                ("HTTP/1.1 $head\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
                    "Cache-Control: no-cache\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            out.write(bytes)
            out.flush()
        } catch (e: IOException) {
            Log.w("ArWeb", "pedido falhou: ${e.message}")
        }
    }

    /** Tipo e conteúdo de [path] (`/<token>/...`), ou null se não existir. */
    private fun route(context: Context, path: String): Pair<String, ByteArray?>? {
        val rel = path.removePrefix("/$token/").takeIf { it != path } ?: return null
        return when {
            rel == "photos.json" -> "application/json" to photosJson().toByteArray()
            rel.startsWith("p/") -> "image/jpeg" to photo(context, rel)
            Regex("[A-Za-z0-9._-]+").matches(rel) -> type(rel) to asset(context, "ar/$rel")
            else -> null
        }
    }

    private fun photosJson(): String = JSONArray(
        cols.mapIndexed { i, c ->
            JSONObject().put("title", c.title).put("photos", JSONArray(c.photos.indices.map { j -> "p/$i/$j" }))
        },
    ).toString()

    private fun photo(context: Context, rel: String): ByteArray? {
        val (i, j) = rel.removePrefix("p/").split('/').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
        val src = cols.getOrNull(i)?.photos?.getOrNull(j) ?: return null
        if (src.startsWith(ASSET)) return asset(context, src.removePrefix(ASSET))
        return AppGraph.httpClient.newCall(Request.Builder().url(src).build()).execute().use { r ->
            if (r.isSuccessful) r.body?.bytes() else null
        }
    }

    private fun asset(context: Context, name: String): ByteArray? = try {
        context.assets.open(name).use { it.readBytes() }
    } catch (e: IOException) {
        null
    }

    private fun type(name: String) = when (name.substringAfterLast('.')) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "text/javascript; charset=utf-8"
        else -> "application/octet-stream"
    }

    private const val ASSET = "file:///android_asset/"
}
