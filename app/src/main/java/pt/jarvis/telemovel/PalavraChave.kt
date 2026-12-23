package pt.jarvis.telemovel

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.random.Random

/** Um modelo de IA pequeno: recebe e devolve números em linha. */
fun interface Modelo { fun correr(x: FloatArray): FloatArray }

/**
 * "Hey Jarvis", reconhecido no próprio telemóvel: nada sai daqui antes de o ouvir.
 * Mesmas contas que o openWakeWord (github.com/dscripka/openWakeWord): 80 ms de som → 8 linhas de
 * espectro → 1 resumo de 96 números; os últimos 16 resumos dão a certeza de 0 a 1.
 */
class PalavraChave(private val mel: Modelo, private val resumo: Modelo, private val jarvis: Modelo) {
    companion object {
        const val BLOCO = 1280                  // 80 ms a 16 kHz
        const val CRU = BLOCO + 480             // o espectro precisa de 30 ms do bloco anterior
        const val LINHAS = 76
        const val BANDAS = 32
        const val RESUMOS = 16
        const val TAM = 96
        const val LIMITE = 0.5f
    }

    private val cru = FloatArray(CRU)
    private val espectro = FloatArray(LINHAS * BANDAS) { 1f }
    private val resumos = FloatArray(RESUMOS * TAM)
    private val inicio: FloatArray

    init {                                      // começa como se tivesse ouvido ruído baixinho
        val r = Random(1)
        val ruido = ShortArray(BLOCO)
        repeat(RESUMOS + 10) {
            for (i in ruido.indices) ruido[i] = r.nextInt(-1000, 1000).toShort()
            ouvir(ruido)
        }
        inicio = resumos.copyOf()
        limpar()
    }

    fun limpar() {
        cru.fill(0f)
        espectro.fill(1f)
        inicio.copyInto(resumos)
    }

    /** Os últimos 5 resumos, para a voz aprendida (MinhaVoz). */
    fun ultimos(): FloatArray = resumos.copyOfRange(resumos.size - 5 * TAM, resumos.size)

    /** 1280 amostras; devolve a certeza de ter ouvido "Hey Jarvis". */
    fun ouvir(bloco: ShortArray): Float {
        cru.copyInto(cru, 0, BLOCO, CRU)
        for (i in 0 until BLOCO) cru[CRU - BLOCO + i] = bloco[i].toFloat()
        val novo = mel.correr(cru)
        val n = minOf(novo.size, espectro.size)
        espectro.copyInto(espectro, 0, n, espectro.size)
        for (i in 0 until n) espectro[espectro.size - n + i] = novo[novo.size - n + i] / 10f + 2f
        resumos.copyInto(resumos, 0, TAM, resumos.size)
        resumo.correr(espectro).copyInto(resumos, resumos.size - TAM, 0, TAM)
        return jarvis.correr(resumos)[0]
    }
}

private fun Context.modelo(nome: String, forma: IntArray, saida: Int): Modelo {
    val dados = assets.openFd(nome).use { f ->
        f.createInputStream().channel.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.declaredLength)
    }
    val it = Interpreter(dados, Interpreter.Options().setNumThreads(1))
    it.resizeInput(0, forma)
    it.allocateTensors()
    val entra = ByteBuffer.allocateDirect(4 * forma.reduce { a, b -> a * b }).order(ByteOrder.nativeOrder())
    val sai = ByteBuffer.allocateDirect(4 * saida).order(ByteOrder.nativeOrder())
    return Modelo { x ->
        entra.rewind(); entra.asFloatBuffer().put(x)
        sai.rewind(); it.run(entra, sai); sai.rewind()
        FloatArray(saida).also { o -> sai.asFloatBuffer().get(o) }
    }
}

/** Os modelos que vêm na app; null se este telemóvel não os conseguir correr. */
fun Context.palavraChave(): PalavraChave? = try {
    PalavraChave(modelo("melspectrogram.tflite", intArrayOf(1, PalavraChave.CRU), 8 * PalavraChave.BANDAS),
        modelo("embedding_model.tflite", intArrayOf(1, PalavraChave.LINHAS, PalavraChave.BANDAS, 1), PalavraChave.TAM),
        modelo("hey_jarvis_v0.1.tflite", intArrayOf(1, PalavraChave.RESUMOS, PalavraChave.TAM), 1))
} catch (e: Throwable) { android.util.Log.e("Jarvis", "Hey Jarvis indisponível", e); null }
