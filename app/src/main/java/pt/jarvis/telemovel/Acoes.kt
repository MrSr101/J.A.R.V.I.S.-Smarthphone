package pt.jarvis.telemovel

import android.Manifest
import android.app.SearchManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** O que a Jarvis faz neste telemóvel. Cada ação diz o que ficou mesmo feito, nunca o que se tentou. */
class Acoes(private val c: Context) {
    companion object {
        fun simples(t: String) = Normalizer.normalize(t.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").trim()
        fun erro(porque: String): JSONObject = JSONObject().put("ok", false).put("erro", porque)
        fun feito(dados: JSONObject): JSONObject = JSONObject().put("ok", true).put("dados", dados)

        @Volatile var appVisivel = false        // o Android só deixa abrir outras apps com a nossa à vista…
        private const val SPOTIFY = "com.spotify.music"
    }

    private fun tem(p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun executar(acao: String, a: JSONObject): JSONObject = try {
        when (acao) {
            "musica" -> musica(a.getString("o_que"), a.optString("app"))
            "musica_controlo" -> controlo(simples(a.getString("o_que")))
            "calendario_adicionar" -> adicionar(a)
            "calendario_ver" -> agenda(a.optInt("dias", 7))
            "calendario_apagar" -> apagar()
            "mensagens" -> Avisos.mensagens(c, a.optString("app"), a.optString("de"))
            "abrir_app" -> abrirApp(a.getString("o_que"))
            else -> erro("a app do telemóvel não sabe fazer '$acao': atualize-a")
        }
    } catch (e: Exception) {
        erro("${e.javaClass.simpleName}: ${e.message}")
    }

    // ── abrir outras apps ──────────────────────────────────────────────────
    /** …ou com a permissão "mostrar por cima" (a da bolinha). Sem isso o Android ignora o pedido sem avisar. */
    private fun podeAbrir() = appVisivel || Settings.canDrawOverlays(c)
    private val semAbrir = "com a app em 2.º plano o Android só me deixa abrir outras com a permissão " +
        "'Mostrar por cima': na app Jarvis, ⋮ › Voz e permissões"

    private fun abrirApp(nome: String): JSONObject {
        val quer = simples(nome)
        val pm = c.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val certa = apps.firstOrNull { simples(it.first) == quer } ?: apps.filter { simples(it.first).contains(quer) }.minByOrNull { it.first.length }
            ?: return erro("não há nenhuma app chamada '$nome' neste telemóvel")
        if (!podeAbrir()) return erro(semAbrir)
        c.startActivity(pm.getLaunchIntentForPackage(certa.second)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return feito(JSONObject().put("aberta", certa.first))
    }

    // ── música ─────────────────────────────────────────────────────────────
    private fun leitores(): List<MediaController> =
        if (!Avisos.autorizado(c)) emptyList()
        else c.getSystemService(MediaSessionManager::class.java).getActiveSessions(Avisos.componente(c))
            .filter { it.packageName != c.packageName }

    private val som = c.getSystemService(AudioManager::class.java)
    private fun tecla(k: Int) { for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) som.dispatchMediaKeyEvent(KeyEvent(a, k)) }

    private fun aTocar(m: MediaController) = m.playbackState?.state in listOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING)
    private fun faixa(m: MediaController?): String {
        val d = m?.metadata ?: return ""
        return listOf(d.getString(MediaMetadata.METADATA_KEY_TITLE), d.getString(MediaMetadata.METADATA_KEY_ARTIST))
            .filter { !it.isNullOrEmpty() }.joinToString(" — ")
    }

    private fun <T> esperar(ms: Long, ver: () -> T?): T? {
        val fim = SystemClock.elapsedRealtime() + ms
        while (true) {
            ver()?.let { return it }
            if (SystemClock.elapsedRealtime() > fim) return null
            Thread.sleep(200)
        }
    }

    private fun musica(oQue: String, app: String): JSONObject {
        val pacote = when {
            app.isEmpty() || simples(app).contains("spotify") -> SPOTIFY
            simples(app).contains("youtube") -> "com.google.android.apps.youtube.music"
            else -> return erro("só sei tocar no Spotify ou no YouTube Music")
        }
        try { c.packageManager.getPackageInfo(pacote, 0) } catch (_: PackageManager.NameNotFoundException) {
            return erro((if (pacote == SPOTIFY) "o Spotify" else "o YouTube Music") + " não está instalado neste telemóvel")
        }
        val favoritas = Regex("favorit|gostei|gosto").containsMatchIn(simples(oQue)) && pacote == SPOTIFY
        val i = if (favoritas) Intent(Intent.ACTION_VIEW, Uri.parse("spotify:collection:tracks"))
            else Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtra(SearchManager.QUERY, oQue)
                .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        i.setPackage(pacote).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!Avisos.autorizado(c)) {            // sem ver os leitores: cala a anterior, pede, e confirma que voltou a haver som
            if (!podeAbrir()) return erro(semAbrir)
            if (som.isMusicActive) { tecla(KeyEvent.KEYCODE_MEDIA_PAUSE); esperar(3000) { if (som.isMusicActive) null else true } }
            c.startActivity(i)
            if (esperar(9000) { if (som.isMusicActive) true else null } == null) tecla(KeyEvent.KEYCODE_MEDIA_PLAY)
            if (esperar(4000) { if (som.isMusicActive) true else null } == null)
                return erro("abri a app de música com '$oQue', mas não ficou nada a tocar")
            return feito(JSONObject().put("pedido", oQue).put("nota", "está música a tocar; o nome da faixa não consigo ver"))
        }
        fun leitor() = leitores().firstOrNull { it.packageName == pacote }
        val antes = faixa(leitor())
        var m = leitor()
        if (m != null) {                        // já está aberto, mesmo escondido: não precisa de aparecer
            if (favoritas) m.transportControls.playFromUri(Uri.parse("spotify:collection:tracks"), null)
            else m.transportControls.playFromSearch(oQue, null)
        } else {
            if (!podeAbrir()) return erro(semAbrir)
            c.startActivity(i)
            m = esperar(9000) { leitor() } ?: return erro("abri a app de música, mas ela não respondeu")
            if (esperar(3500) { if (aTocar(m)) true else null } == null) {
                if (favoritas) m.transportControls.playFromUri(Uri.parse("spotify:collection:tracks"), null)
                else m.transportControls.playFromSearch(oQue, null)
            }
        }
        // certo só quando muda de música e fica a tocar; se já era essa, chega estar a tocar no fim
        val mudou = esperar(7000) { leitor()?.let { if (aTocar(it) && faixa(it).isNotEmpty() && faixa(it) != antes) it else null } }
        val fim = mudou ?: leitor()
        if (fim == null || !aTocar(fim)) return erro("pedi '$oQue', mas não ficou nada a tocar")
        return feito(JSONObject().put("a_tocar", faixa(fim)).put("pedido", oQue).put("confirmado", mudou != null))
    }

