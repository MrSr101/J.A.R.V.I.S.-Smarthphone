package pt.jarvis.telemovel

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Acesso às notificações: lê as mensagens por ler e deixa comandar o Spotify.
 * Só olha para o que está agora na barra de notificações, e só quando o senhor pergunta. Não guarda nada.
 */
class Avisos : NotificationListenerService() {
    override fun onListenerConnected() { eu = this }
    override fun onListenerDisconnected() { eu = null }

    companion object {
        @Volatile var eu: Avisos? = null

        fun componente(c: Context) = ComponentName(c, Avisos::class.java)

        /** Só a versão "completa" traz este serviço: com ele, o Play Protect não deixa instalar pela internet. */
        fun existe(c: Context) = try { c.packageManager.getServiceInfo(componente(c), 0); true } catch (_: PackageManager.NameNotFoundException) { false }

        fun autorizado(c: Context) = existe(c) && (Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: "")
            .split(":").any { it.startsWith(c.packageName + "/") }

        private val APPS = mapOf("whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "messenger" to listOf("com.facebook.orca"), "instagram" to listOf("com.instagram.android"),
            "telegram" to listOf("org.telegram.messenger"), "discord" to listOf("com.discord"),
            "sms" to listOf("com.google.android.apps.messaging", "com.samsung.android.messaging"))

        /** [{app, conversa, quem, texto, hora}] de todas as conversas por ler. */
        private fun ler(c: Context, sbn: StatusBarNotification): List<JSONObject> {
            val n = sbn.notification
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return emptyList()
            val e = n.extras
            val titulo = (e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: e.getCharSequence(Notification.EXTRA_TITLE) ?: "").toString()
            val app = try {
                c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
            } catch (_: Exception) { sbn.packageName }
            fun uma(quem: String, texto: String, hora: Long) = JSONObject().put("app", app).put("conversa", titulo)
                .put("quem", quem.ifEmpty { titulo }).put("texto", texto.take(600)).put("quando", hora)
            @Suppress("DEPRECATION")
            val lista = e.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (lista != null) return lista.filterIsInstance<Bundle>().mapNotNull { b ->
                @Suppress("DEPRECATION")
                val pessoa = if (Build.VERSION.SDK_INT >= 28) (b.getParcelable("sender_person") as? android.app.Person)?.name else null
                val quem = (pessoa ?: b.getCharSequence("sender"))?.toString()
                val texto = b.getCharSequence("text")?.toString() ?: return@mapNotNull null
                if (quem == null) null else uma(quem, texto, b.getLong("time"))        // sem nome = fui eu que escrevi
            }
            val texto = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString()
            return if (n.category == Notification.CATEGORY_MESSAGE && texto.isNotEmpty()) listOf(uma(titulo, texto, sbn.postTime)) else emptyList()
        }

        fun mensagens(c: Context, app: String, de: String): JSONObject {
            val s = eu ?: return Acoes.erro(if (autorizado(c)) "o Android ainda não ligou o acesso às notificações: abra a app Jarvis e tente outra vez"
                else if (!existe(c)) "esta versão da app não lê as notificações do telemóvel"
                else "falta dar o acesso às notificações: na app Jarvis, ⋮ › Voz e permissões › Notificações")
            val nome = Acoes.simples(app)
            val pacotes = APPS[nome]
            val vistas = HashSet<String>()
            val todas = s.activeNotifications.filter { pacotes == null || it.packageName in pacotes }.flatMap { ler(c, it) }
                .filter { (nome.isEmpty() || pacotes != null || Acoes.simples(it.getString("app")).contains(nome)) &&
                    (de.isEmpty() || Acoes.simples(it.getString("quem") + " " + it.getString("conversa")).contains(Acoes.simples(de))) }
                .filter { vistas.add(it.getString("conversa") + it.getString("quem") + it.getLong("quando") + it.getString("texto")) }
                .sortedBy { it.getLong("quando") }
            val hora = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.ROOT)
            val conversas = JSONArray()
            for ((conversa, ms) in todas.groupBy { it.getString("app") + "|" + it.getString("conversa") }) {
                conversas.put(JSONObject().put("app", conversa.substringBefore("|")).put("de", conversa.substringAfter("|"))
                    .put("quantas", ms.size).put("mensagens", JSONArray(ms.takeLast(15).map {
                        (if (it.getString("quem") != it.getString("conversa")) it.getString("quem") + ": " else "") +
                            it.getString("texto") + " (" + hora.format(it.getLong("quando")) + ")" })))
            }
            return Acoes.feito(JSONObject().put("total", todas.size).put("conversas", conversas)
                .put("nota", "conta só o que ainda está nas notificações do telemóvel"))
        }
    }
}
