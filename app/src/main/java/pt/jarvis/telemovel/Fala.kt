package pt.jarvis.telemovel

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Toca a voz da Jarvis que chega do PC (PCM 16 bits, 24 kHz) e pára no instante em que lhe pedem. */
class Fala {
    companion object {
        private const val HZ = 24000
        private const val FATIA = 2400          // 50 ms
        val ATRIBUTOS: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }

    private val pista = AudioTrack.Builder()
        .setAudioAttributes(ATRIBUTOS)
        .setAudioFormat(AudioFormat.Builder().setSampleRate(HZ).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(maxOf(HZ / 2,     // 250 ms
            AudioTrack.getMinBufferSize(HZ, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
        .setTransferMode(AudioTrack.MODE_STREAM).build()
        // uma resposta curta ("Sim.") não enche a memória do som: sem isto podia ficar à espera de mais
        .also { if (Build.VERSION.SDK_INT >= 31) it.setStartThresholdInFrames(FATIA / 2) }
    private val fila = LinkedBlockingQueue<ByteArray>()
    private val volumes = ArrayDeque<Pair<Int, Double>>()       // (fim da fatia em amostras, volume)
    private val tranca = Any()
    @Volatile private var vez = 0
    @Volatile private var escritas = 0
    @Volatile private var viva = true

    private val fio = Thread({ correr() }, "jarvis-fala").apply { start() }

    @Volatile private var aJuntar = false
    val aTocar: Boolean get() = aJuntar || fila.isNotEmpty() || escritas - pista.playbackHeadPosition > 0

    fun juntar(pcm: ByteArray) { fila.offer(pcm) }

    fun parar() = synchronized(tranca) {
        vez++
        fila.clear()
        volumes.clear()
        try { pista.pause(); pista.flush() } catch (_: IllegalStateException) { }
        escritas = 0
    }

    /** O volume mais alto que o altifalante deu nos últimos 300 ms (é o eco que o micro pode estar a ouvir). */
    fun aSoar(): Double = synchronized(tranca) {
        val agora = pista.playbackHeadPosition
        while (volumes.size > 1 && volumes.first().first < agora - HZ * 3 / 10) volumes.removeFirst()
        volumes.filter { it.first <= agora + FATIA }.maxOfOrNull { it.second } ?: 0.0
    }

    private fun correr() {
        while (viva) {
            val b = try { fila.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null } ?: continue
            val minha = vez
            if (escritas - pista.playbackHeadPosition <= 0) {   // vai começar: junta 0,3 s, para a rede poder falhar sem se ouvir
                aJuntar = true
                val ate = SystemClock.elapsedRealtime() + 350
                while (minha == vez && viva && b.size + fila.sumOf { it.size } < HZ * 6 / 10 && SystemClock.elapsedRealtime() < ate) Thread.sleep(15)
            }
            var i = 0
            while (i < b.size && minha == vez && viva) {
                val n = minOf(FATIA, b.size - i)
                synchronized(tranca) {
                    if (minha != vez) return@synchronized
                    if (pista.playState != AudioTrack.PLAYSTATE_PLAYING) pista.play()
                    val amostras = ShortArray(n / 2) { k -> ((b[i + 2 * k + 1].toInt() shl 8) or (b[i + 2 * k].toInt() and 255)).toShort() }
                    volumes.addLast(escritas + n / 2 to volume(amostras))
                }
                // fora da tranca: write() espera que haja lugar, e parar() não pode esperar por ele
                val foi = if (minha == vez) pista.write(b, i, n) else 0
                synchronized(tranca) { if (minha == vez && foi > 0) escritas += foi / 2 }
                aJuntar = false
                if (foi <= 0) break
                i += foi
            }
            aJuntar = false
        }
    }

    fun fechar() {
        viva = false
        parar()
        fio.interrupt()
        try { fio.join(500) } catch (_: InterruptedException) { }
        pista.release()
    }
}