    private fun controlo(que: String): JSONObject {
        val m = leitores().let { l -> l.firstOrNull { aTocar(it) } ?: l.firstOrNull() }
        if (que.startsWith("o_que") || que.startsWith("o que"))
            return if (m == null) erro(if (Avisos.autorizado(c)) "não vejo nenhuma música neste telemóvel" else "nesta versão da app não consigo ver o nome da música")
                else feito(JSONObject().put("faixa", faixa(m)).put("a_tocar", aTocar(m)))
        val tecla = when {
            que.startsWith("paus") || que.startsWith("par") -> KeyEvent.KEYCODE_MEDIA_PAUSE
            que.startsWith("cont") || que.startsWith("toca") || que.startsWith("play") -> KeyEvent.KEYCODE_MEDIA_PLAY
            que.startsWith("seg") || que.startsWith("prox") || que.startsWith("next") -> KeyEvent.KEYCODE_MEDIA_NEXT
            que.startsWith("ant") -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return erro("controlo desconhecido: use pausar, continuar, seguinte, anterior ou o_que_toca")
        }
        val antes = faixa(m)
        if (m != null) when (tecla) {
            KeyEvent.KEYCODE_MEDIA_PAUSE -> m.transportControls.pause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> m.transportControls.play()
            KeyEvent.KEYCODE_MEDIA_NEXT -> m.transportControls.skipToNext()
            else -> m.transportControls.skipToPrevious()
        } else tecla(tecla)
        if (m == null) {
            val quer = tecla != KeyEvent.KEYCODE_MEDIA_PAUSE
            val ficou = esperar(3000) { if (som.isMusicActive == quer) true else null } != null
            return if (ficou) feito(JSONObject().put("a_tocar", quer)) else erro(if (quer) "não ficou nada a tocar" else "a música não parou")
        }
        val ok = esperar(3000) {
            when (tecla) {
                KeyEvent.KEYCODE_MEDIA_PAUSE -> if (!aTocar(m)) true else null
                KeyEvent.KEYCODE_MEDIA_PLAY -> if (aTocar(m)) true else null
                else -> if (faixa(m) != antes) true else null
            }
        }
        return feito(JSONObject().put("faixa", faixa(m)).put("a_tocar", aTocar(m)).put("confirmado", ok != null))
    }

    // ── calendário ─────────────────────────────────────────────────────────
    private val semCalendario = "falta a permissão do calendário: na app Jarvis, ⋮ › Voz e permissões › Calendário"

