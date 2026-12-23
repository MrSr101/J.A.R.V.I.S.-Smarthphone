package pt.jarvis.telemovel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Jarvis no telemóvel: mostra o painel da Jarvis do PC (o mesmo do QR code) numa app,
 * com o microfone autorizado e o certificado da Jarvis aceite só na rede de casa.
 */
class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("jarvis", Context.MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var pedidoMicro: PermissionRequest? = null
    private var estado: TextView? = null
    private var tentativas = 0
    private var avisoCarregar: TextView? = null
    @Volatile private var paginaDaJarvis = false

    /** v1.5: o aparelho emparelhado fica guardado na APP (não só no site), para entrar sozinho
     *  por qualquer endereço do PC: o de casa ou o do Tailscale (fora de casa). */
    inner class Ponte {
        @JavascriptInterface
        fun guardarDispositivo(t: String) {
            if (paginaDaJarvis && t.length in 20..200) prefs.edit().putString("dispositivo", t).apply()
        }
        /** v2.0: a voz é da app (funciona em 2.º plano); a página só mostra o botão e o estado. */
        @JavascriptInterface
        fun vozEstado(): String = ServicoVoz.eu?.estado?.name ?: "PARADA"
        @JavascriptInterface
        fun vozModo(): String = prefs.getString("modo", "") ?: ""
        @JavascriptInterface
        fun vozChamada(): String = ServicoVoz.chamada(this@MainActivity)
        @JavascriptInterface
        fun vozTocar() { ui.post { if (paginaDaJarvis) tocarVoz() } }
        @JavascriptInterface
        fun vozTrocarModo() { ui.post { if (paginaDaJarvis) trocarModo() } }
        @JavascriptInterface
        fun dispositivo(): String = if (paginaDaJarvis) prefs.getString("dispositivo", "") ?: "" else ""
    }

    /** Endereços do PC por ordem: o que funcionou da última vez, depois os outros que o PC disse. */
    private fun bases(principal: String) = Rede.bases(principal, prefs.getString("enderecos", "") ?: "")

    private fun aprenderEnderecos(base: String) {
        val host = Uri.parse(base).host ?: return
        Thread {
            try {
                val c = java.net.URL("http://$host:8000/app/enderecos").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 4000; c.readTimeout = 4000
                val t = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                val ips = Regex("\"(\\d+\\.\\d+\\.\\d+\\.\\d+)\"").findAll(t).map { it.groupValues[1] }
                    .filter { privado(it) }.toList()
                if (ips.isNotEmpty()) prefs.edit().putString("enderecos", ips.joinToString(",")).apply()
            } catch (_: Exception) { }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val url = prefs.getString("url", null)
        if (url.isNullOrBlank()) mostrarInicio() else mostrarJarvis(url, url)
        chamadaComoAssistente(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        chamadaComoAssistente(i)
    }

    /** Segurar o botão de ligar (se a Jarvis for a assistente do telemóvel): abre já a ouvir. */
    private fun chamadaComoAssistente(i: Intent?) {
        if (i?.action == Intent.ACTION_ASSIST && emparelhado()) ligarVoz(ServicoVoz.ACORDAR)
    }

    override fun onResume() {
        super.onResume()
        Acoes.appVisivel = true
        ServicoVoz.aoMudar = { pintarVoz() }
        if (preparar != null) mostrarPreparar()     // voltou das definições: mostra o que já ficou feito
        else if (emparelhado() && prefs.getBoolean("voz_ligada", true)) ligarVoz(null)
        ServicoVoz.eu?.verBolinha()
        pintarVoz()
    }

    override fun onPause() {
        Acoes.appVisivel = false
        ServicoVoz.aoMudar = null
        ServicoVoz.eu?.aTestar = false
        super.onPause()
    }

    // ── v2.0: voz da app ───────────────────────────────────────────────────
    private var preparar: View? = null

    private fun emparelhado() = !prefs.getString("dispositivo", "").isNullOrEmpty() && !prefs.getString("url", "").isNullOrEmpty()

    /** Liga o serviço, mas só depois de ele ter dito como quer ser ouvido e de haver micro. */
    private fun ligarVoz(acao: String?) {
        if (prefs.getString("modo", "").isNullOrEmpty() || !temMicro()) { if (acao != null) mostrarPreparar(); return }
        ServicoVoz.ligar(this, acao)
    }

    private fun tocarVoz() {
        if (prefs.getString("modo", "").isNullOrEmpty() || !temMicro()) { mostrarPreparar(); return }
        val s = ServicoVoz.eu
        if (s != null) s.toque()
        else { prefs.edit().putBoolean("voz_ligada", true).apply(); ligarVoz(ServicoVoz.ACORDAR) }
    }

    private val modos = listOf("sempre" to "🔁  Sempre a ouvir, como no PC", "hey" to "👂  Só quando a chamo pelo nome",
        "toque" to "✋  Só quando toco no 🎤")

    /** Uma lista com nomes: a trocar de símbolo em símbolo ficava-se em "só quando toco" sem dar por isso. */
    private fun trocarModo() {
        val i = modos.indexOfFirst { it.first == prefs.getString("modo", "") }
        if (i < 0) { mostrarPreparar(); return }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Quando é que a Jarvis o ouve?")
            .setSingleChoiceItems(modos.map { it.second }.toTypedArray(), i) { janela, k ->
                janela.dismiss()
                escolherModo(modos[k].first)
                pintarVoz()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun escolherModo(m: String) {
        prefs.edit().putString("modo", m).putBoolean("voz_ligada", true).apply()
        // sem a lição só acorda com "Hey Jarvis" à inglesa: ensina-se logo
        querLicao = m == "hey" && ServicoVoz.chamada(this).contains("Hey")
        if (!temMicro()) { pedir(Manifest.permission.RECORD_AUDIO); return }
        ligarVoz(null)
        if (querLicao) { querLicao = false; ensinar() }
    }

    private var faixa: TextView? = null
    private var querLicao = false

    private fun pintarVoz() {
        web?.evaluateJavascript("window.pintarVozApp && pintarVozApp()", null)
        val falta = when {
            !emparelhado() || !prefs.getBoolean("preparado", false) -> ""
            prefs.getString("modo", "").isNullOrEmpty() || !temMicro() -> "a voz está desligada."
            else -> ServicoVoz.eu?.falta()?.takeIf { it != ServicoVoz.A_LIGAR } ?: ""
        }
        faixa?.apply {
            text = "🎤  Não o oiço: $falta\nToque para ver."
            visibility = if (falta.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Espera que a voz esteja ligada (demora um instante) e faz. */
    private fun comVoz(tentativas: Int = 40, fazer: (ServicoVoz) -> Unit) {
        val s = ServicoVoz.eu
        if (s != null) { fazer(s); return }
        if (tentativas == 40) { prefs.edit().putBoolean("voz_ligada", true).apply(); ligarVoz(null) }
        if (tentativas > 0) ui.postDelayed({ comVoz(tentativas - 1, fazer) }, 150)
    }

    /** Barra que mexe quando ele fala e, se não mexer, o que falta. Vive enquanto este ecrã estiver à vista. */
    private fun testeDoMicro(col: LinearLayout, aVista: () -> Boolean) {
        val barra = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; minimumHeight = 40 }
        val diz = texto("", 15f)
        col.addView(barra)
        col.addView(diz)
        var ouviu = 0L
        val passo = object : Runnable {
            override fun run() {
                if (!aVista()) return
                val s = ServicoVoz.eu
                s?.aTestar = true
                val agora = android.os.SystemClock.elapsedRealtime()
                if (s?.ouveVoz == true) ouviu = agora
                barra.progress = if (s == null) 0 else (37 * kotlin.math.log10(maxOf(s.nivel, 10.0) / 10)).toInt()
                val falta = s?.falta() ?: ""
                val sim = ouviu > 0 && agora - ouviu < 2000
                diz.text = when {
                    !temMicro() -> "Falta a permissão do microfone, aqui em baixo."
                    s == null -> "Escolha aqui em cima como quer ser ouvido."
                    falta.isNotEmpty() -> (if (sim) "O micro ouve-o, mas: " else "") + falta
                    sim -> "✅  Estou a ouvi-lo."
                    else -> "Fale agora: a barra tem de mexer."
                }
                ui.postDelayed(this, 120)
            }
        }
        ui.postDelayed(passo, 120)
        col.addView(botao("Falo e a barra não mexe: trocar de microfone") {
            comVoz { it.trocarMicro() }
            android.widget.Toast.makeText(this, "Troquei. Fale outra vez.", android.widget.Toast.LENGTH_SHORT).show()
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
    }

    /** O que a Jarvis precisa para trabalhar neste telemóvel: diz o que falta e leva lá num toque. */
    private fun mostrarPreparar() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 48, 48, 48) }
        val cinza = Color.parseColor("#8A96A8")
        fun titulo(t: String) = col.addView(texto(t, 18f, Color.parseColor("#3FD0FF"), true))
        fun linha(feito: Boolean, nome: String, paraQue: String, acao: () -> Unit) {
            col.addView(botao((if (feito) "✅  " else "⬜  ") + nome, acao).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isEnabled = !feito
            })
            if (!feito) col.addView(texto(paraQue, 13f, cinza).apply { setPadding(12, 0, 0, 16) })
        }
        col.addView(texto("Voz e permissões", 26f, Color.WHITE, true))
        titulo("1. Quando é que a Jarvis o ouve?")
        val atual = prefs.getString("modo", "")
        for ((m, nome) in modos) col.addView(botao((if (m == atual) "🔵  " else "⚪  ") + nome.substring(nome.indexOf(' ')).trim()) {
            escolherModo(m)
            mostrarPreparar()
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
        if (temMicro() && !atual.isNullOrEmpty()) {
            col.addView(botao("🎓  Ensinar-lhe a minha voz") { ensinar() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
            col.addView(texto(if (ServicoVoz.chamada(this).contains("Hey")) "Demora 30 segundos. Sem isto tem de dizer «Hey Jarvis», à inglesa."
                else "Feito: basta dizer «Jarvis». Pode repetir se ela falhar.", 13f, cinza).apply { setPadding(12, 0, 0, 16) })
        }
        titulo("2. Ela ouve-o?")
        var ecra: ScrollView? = null
        testeDoMicro(col) { ecra != null && preparar === ecra && Acoes.appVisivel }
        titulo("3. O que pode fazer")
        linha(temMicro(), "Microfone", "Para o ouvir.") { pedir(Manifest.permission.RECORD_AUDIO) }
        if (Build.VERSION.SDK_INT >= 33) linha(tem(Manifest.permission.POST_NOTIFICATIONS), "Mostrar a notificação da Jarvis",
            "Para ver quando ela está a ouvir e a calar ou desligar sem abrir a app.") { pedir(Manifest.permission.POST_NOTIFICATIONS) }
        linha(android.provider.Settings.canDrawOverlays(this), "Mostrar por cima (bolinha)",
            "Para a bolinha aparecer nas outras apps e para ela conseguir abrir o Spotify com a app fechada.\n" +
            "Se o Android disser \"definição restrita\": \"Informações da app\" aqui em baixo › ⋮ (canto de cima) › Permitir definições restritas.") {
            abrirDefinicao(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName") }
        if (Avisos.existe(this)) linha(Avisos.autorizado(this), "Notificações (WhatsApp e Spotify)",
            "Para contar e ler mensagens e comandar a música. Ligue \"Jarvis\" na lista.\n" +
            "Se o Android disser \"definição restrita\": toque em \"Informações da app\" aqui em baixo, depois em ⋮ (canto de cima) › " +
            "Permitir definições restritas, e volte a tentar.") { abrirDefinicao(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
        linha(tem(Manifest.permission.WRITE_CALENDAR), "Calendário", "Para adicionar e ver eventos.") {
            pedir(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR) }
        if (!Avisos.existe(this)) col.addView(texto("WhatsApp: a Jarvis vê as mensagens no WhatsApp do PC.", 13f, cinza).apply { setPadding(12, 8, 0, 16) })
        titulo("4. Opções")
        fun opcao(chave: String, nome: String) {
            val sim = prefs.getBoolean(chave, true)
            col.addView(botao((if (sim) "🔵  " else "⚪  ") + nome) {
                prefs.edit().putBoolean(chave, !sim).apply()
                ServicoVoz.eu?.verBolinha()
                mostrarPreparar()
            }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
        }
        opcao("interromper", "Calar-se quando falo por cima")
        opcao("bolinha", "Bolinha por cima das outras apps")
        col.addView(botao("ℹ  Informações da app") {
            abrirDefinicao(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName") })
        col.addView(botao("PRONTO") {
            preparar = null
            ServicoVoz.eu?.aTestar = false
            prefs.edit().putBoolean("preparado", true).apply()
            val url = prefs.getString("url", null)
            if (url.isNullOrBlank()) mostrarInicio() else mostrarJarvis(url, url)
            ligarVoz(null)
        })
        val onde = (preparar as? ScrollView)?.scrollY ?: 0
        val rolar = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#07101C")); addView(col) }
        web?.destroy()
        web = null
        ecra = rolar
        preparar = rolar
        setContentView(rolar)
        margens(rolar)
        rolar.post { rolar.scrollTo(0, onde) }
    }

    /** Lição de 30 s: 5 vezes "Jarvis" e uma frase. Fica tudo neste telemóvel. */
    private fun ensinar() = comVoz { s ->
        val janela = android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Ensinar a minha voz")
            .setMessage("Num sítio calmo…").setNegativeButton("Cancelar", null).setOnDismissListener { s.pararDeEnsinar() }.create()
        janela.setCanceledOnTouchOutside(false)
        janela.show()
        janela.findViewById<TextView>(android.R.id.message)?.textSize = 20f
        s.ensinar { t ->
            if (t.isNotEmpty()) janela.setMessage(t)
            else if (janela.isShowing) {
                janela.setMessage("Já está. A partir de agora basta dizer «Jarvis».")
                janela.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.text = "OK"
                if (preparar != null) mostrarPreparar()
            }
        }
    }

    private fun tem(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Pede; se ele já recusou duas vezes o Android não pergunta mais, e só dá nas definições. */
    private fun pedir(vararg p: String) {
        val ja = prefs.getInt("pedi_" + p[0], 0)
        if (ja >= 2 && !shouldShowRequestPermissionRationale(p[0]))
            abrirDefinicao(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName")
        else { prefs.edit().putInt("pedi_" + p[0], ja + 1).apply(); requestPermissions(p, 8) }
    }

    private fun abrirDefinicao(acao: String, dados: String? = null) {
        try { startActivity(Intent(acao).apply { if (dados != null) data = Uri.parse(dados) }) }
        catch (_: Exception) { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
    }

    /** v1.1: o Android 15+ desenha por baixo das barras; isto empurra a página para dentro delas. */
    private fun margens(v: View) {
        v.setOnApplyWindowInsetsListener { vista, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or
                    WindowInsets.Type.displayCutout())
                vista.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                vista.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop,
                    ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            }
            ins
        }
        v.requestApplyInsets()
    }

    // ── permissões ─────────────────────────────────────────────────────────
    private fun temMicro() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun pedirMicro() {
        if (!temMicro()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 8) { ligarVoz(null); if (querLicao && temMicro()) { querLicao = false; ensinar() }; if (preparar != null) mostrarPreparar(); return }
        val p = pedidoMicro ?: return
        pedidoMicro = null
        if (temMicro()) p.grant(p.resources) else p.deny()
    }

    // ── ecrã inicial (ligar ao PC) ─────────────────────────────────────────
    private fun texto(t: String, tam: Float, cor: Int = Color.parseColor("#DDE3ED"), negrito: Boolean = false) =
        TextView(this).apply {
            text = t
            textSize = tam
            setTextColor(cor)
            if (negrito) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 12, 0, 12)
        }

    private fun botao(t: String, acao: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        textSize = 16f
        setOnClickListener { acao() }
    }

    private fun mostrarInicio(aviso: String = "") {
        web?.destroy()
        web = null
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        col.addView(texto("J.A.R.V.I.S.", 32f, Color.parseColor("#3FD0FF"), true))
        col.addView(texto("Ligar à Jarvis do PC", 18f))
        col.addView(texto(
            "1. O telemóvel e o PC na MESMA rede Wi-Fi.\n" +
            "2. No PC: menu (F1) › TELEMÓVEL › ABRIR CONTROLO REMOTO (QR).\n" +
            "3. Aqui: toque em LER O CÓDIGO QR e aponte para o ecrã do PC.\n" +
            "Depois disso a app volta a ligar-se sozinha.\n" +
            "Fora de casa: Tailscale no PC e no telemóvel, com a mesma conta.", 14f, Color.parseColor("#8A96A8")))
        col.addView(botao("📷  Ler o código QR do PC") { lerQr() })
        col.addView(botao("🔎  Procurar a Jarvis na rede") { procurar() })
        val campo = EditText(this).apply {
            hint = "ou escreva o endereço (192.168… ou 100…)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#5E6A7E"))
            setSingleLine()
            setText(prefs.getString("ultimo_ip", "") ?: "")
        }
        col.addView(campo)
        col.addView(botao("Ligar") { ligarManual(campo.text.toString()) })
        estado = texto(aviso, 14f, Color.parseColor("#FFB300"))
        col.addView(estado)
        val rolar = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#07101C"))
            addView(col)
        }
        setContentView(rolar)
        margens(rolar)
    }

    private fun dizer(t: String) = ui.post { estado?.text = t }

    private fun lerQr() {
        val opcoes = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(this, opcoes).startScan()
            .addOnSuccessListener { codigo ->
                val lido = codigo.rawValue ?: ""
                val u = Uri.parse(lido)
                if (u.scheme?.startsWith("http") == true && u.host != null) {
                    val base = "${u.scheme}://${u.host}" + (if (u.port > 0) ":${u.port}" else "")
                    guardar(base, u.host!!)
                    prefs.edit().remove("pc_chave").apply()     // QR novo = o senhor confirma que é este o PC
                    mostrarJarvis(lido, base)
                } else dizer("Esse QR não é o da Jarvis.")
            }
            .addOnFailureListener { dizer("Não consegui ler o QR: ${it.message}") }
    }

    private fun ligarManual(escrito: String) {
        var t = escrito.trim().removeSuffix("/")
        if (t.isEmpty()) { dizer("Escreva o endereço que aparece no PC."); return }
        if (!t.startsWith("http")) t = if (t.contains(":")) "https://$t" else "https://$t:8001"
        val host = Uri.parse(t).host ?: ""
        guardar(t, host)
        mostrarJarvis(t, t)
    }

    private fun guardar(base: String, host: String) {
        prefs.edit().putString("url", base).putString("ultimo_ip", host).apply()
    }

    /** Procura um PC com a porta da Jarvis (8001) aberta: primeiro nos endereços que já conhece
     *  (casa e Tailscale), depois em toda a rede Wi-Fi. */
    private fun procurar() {
        val conhecidos = ((prefs.getString("enderecos", "") ?: "").split(",") + (prefs.getString("ultimo_ip", "") ?: ""))
            .map { it.trim() }.filter { it.isNotEmpty() && privado(it) }.distinct()
        val meu = ipLocal()
        val rede = meu?.substringBeforeLast(".")?.let { p -> (1..254).map { "$p.$it" } } ?: emptyList()
        val alvos = (conhecidos + rede).distinct()
        if (alvos.isEmpty()) { dizer("Não estou ligado a uma rede Wi-Fi.\n\n" + ajudaTailscale()); return }
        dizer("A procurar" + (if (meu != null) " em ${meu.substringBeforeLast(".")}.*" else "") + " …")
        val achados = mutableListOf<String>()
        val faltam = AtomicInteger(alvos.size)
        val pool = Executors.newFixedThreadPool(48)
        for (ip in alvos) {
            pool.execute {
                try {
                    Socket().use { s -> s.connect(InetSocketAddress(ip, 8001), if (ip in conhecidos) 2500 else 600) }
                    synchronized(achados) { achados.add(ip) }
                } catch (_: Exception) {
                }
                if (faltam.decrementAndGet() == 0) {
                    pool.shutdown()
                    ui.post {
                        val certo = conhecidos.firstOrNull { it in achados } ?: achados.singleOrNull()
                        when {
                            certo != null -> { guardar("https://$certo:8001", certo); mostrarJarvis(
                                "https://$certo:8001", "https://$certo:8001") }
                            achados.isEmpty() -> dizer("Não encontrei a Jarvis. Ela está aberta no PC? Pode ler o QR, " +
                                "ou abrir a porta da firewall: no PC, F1 › TELEMÓVEL.\n\n" + ajudaTailscale())
                            else -> dizer("Encontrei vários: ${achados.joinToString()} — escreva o certo em baixo.")
                        }
                    }
                }
            }
        }
    }

    private fun ajudaTailscale() = "Com o Tailscale: abra a app Tailscale, toque no nome do PC, copie o endereço " +
        "que começa por 100. e escreva-o em cima."

    private fun ipv4(cm: ConnectivityManager, rede: Network?): String? =
        cm.getLinkProperties(rede)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress

    /** v1.6: o endereço no Wi-Fi de casa. Com o Tailscale ligado a rede "ativa" é a VPN (100.x), e a app
     *  procurava lá o PC em vez de na rede de casa. */
    @Suppress("DEPRECATION")
    private fun ipLocal(): String? {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return null
        val rede = cm.allNetworks.firstOrNull { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        return ipv4(cm, rede)
    }

    private fun doTailscale(ip: String) = ip.startsWith("100.") && privado(ip)

    // ── a Jarvis (painel do PC) ────────────────────────────────────────────
    private fun privado(host: String?) = Rede.privado(host)

    /** v1.4: porque é que não chega ao PC? (dados móveis / VPN / PC fechado) */
    private fun motivoRede(): String {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return ""
        val c = cm.getNetworkCapabilities(cm.activeNetwork)
            ?: return "O telemóvel não tem rede. Ligue o Wi-Fi de casa."
        val wifi = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val sabeTailscale = ((prefs.getString("enderecos", "") ?: "") + "," + (prefs.getString("ultimo_ip", "") ?: ""))
            .split(",").any { doTailscale(it.trim()) }
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
            return if (doTailscale(ipv4(cm, cm.activeNetwork) ?: ""))
                       if (sabeTailscale) "O Tailscale está ligado aqui. Confirme que também está ligado no PC (mesma conta) e que a Jarvis está aberta."
                       else "O Tailscale está ligado, mas ainda não sei o endereço do PC. Toque em ⋮ › Mudar de PC. " + ajudaTailscale()
                   else "Há uma VPN ligada no telemóvel que não é o Tailscale: desligue-a. Para usar fora de casa, use o Tailscale no telemóvel e no PC (mesma conta)."
        if (!wifi)
            return "Está em dados móveis. Em casa: ligue o Wi-Fi. Fora de casa: ligue o Tailscale no telemóvel e no PC (mesma conta)."
        return "O PC não responde. A Jarvis está aberta no PC? O PC e o telemóvel estão no mesmo Wi-Fi?"
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun mostrarJarvis(abrir: String, base: String) {
        tentativas = 0
        val raiz = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#07101C")) }
        val w = WebView(this)
        web = w
        w.setBackgroundColor(Color.parseColor("#07101C"))
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            textZoom = 100          // v1.3: letra grande do Android não corta os botões
        }
        w.addJavascriptInterface(Ponte(), "JarvisApp")
        val lista = bases(base)
        var indice = 0
        w.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                ui.post {
                    val quer = request.resources.filter {
                        it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
                    }.toTypedArray()
                    if (quer.isEmpty()) { request.deny(); return@post }
                    if (temMicro()) request.grant(quer) else { pedidoMicro = request; pedirMicro() }
                }
            }
        }
        w.webViewClient = object : WebViewClient() {
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                // O certificado é feito pela própria Jarvis: aceito-o SÓ em endereços da rede de casa.
                if (privado(Uri.parse(error.url).host)) handler.proceed() else handler.cancel()
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                paginaDaJarvis = url != null && url.startsWith("http") && privado(Uri.parse(url).host)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (url != null && url.startsWith("http")) {
                    avisoCarregar?.visibility = View.GONE
                    paginaDaJarvis = privado(Uri.parse(url).host)
                    val atual = lista.getOrNull(indice)
                    if (atual != null && indice > 0) prefs.edit().putString("url", atual).apply()
                    if (atual != null) aprenderEnderecos(atual)
                    if (Uri.parse(url).path == "/" && emparelhado()) {
                        if (!prefs.getBoolean("preparado", false)) mostrarPreparar()
                        else if (ServicoVoz.eu == null && prefs.getBoolean("voz_ligada", true) && Acoes.appVisivel) ligarVoz(null)
                        ServicoVoz.eu?.tentarJa()
                    }
                }
            }

            /** O Android fecha a página para poupar memória: sem isto fechava a app toda, com a voz. */
            override fun onRenderProcessGone(view: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean {
                if (web === view) web = null
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                avisoCarregar?.apply { text = "A voz continua ligada. Toque para voltar a abrir a página."; visibility = View.VISIBLE
                    setOnClickListener { mostrarJarvis(base, base) } }
                return true
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (!req.isForMainFrame) return
                if (indice + 1 < lista.size) {           // v1.5: tenta o outro endereço do PC (ex.: Tailscale)
                    indice++
                    avisoCarregar?.text = "A tentar pelo outro caminho (${Uri.parse(lista[indice]).host})…"
                    view.loadUrl(lista[indice])
                    return
                }
                indice = 0
                avisoCarregar?.visibility = View.GONE
                tentativas++
                val html = "<html><body style='background:#07101C;color:#DDE3ED;font-family:sans-serif;" +
                    "text-align:center;padding-top:30%'><h2 style='color:#3FD0FF'>A Jarvis não responde</h2>" +
                    "<p>" + motivoRede() + "</p><p style='color:#5E6A7E'>" +
                    "A tentar outra vez… ($tentativas)</p></body></html>"
                view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                ui.postDelayed({ if (web === view) view.loadUrl(lista.getOrElse(0) { base }) }, 5000)
            }
        }
        raiz.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val aviso = TextView(this).apply {
            text = "A ligar à Jarvis no PC…"
            textSize = 16f
            setTextColor(Color.parseColor("#DDE3ED"))
            gravity = Gravity.CENTER
            setPadding(60, 0, 60, 0)
        }
        raiz.addView(aviso, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        avisoCarregar = aviso
        ui.postDelayed({
            if (avisoCarregar === aviso && aviso.visibility == View.VISIBLE)
                aviso.text = "Não consigo chegar ao PC.\n\n" + motivoRede() + "\n\nContinuo a tentar…"
        }, 9000)
        val menu = Button(this).apply {
            text = "⋮"
            textSize = 18f
            setTextColor(Color.parseColor("#3FD0FF"))
            setBackgroundColor(Color.parseColor("#3307101C"))
            setOnClickListener { v -> abrirMenu(v, base) }
        }
        raiz.addView(menu, FrameLayout.LayoutParams(110, 110, Gravity.BOTTOM or Gravity.START).apply {
            bottomMargin = 190
        })
        faixa = texto("", 14f, Color.parseColor("#07101C")).apply {
            setBackgroundColor(Color.parseColor("#FFB300"))
            gravity = Gravity.CENTER
            setPadding(24, 18, 24, 18)
            visibility = View.GONE
            setOnClickListener { mostrarPreparar() }
        }
        raiz.addView(faixa, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        setContentView(raiz)
        margens(raiz)
        pintarVoz()
        if (abrir != base) w.loadUrl(abrir)                // QR acabado de ler: entra já
        else Thread {                                       // v1.5: escolhe o caminho que responde já
            var achado = -1
            for ((i, b) in lista.withIndex()) {
                val u = Uri.parse(b)
                try {
                    Socket().use { so -> so.connect(InetSocketAddress(u.host, if (u.port > 0) u.port else 8001), 1800) }
                    achado = i; break
                } catch (_: Exception) { }
            }
            ui.post {
                if (web !== w) return@post
                indice = if (achado >= 0) achado else 0
                w.loadUrl(lista.getOrElse(indice) { base })
            }
        }.start()
        verAtualizacao(raiz, base)
    }

    // ── v1.2: aviso de nova versão (o PC diz qual é a última; o Android pede para instalar) ──
    private fun minhaVersao(): Long = try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (e: Exception) { 0L }

    private fun verAtualizacao(raiz: FrameLayout, base: String) {
        val host = Uri.parse(base).host ?: return
        Thread {
            val nova = try {
                val c = java.net.URL("http://$host:8000/app/versao").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 4000
                c.readTimeout = 4000
                val t = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                Regex("\"versionCode\"\\s*:\\s*(\\d+)").find(t)?.groupValues?.get(1)?.toLong() ?: 0L
            } catch (e: Exception) { 0L }
            if (nova > minhaVersao()) ui.post {
                val aviso = TextView(this).apply {
                    text = "⬆  Há uma versão nova da app — toque aqui para atualizar"
                    textSize = 14f
                    setTextColor(Color.parseColor("#07101C"))
                    setBackgroundColor(Color.parseColor("#3FD0FF"))
                    gravity = Gravity.CENTER
                    setPadding(24, 22, 24, 22)
                    setOnClickListener {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://$host:8000/app")))
                        } catch (e: Exception) { }
                        (parent as? ViewGroup)?.removeView(this)
                    }
                }
                raiz.addView(aviso, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
            }
        }.start()
    }

    private fun abrirMenu(ancora: View, base: String) {
        PopupMenu(this, ancora).apply {
            menu.add(0, 1, 0, "Recarregar")
            menu.add(0, 2, 1, "Ler QR de novo (emparelhar)")
            menu.add(0, 3, 2, "Mudar de PC / endereço")
            menu.add(0, 4, 3, "Voz e permissões")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> web?.loadUrl(base)
                    2 -> lerQr()
                    3 -> { prefs.edit().remove("url").apply(); mostrarInicio() }
                    4 -> mostrarPreparar()
                }
                true
            }
            show()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val w = web
        val url = prefs.getString("url", null)
        if (preparar != null && !url.isNullOrBlank()) { preparar = null; ServicoVoz.eu?.aTestar = false; mostrarJarvis(url, url) }
        else if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web?.destroy()
        super.onDestroy()
    }
}
