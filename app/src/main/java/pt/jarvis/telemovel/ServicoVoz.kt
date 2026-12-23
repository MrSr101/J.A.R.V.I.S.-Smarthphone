package pt.jarvis.telemovel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONObject
import java.util.concurrent.Executors

enum class Estado(val texto: String, val cor: Int) {
    DESLIGADA("sem ligação ao PC", Color.parseColor("#5E6A7E")),
    CHAMAR("à espera que a chame", Color.parseColor("#2A7FA0")),
    TOCAR("toque para falar", Color.parseColor("#2A7FA0")),
    OUVIR("a ouvir", Color.parseColor("#3FD0FF")),
    PENSAR("a pensar", Color.parseColor("#FFB300")),
    FALAR("a falar", Color.parseColor("#22C55E"))
}

/**
 * A Jarvis em 2.º plano: micro, voz e ordens continuam a funcionar com a app fechada ou o ecrã apagado,
 * com uma notificação sempre à vista enquanto o micro está em uso.
 *
 * Modos (prefs "modo"): sempre = ouve tudo, como no PC · hey = só depois de "Hey Jarvis" · toque = só quando toca.
 */
class ServicoVoz : Service(), LigacaoPC.Ouvinte {

    companion object {
        private const val HZ = 16000
        private const val BLOCO = 640           // 40 ms
        private const val CONVERSA_MS = 12_000L // depois de acordada, quanto espera por mais uma frase
        private const val CANAL = "voz"
        const val TOCAR = "tocar"
        const val DESLIGAR = "desligar"
        const val ACORDAR = "acordar"

        @Volatile var eu: ServicoVoz? = null
        /** A app à vista ouve daqui o que se passa (estado, texto). */
        @Volatile var aoMudar: (() -> Unit)? = null

        /** O que se diz para a acordar: só "Jarvis" depois de ela aprender a voz do senhor. */
        fun chamada(c: Context) = if (java.io.File(c.filesDir, VOZ).exists()) "«Jarvis»" else "«Hey Jarvis»"
        const val VOZ = "minha_voz.bin"
        const val A_LIGAR = "A ligar ao PC…"

        fun micro(c: Context) = c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        /** Só com a app à vista: o Android não deixa ligar o micro a partir do 2.º plano. */
        fun ligar(c: Context, acao: String? = null) {
            if (micro(c)) c.startForegroundService(Intent(c, ServicoVoz::class.java).setAction(acao))
        }
    }

    private val prefs by lazy { getSharedPreferences("jarvis", Context.MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())
    private val som by lazy { getSystemService(AudioManager::class.java) }
    private val trabalho = Executors.newSingleThreadExecutor()
    private lateinit var pc: LigacaoPC
    private lateinit var fala: Fala
    private lateinit var acoes: Acoes
    private var bola: Bolinha? = null

    @Volatile var estado = Estado.DESLIGADA
        private set
    @Volatile var porque = A_LIGAR
        private set
    @Volatile private var ligado = false
    @Volatile private var pensar = 0L           // até quando mostrar "a pensar"
    @Volatile private var ate = 0L              // acordada até
    @Volatile private var ignorar = 0L          // interrompida: o que ainda vinha a caminho não se toca (partia em duas a frase do senhor)
    @Volatile private var pcFala = false        // o PC ainda está a mandar voz: um buraco na rede não é o fim da fala
    @Volatile private var ultimoSom = 0L
    @Volatile private var acabarDepois = false  // pôs música: acaba a conversa quando se calar
    @Volatile private var vivo = true
    @Volatile private var cortar = false        // o senhor tocou para a calar
    @Volatile private var minhaVoz: MinhaVoz? = null
    @Volatile private var pedirLicao: ((String) -> Unit)? = null
    @Volatile private var pararLicao = false
    @Volatile private var porToque = false      // acordou por toque: o que vier a seguir é a voz dele
    @Volatile private var trocar = false        // abrir o micro outra vez, pelo outro caminho

    /** O teste do micro (ecrã "Voz e permissões") está à vista. */
    @Volatile var aTestar = false
    /** Volume de agora, já subido (0…1000 e tal), e se se percebe voz. */
    @Volatile var nivel = 0.0
        private set
    @Volatile var ouveVoz = false
        private set
    @Volatile private var semMicro = false
    @Volatile private var calado = false        // o Android está a dar silêncio em vez do micro

    private val modo get() = prefs.getString("modo", "toque") ?: "toque"
    private val agora get() = SystemClock.elapsedRealtime()

    private val foco by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(Fala.ATRIBUTOS).setOnAudioFocusChangeListener { }.build()
    }
    @Volatile private var temFoco = false