    private fun lerHora(t: String, zona: TimeZone) =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).apply { timeZone = zona; isLenient = false }.parse(t)!!.time

    private data class Cal(val id: Long, val nome: String, val conta: String, val principal: Boolean)

    private fun calendarios(): List<Cal> {
        val l = mutableListOf<Cal>()
        c.contentResolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.ACCOUNT_NAME, Calendars.IS_PRIMARY, Calendars.OWNER_ACCOUNT),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ${Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${Calendars.VISIBLE} = 1", null, null)?.use {
            while (it.moveToNext()) l.add(Cal(it.getLong(0), it.getString(1) ?: "", it.getString(2) ?: "",
                it.getInt(3) == 1 || it.getString(2) == it.getString(4)))
        }
        return l
    }

    private fun adicionar(a: JSONObject): JSONObject {
        if (!tem(Manifest.permission.WRITE_CALENDAR) || !tem(Manifest.permission.READ_CALENDAR)) return erro(semCalendario)
        val prefs = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val todos = calendarios()
        val pedido = simples(a.optString("calendario"))
        val guardado = prefs.getLong("calendario", -1)
        val servem = when {
            pedido.isNotEmpty() -> todos.filter { simples(it.nome + " " + it.conta).contains(pedido) }
            todos.any { it.id == guardado } -> todos.filter { it.id == guardado }
            else -> todos.filter { it.principal }.ifEmpty { todos }
        }
        if (todos.isEmpty()) return erro("não há nenhum calendário neste telemóvel onde eu possa escrever")
        if (servem.size != 1) return erro("há vários calendários; pergunte ao senhor em qual (e volte a chamar com 'calendario'): " +
            (servem.ifEmpty { todos }).joinToString { "${it.nome} (${it.conta})" })
        val cal = servem[0]
        val dia = a.optBoolean("dia_inteiro")
        val zona = if (dia) TimeZone.getTimeZone("UTC") else TimeZone.getDefault()
        val v = ContentValues().apply {
            put(Events.CALENDAR_ID, cal.id)
            put(Events.TITLE, a.getString("titulo"))
            put(Events.DTSTART, lerHora(a.getString("inicio"), zona))
            put(Events.DTEND, lerHora(a.getString("fim"), zona))
            put(Events.EVENT_TIMEZONE, zona.id)
            if (dia) put(Events.ALL_DAY, 1)
            if (a.has("local")) put(Events.EVENT_LOCATION, a.getString("local"))
            if (a.has("detalhes")) put(Events.DESCRIPTION, a.getString("detalhes"))
        }
        val id = ContentUris.parseId(c.contentResolver.insert(Events.CONTENT_URI, v) ?: return erro("o calendário recusou o evento"))
        if (a.has("lembrete_min")) c.contentResolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
            put(Reminders.EVENT_ID, id)
            put(Reminders.MINUTES, a.getInt("lembrete_min"))
            put(Reminders.METHOD, Reminders.METHOD_ALERT)
        })
        val ficou = c.contentResolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, id), arrayOf(Events.TITLE), null, null, null)
            ?.use { it.moveToFirst() } ?: false
        if (!ficou) return erro("gravei, mas o evento não apareceu no calendário")
        prefs.edit().putLong("ultimo_evento", id).apply { if (pedido.isNotEmpty()) putLong("calendario", cal.id) }.apply()
        return feito(JSONObject().put("titulo", a.getString("titulo")).put("inicio", a.getString("inicio")).put("calendario", cal.nome))
    }

    private fun apagar(): JSONObject {
        if (!tem(Manifest.permission.WRITE_CALENDAR)) return erro(semCalendario)
        val prefs = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val id = prefs.getLong("ultimo_evento", -1)
        if (id < 0) return erro("ainda não criei nenhum evento que possa apagar")
        val n = c.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null)
        prefs.edit().remove("ultimo_evento").apply()
        return if (n > 0) feito(JSONObject().put("apagado", true)) else erro("esse evento já não existe")
    }

    private fun agenda(dias: Int): JSONObject {
        if (!tem(Manifest.permission.READ_CALENDAR)) return erro(semCalendario)
        val agora = System.currentTimeMillis()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, agora)
            ContentUris.appendId(it, agora + dias.coerceIn(1, 366) * 86_400_000L)
        }.build()
        val l = JSONArray()
        c.contentResolver.query(uri, arrayOf(Instances.TITLE, Instances.BEGIN, Instances.ALL_DAY, Instances.EVENT_LOCATION),
            "${Instances.VISIBLE} = 1", null, "${Instances.BEGIN} ASC")?.use {
            while (it.moveToNext() && l.length() < 40) {
                val dia = it.getInt(2) == 1
                val f = SimpleDateFormat(if (dia) "yyyy-MM-dd '(dia inteiro)'" else "yyyy-MM-dd HH:mm", Locale.ROOT)
                if (dia) f.timeZone = TimeZone.getTimeZone("UTC")
                l.put(f.format(it.getLong(1)) + " " + (it.getString(0) ?: "(sem título)") +
                    (it.getString(3)?.takeIf { x -> x.isNotEmpty() }?.let { x -> " em $x" } ?: ""))
            }
        }
        return feito(JSONObject().put("dias", dias).put("eventos", l))
    }
}
