package pt.jarvis.telemovel

import android.content.Context
import android.net.Uri
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Endereços do PC (o de casa e o do Tailscale). */
object Rede {
    fun privado(host: String?): Boolean {
        if (host == null) return false
        if (host.endsWith(".local") || host == "localhost") return true
        val p = host.split(".").mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) ||
            (p[0] == 172 && p[1] in 16..31) || (p[0] == 100 && p[1] in 64..127)
    }

    /** Por ordem: o que funcionou da última vez, depois os outros que o PC disse. */
    fun bases(principal: String, enderecos: String): List<String> {
        val u = Uri.parse(principal)
        val porta = if (u.port > 0) u.port else 8001
        return (listOf(u.host ?: "") + enderecos.split(",").map { it.trim() }.filter { privado(it) })
            .filter { it.isNotEmpty() }.distinct().map { "${u.scheme ?: "https"}://$it:$porta" }
    }
}

/** A ligação de voz ao PC: entra com o aparelho já emparelhado, volta a ligar sozinha, só aceita o mesmo PC. */
class LigacaoPC(ctx: Context, private val ouvinte: Ouvinte) {
    interface Ouvinte {
        fun ligacao(ligado: Boolean, porque: String)
        fun audio(pcm: ByteArray)
        fun mensagem(d: JSONObject)
    }

    private val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    @Volatile private var ws: WebSocket? = null
    @Volatile private var viva = true
    private val acordar = Object()

    /** O PC faz o seu próprio certificado. Guarda-se o do PC emparelhado e recusa-se qualquer outro. */
    private val confianca = object : X509TrustManager {
        @Volatile var visto = ""
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?) = throw CertificateException()
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?) {
            val chave = c?.firstOrNull()?.publicKey?.encoded ?: throw CertificateException("sem certificado")
            visto = MessageDigest.getInstance("SHA-256").digest(chave).joinToString("") { "%02x".format(it) }
            val certo = prefs.getString("pc_chave", "") ?: ""
            if (certo.isNotEmpty() && certo != visto) throw CertificateException(OUTRO_PC)
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
    private val http = OkHttpClient.Builder()
        .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(confianca), null) }.socketFactory, confianca)
        .hostnameVerifier { host, _ -> Rede.privado(host) }
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS).build()

    private val fio = Thread({ correr() }, "jarvis-ligacao").apply { start() }

    fun enviar(d: JSONObject): Boolean = ws?.send(d.toString()) ?: false
    fun audio(b: ShortArray) {
        val w = ws ?: return
        if (w.queueSize() > 160_000) return                 // rede parada há 5 s: não acumular voz velha
        val o = ByteArray(b.size * 2)
        for (i in b.indices) { o[2 * i] = b[i].toInt().toByte(); o[2 * i + 1] = (b[i].toInt() shr 8).toByte() }
        w.send(o.toByteString())
    }

    /** A rede mudou (Wi-Fi ↔ dados): tenta já, sem esperar. */
    fun tentarJa() = synchronized(acordar) { acordar.notifyAll() }

    fun fechar() {
        viva = false
        ws?.close(1000, null)
        tentarJa()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun correr() {
        var espera = 2000L
        while (viva) {
            val porque = tentar()
            if (!viva) return
            if (porque == null) espera = 2000L              // esteve ligada
            else ouvinte.ligacao(false, porque)
            synchronized(acordar) { try { acordar.wait(espera) } catch (_: InterruptedException) { } }
            espera = minOf(espera * 2, 30_000L)
        }
    }

    /** Uma volta completa. Devolve null se chegou a ligar (e só volta quando a ligação cai), ou o que falhou. */
    private fun tentar(): String? {
        val aparelho = prefs.getString("dispositivo", "") ?: ""
        if (aparelho.isEmpty()) return "Falta emparelhar: abra a app e leia o QR do PC."
        var erro = "O PC não responde. A Jarvis está aberta no PC?"
        for (base in Rede.bases(prefs.getString("url", "") ?: "", prefs.getString("enderecos", "") ?: "")) {
            val chave = try {
                val r = http.newCall(Request.Builder().url("$base/api/device-login").post(JSONObject()
                    .put("device_token", aparelho).toString().toRequestBody("application/json".toMediaType())).build()).execute()
                r.use {
                    if (it.code == 401) return "O PC já não conhece este telemóvel: leia o QR outra vez."
                    JSONObject(it.body?.string() ?: "{}").optString("token")
                }
            } catch (e: Exception) {
                if (generateSequence<Throwable>(e) { it.cause }.any { it.message == OUTRO_PC }) erro = OUTRO_PC
                continue
            }
            if (chave.isEmpty()) continue
            if (confianca.visto.isNotEmpty()) prefs.edit().putString("pc_chave", confianca.visto).apply()
            val fim = CountDownLatch(1)
            var abriu = false
            var antiga = false
            val w = http.newWebSocket(Request.Builder().url("$base/ws/voz?token=" + Uri.encode(chave)).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        abriu = true
                        ws = webSocket
                        ouvinte.ligacao(true, "")
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        try { ouvinte.mensagem(JSONObject(text)) } catch (_: org.json.JSONException) { }
                    }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = ouvinte.audio(bytes.toByteArray())
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = fim.countDown()
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        antiga = response?.code == 403 || response?.code == 404
                        fim.countDown()
                    }
                })
            try { fim.await() } catch (_: InterruptedException) { }
            ws = null
            w.cancel()
            if (abriu) { if (viva) ouvinte.ligacao(false, "A voltar a ligar ao PC…"); return null }
            if (antiga) erro = "A Jarvis do PC é antiga: atualize-a para falar por aqui."
        }
        return erro
    }

    companion object {
        const val OUTRO_PC = "Este PC não é o que emparelhou: leia o QR outra vez."
    }
}