    private val rede = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { pc.tentarJa() }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CANAL, "Jarvis a ouvir", NotificationManager.IMPORTANCE_LOW))
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(1, notificacao(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(1, notificacao())
        } catch (e: Exception) {                // aberta pelo sistema em 2.º plano: o Android não deixa usar o micro
            vivo = false
            stopSelf()
            return
        }
        acoes = Acoes(this)
        fala = Fala()
        pc = LigacaoPC(this, this)
        eu = this
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(rede)
        Thread({ ouvir() }, "jarvis-micro").start()
        verBolinha()
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (!vivo) return START_NOT_STICKY
        when (i?.action) {
            TOCAR -> toque()
            ACORDAR -> acordar()
            DESLIGAR -> { prefs.edit().putBoolean("voz_ligada", false).apply(); stopSelf() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        vivo = false
        if (eu === this) {
            eu = null
            try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(rede) } catch (_: Exception) { }
            pc.fechar()
            fala.fechar()
            largarFoco()
            trabalho.shutdownNow()
        }
        bola?.tirar()
        bola = null
        aoMudar?.invoke()
        super.onDestroy()
    }

    // ── o que o senhor vê ──────────────────────────────────────────────────
    fun verBolinha() = ui.post {
        val quer = vivo && prefs.getBoolean("bolinha", true) && Settings.canDrawOverlays(this)
        if (quer && bola == null) bola = try {
            Bolinha(this, { toque() }, { abrirApp() }).also { it.mostrar(estado) }
        } catch (_: RuntimeException) { null }
        if (!quer) { bola?.tirar(); bola = null }
    }

    private fun abrirApp() = startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun notificacao(): Notification {
        fun accao(a: String, n: Int) = PendingIntent.getService(this, n, Intent(this, ServicoVoz::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE)
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CANAL).setSmallIcon(R.drawable.ic_frente).setColor(estado.cor)
            .setContentTitle("Jarvis: " + estado.texto).setContentText(when {
                !ligado -> porque
                estado == Estado.CHAMAR -> "Diga " + chamada(this)
                else -> ""
            })
            .setContentIntent(abrir).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .addAction(Notification.Action.Builder(null, if (estado == Estado.FALAR || estado == Estado.OUVIR) "Calar" else "Falar",
                accao(TOCAR, 1)).build())
            .addAction(Notification.Action.Builder(null, "Desligar", accao(DESLIGAR, 2)).build())
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    private fun mudar(e: Estado, forcar: Boolean = false) {
        if (e == estado && !forcar) return
        estado = e
        ui.post {
            if (!vivo) return@post
            getSystemService(NotificationManager::class.java).notify(1, notificacao())
            bola?.mostrar(estado)
            aoMudar?.invoke()
        }
    }

    // ── tocar: cala, ouve ou volta a esperar ───────────────────────────────
    fun toque() {
        if (!ligado) { recado("Ainda não o oiço: $porque"); pc.tentarJa(); return }
        when {
            fala.aTocar -> cortar = true        // o fio do micro trata disto, para não perder o que ele disser
            ate > agora -> { ate = 0; porToque = false; largarFoco() }
            else -> { acordar(); porToque = true }
        }
    }

    private fun recado(t: String) = ui.post { android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show() }

    /** O que falta para a Jarvis o ouvir; "" = nada. */
    fun falta(): String = when {
        semMicro -> "Não consigo abrir o microfone: outra app está a usá-lo?"
        calado -> "O Android está a calar o microfone. Feche a app que o está a usar, ou ligue \"Acesso ao microfone\" nas definições rápidas."
        !ligado -> porque
        else -> ""
    }

    /** O outro caminho do micro: em alguns telemóveis só um deles traz a voz com força. */
    fun trocarMicro() {
        prefs.edit().putBoolean("micro_simples", !prefs.getBoolean("micro_simples", false)).putFloat("voz_nivel", 0f)
            .remove("micro_ok").apply()
        trocar = true
    }

    fun acordar() {
        porToque = false
        pc.enviar(JSONObject().put("t", "chamou"))      // a conversa passa para aqui, mesmo que estivesse no PC
        acabarDepois = false
        ate = agora + CONVERSA_MS
        pedirFoco()
        try { ToneGenerator(AudioManager.STREAM_MUSIC, 45).let { t ->
            t.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
            ui.postDelayed({ t.release() }, 400)
        } } catch (_: RuntimeException) { }
    }

    fun tentarJa() { if (!ligado) pc.tentarJa() }

    /** A música baixa enquanto se fala e volta ao normal no fim. */
    private fun pedirFoco() { if (!temFoco) temFoco = som.requestAudioFocus(foco) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
    private fun largarFoco() { if (temFoco) { temFoco = false; som.abandonAudioFocusRequest(foco) } }

    // ── o que chega do PC ──────────────────────────────────────────────────
    override fun ligacao(ligado: Boolean, porque: String) {
        this.ligado = ligado
        this.porque = porque
        if (ligado) pc.enviar(JSONObject().put("t", "ola").put("versao", 11).put("mensagens", Avisos.autorizado(this)))
        else { pcFala = false; fala.parar(); ate = 0 }
        mudar(if (ligado) emEspera() else Estado.DESLIGADA, forcar = true)
    }

    override fun audio(pcm: ByteArray) {
        if (ignorar > agora) return
        pensar = 0
        if (!fala.aTocar) pedirFoco()
        fala.juntar(pcm)
    }

    override fun mensagem(d: JSONObject) {
        when (d.optString("t")) {
            "parar" -> { ignorar = 0; pcFala = false; fala.parar() }
            "estado" -> { pcFala = d.optString("estado") == "falar" && ignorar <= agora; if (d.optString("estado") == "pensar") pensar = agora + 60_000 else pensar = 0 }
            "aviso" -> recado(d.optString("texto"))
            "pedido" -> trabalho.execute {
                val acao = d.optString("acao")
                val r = acoes.executar(acao, d.optJSONObject("args") ?: JSONObject())
                if (acao == "musica" && r.optBoolean("ok")) acabarDepois = true
                pc.enviar(r.put("t", "resposta").put("id", d.optInt("id")))
            }
        }
    }

    // ── o micro ────────────────────────────────────────────────────────────
    private var haMusica = false
    private var verMusica = 0L

    /** Com música a tocar, "sempre" passa a pedir o "Hey Jarvis": senão respondia às letras. */
    private fun emEspera(): Estado {
        if (modo != "sempre") return if (modo == "hey") Estado.CHAMAR else Estado.TOCAR
        if (agora > verMusica) { verMusica = agora + 700; haMusica = som.isMusicActive && !fala.aTocar }
        return if (haMusica) Estado.CHAMAR else Estado.OUVIR
    }

    @SuppressLint("MissingPermission")
    private fun abrirMicro(): AudioRecord? = try {
        val min = AudioRecord.getMinBufferSize(HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioRecord.Builder().setAudioSource(
            if (prefs.getBoolean("micro_simples", false)) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(HZ).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(maxOf(min, BLOCO * 2 * 10))
            // sem isto, as mensagens de voz do WhatsApp e o Google ficavam mudos com a Jarvis ligada
            .apply { if (Build.VERSION.SDK_INT >= 30) setPrivacySensitive(false) }
            .build().also {
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(it.audioSessionId)?.enabled = true
                if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(it.audioSessionId)?.enabled = true
                it.startRecording()
            }
    } catch (_: Exception) { null }

    /** Aprende "Jarvis" na voz do senhor. dizer() recebe o que lhe pedir a seguir; "" = acabou bem. */
    fun ensinar(dizer: (String) -> Unit) { pararLicao = false; pedirLicao = dizer }
    fun pararDeEnsinar() { pararLicao = true }

    private fun ouvir() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val chamar by lazy { palavraChave() }   // só se for preciso: carregar os modelos demora e ocupa memória
        minhaVoz = try { MinhaVoz.ler(openFileInput(VOZ).use { it.readBytes() }) } catch (_: java.io.IOException) { null }
        var licao: Licao? = null
        val voz = Voz()
        val interrupcao = Interrupcao()
        val memoria = Memoria(38)               // 1,5 s
        var ganho = Ganho(prefs.getFloat("voz_nivel", 0f).toDouble())
        var trocas = 0
        var volta = 0
        var faltava = ""
        var provado = prefs.getBoolean("micro_ok", false)    // já o ouviu por este micro
        var ouviuToque = false
        val bloco = ShortArray(BLOCO)
        val par = ShortArray(PalavraChave.BLOCO)
        var aEnsinar: ((String) -> Unit)? = null
        var meio = false                        // já há 40 ms à espera de outros 40 para a palavra-chave
        var atento = 0L                         // só faz as contas da palavra-chave quando há som (bateria)
        var aEnviar = false
        var tocava = false
        var micro: AudioRecord? = null

        fun mandar(b: ShortArray, antes: Int) {
            if (!aEnviar) { aEnviar = true; memoria.tirar(antes).forEach { pc.audio(it) } } else pc.audio(b)
        }
        fun calou() { if (aEnviar) { aEnviar = false; pc.enviar(JSONObject().put("t", "fim")) } }

        while (vivo) {
            if (trocar) { trocar = false; micro?.release(); micro = null; ganho = Ganho(); provado = false }
            if (micro == null) {
                micro = abrirMicro()
                semMicro = micro == null
                if (micro == null) { Thread.sleep(2000); continue }
            }
            val n = micro.read(bloco, 0, BLOCO)
            if (n < BLOCO) {                    // outra app ficou com o micro (chamada…): volta a abrir
                micro.release(); micro = null
                Thread.sleep(500)
                continue
            }
            val cru = volume(bloco)
            val soa = fala.aTocar
            if (soa) ultimoSom = agora
            val aTocar = soa || (pcFala && agora - ultimoSom < 1500)
            if (!aTocar) ganho.aprender(cru, licao != null || aTestar || (porToque && ate > agora))
            val b = ganho.subir(bloco)
            val v = cru * ganho.vezes
            nivel = v
            val aFalar = !aTocar && voz.bloco(v) { periodicidade(b) > E_VOZ }
            ouveVoz = aFalar && voz.forte
            if (aFalar && !provado && (porToque || aTestar || licao != null)) { provado = true; prefs.edit().putBoolean("micro_ok", true).apply() }
            if (porToque && ligado && !aTocar) {
                if (aFalar) ouviuToque = true
                else if (ate <= agora) {        // tocou, e em 12 s não se ouviu nada
                    if (!ouviuToque && !provado) { trocarMicro(); recado("Não o ouvi. Troquei de microfone: toque e fale outra vez.") }
                    else if (!ouviuToque) recado("Não o ouvi. Veja o teste do micro em ⋮ › Voz e permissões.")
                    porToque = false
                    ouviuToque = false
                }
            }
            if (++volta % 25 == 0) {            // de segundo a segundo
                calado = Build.VERSION.SDK_INT >= 29 && micro.activeRecordingConfiguration?.isClientSilenced == true
                if (ganho.nivel > 0) prefs.edit().putFloat("voz_nivel", ganho.nivel.toFloat()).apply()
                if (falta() != faltava) { faltava = falta(); ui.post { aoMudar?.invoke() } }
            }
            pedirLicao?.let { dizer ->
                pedirLicao = null
                calou()
                val c = chamar
                if (c == null) dizer("Este telemóvel não consegue reconhecer a palavra.")
                else licao = Licao(c, { MinhaVoz.outras(assets.open("outras_vozes.bin").use { it.readBytes() }) }) { t -> ui.post { dizer(t) } }
                aEnsinar = dizer
                trocas = 0
            }
            licao?.let { l ->
                if (pararLicao) { licao = null; chamar?.limpar() }
                else if (l.bloco(b, v)) {
                    licao = null
                    chamar?.limpar()
                    minhaVoz = l.resultado
                    openFileOutput(VOZ, MODE_PRIVATE).use { it.write(l.resultado!!.guardar()) }
                    ui.post { aEnsinar?.invoke("") }
                    mudar(estado, forcar = true)
                }
            }
            licao?.let { l ->
                if (l.semVoz < 25 * 7 || l.semVoz % (25 * 7) != 0) return@let
                if (falta().isNotEmpty() && (semMicro || calado)) ui.post { aEnsinar?.invoke(falta()) }
                else if (trocas++ < 2) {
                    trocarMicro()
                    ui.post { aEnsinar?.invoke("Ainda não o oiço. Troquei de microfone: diga «Jarvis» outra vez, perto do telemóvel.") }
                } else ui.post { aEnsinar?.invoke("Não me chega som nenhum. Experimente reiniciar o telemóvel, sem auscultadores Bluetooth ligados.") }
            }
            if (licao != null) continue
            memoria.juntar(b)
            if (aTocar) {
                if (!tocava) { tocava = true; interrupcao.recomecar(); calou(); mudar(Estado.FALAR) }
                val porVoz = prefs.getBoolean("interromper", true) && interrupcao.bloco(volumeDaVoz(b, v), fala.aSoar(), voz.silencio,
                    (ganho.nivel * ganho.vezes * .3).coerceIn(260.0, 900.0))
                if (porVoz || cortar) {
                    ignorar = agora + 1500      // o PC responde "parar" quando deixar de mandar
                    pcFala = false
                    fala.parar()
                    pc.enviar(JSONObject().put("t", "interromper"))
                    ate = agora + CONVERSA_MS
                    acabarDepois = false
                    if (porVoz) { voz.jaFala(); mandar(b, 14) }   // o que ele já disse ao interromper (~0,5 s)
                    cortar = false
                }
                continue
            }
            cortar = false
            if (tocava) {                       // acabou de falar
                tocava = false
                if (!aEnviar) memoria.tirar()   // o que está na memória é a voz dela
                if (acabarDepois) { acabarDepois = false; ate = 0 }
                else if (modo != "sempre" || ate > agora) ate = agora + CONVERSA_MS
                if (ate == 0L || modo == "sempre") largarFoco()
            }
            if (!ligado) { aEnviar = false; continue }
            val espera = emEspera()
            val acordada = ate > agora
            if (acordada && (aFalar || pensar > agora)) ate = agora + CONVERSA_MS
            if (acordada || espera == Estado.OUVIR) {
                if (aFalar) mandar(b, 18) else calou()
                mudar(if (pensar > agora) Estado.PENSAR else Estado.OUVIR)
                meio = false
                continue
            }
            // à espera de ser chamada: nada sai do telemóvel
            if (temFoco) largarFoco()
            calou()
            mudar(espera)
            if (espera != Estado.CHAMAR) continue
            val c = chamar ?: continue
            if (aFalar) {
                if (atento < agora) {           // começa 1,2 s atrás: a palavra precisa do silêncio que a antecede
                    c.limpar(); minhaVoz?.limpar(); meio = false
                    for (p in memoria.ver(31).dropLast(1).chunked(2)) if (p.size == 2) {
                        p[0].copyInto(par); p[1].copyInto(par, BLOCO)
                        c.ouvir(par); minhaVoz?.ouvir(c.ultimos())
                    }
                }
                atento = agora + 1500
            }
            if (atento < agora) continue
            b.copyInto(par, if (meio) BLOCO else 0)
            meio = !meio
            if (meio) continue
            val hey = c.ouvir(par) > PalavraChave.LIMITE
            if (hey || (minhaVoz?.ouvir(c.ultimos()) ?: 0.0) > MinhaVoz.LIMITE) {
                c.limpar()
                atento = 0
                acordar()
                mandar(b, 38)                   // com o "Hey Jarvis" incluído, para o resto da frase ir atrás
            }
        }
        micro?.release()
    }
}
