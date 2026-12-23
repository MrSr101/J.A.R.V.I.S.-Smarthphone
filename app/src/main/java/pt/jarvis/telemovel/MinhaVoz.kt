package pt.jarvis.telemovel

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.sqrt

private const val JANELA = 5 * PalavraChave.TAM      // os últimos 5 resumos: o que se ouviu no último segundo
private fun certo(x: Double) = 1.0 / (1.0 + exp(-x.coerceIn(-30.0, 30.0)))

/** "Jarvis" dito pelo senhor, aprendido com 5 exemplos: uma conta simples sobre os resumos da PalavraChave. */
class MinhaVoz(private val pesos: FloatArray) {
    private var anterior = 0.0

    fun limpar() { anterior = 0.0 }

    /** Certeza de 0 a 1, na média de dois blocos seguidos para um estalo não chegar. */
    fun ouvir(ultimos: FloatArray): Double {
        var s = pesos[JANELA].toDouble()
        for (i in 0 until JANELA) s += pesos[i] * ultimos[i]
        val agora = certo(s)
        return ((agora + anterior) / 2).also { anterior = agora }
    }

    fun guardar(): ByteArray = ByteBuffer.allocate(pesos.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(pesos) }.array()

    companion object {
        const val LIMITE = 0.85

        fun ler(b: ByteArray): MinhaVoz? = if (b.size != (JANELA + 1) * 4) null
            else MinhaVoz(FloatArray(JANELA + 1).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) })

        /** Frases de muitas outras pessoas (assets/outras_vozes.bin): o que "Jarvis" não é. */
        fun outras(b: ByteArray): List<FloatArray> {
            val d = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            return List(d.int) { FloatArray(d.int * PalavraChave.TAM) { d.get() / 2f } }
                .flatMap { f -> (0..(f.size - JANELA) / PalavraChave.TAM).map { f.copyOfRange(it * PalavraChave.TAM, it * PalavraChave.TAM + JANELA) } }
        }

        /** Regressão logística. sim = "Jarvis"; dele = o senhor a dizer outras coisas na mesma sala. */
        fun treinar(sim: List<FloatArray>, dele: List<FloatArray>, outras: List<FloatArray>): MinhaVoz {
            val x = sim + outras + dele
            val peso = DoubleArray(x.size) { if (it < sim.size) .4 / sim.size else if (it < sim.size + outras.size) .35 / outras.size else .25 / dele.size }
            val media = DoubleArray(JANELA)
            val desvio = DoubleArray(JANELA)
            for (v in x) for (i in 0 until JANELA) media[i] += v[i].toDouble() / x.size
            for (v in x) for (i in 0 until JANELA) (v[i] - media[i]).let { desvio[i] += it * it / x.size }
            for (i in 0 until JANELA) desvio[i] = sqrt(desvio[i]) + 0.01
            val z = x.map { v -> FloatArray(JANELA) { ((v[it] - media[it]) / desvio[it]).toFloat() } }
            val w = DoubleArray(JANELA)
            var b = 0.0
            val g = DoubleArray(JANELA)
            repeat(250) {
                g.fill(0.0)
                var gb = 0.0
                for ((k, v) in z.withIndex()) {
                    var s = b
                    for (i in 0 until JANELA) s += w[i] * v[i]
                    val e = (certo(s) - if (k < sim.size) 1.0 else 0.0) * peso[k]
                    gb += e
                    for (i in 0 until JANELA) g[i] += e * v[i]
                }
                for (i in 0 until JANELA) w[i] -= .3 * (g[i] + 1e-3 * w[i])
                b -= .3 * gb
            }
            return MinhaVoz(FloatArray(JANELA + 1) { i ->
                if (i < JANELA) (w[i] / desvio[i]).toFloat() else (b - (0 until JANELA).sumOf { w[it] * media[it] / desvio[it] }).toFloat() })
        }
    }
}

/** A lição: 5 vezes "Jarvis" e uma frase lida em voz alta. Recebe o micro em blocos de 40 ms. */
class Licao(private val chamar: PalavraChave, private val outras: () -> List<FloatArray>, private val dizer: (String) -> Unit) {
    companion object {
        const val VEZES = 5
        const val FRASE = "Olá, sou eu. Hoje vou ao mercado comprar fruta, já falei com a Joana, e amanhã de manhã levo a mota à garagem antes das aulas."
    }

    var resultado: MinhaVoz? = null
        private set
    private val sim = mutableListOf<FloatArray>()
    private val dele = mutableListOf<FloatArray>()
    private val janelas = mutableListOf<FloatArray>()
    private val volumes = mutableListOf<Double>()
    private val par = ShortArray(PalavraChave.BLOCO)
    private var voz = Voz(500)
    private var falou = 0
    private var calado = 0
    private var ditas = 0
    /** Há quanto tempo (blocos de 40 ms) se espera pela primeira palavra sem ouvir nada. */
    var semVoz = 0
        private set

    init { chamar.limpar(); dizer("Diga «Jarvis».  (1 de $VEZES)") }

    private fun recomecar() { janelas.clear(); volumes.clear(); falou = 0; chamar.limpar() }

    /** true quando acabou. */
    fun bloco(b: ShortArray, v: Double): Boolean {
        b.copyInto(par, if (volumes.size % 2 == 0) 0 else b.size)
        volumes.add(v)
        if (volumes.size % 2 == 0) { chamar.ouvir(par); janelas.add(chamar.ultimos()) }
        val fala = voz.bloco(v)
        if (fala) { falou++; calado = 0; return ditas == VEZES && falou > 25 * 20 && acabar() }
        if (falou == 0) { if (ditas == 0) semVoz++; return false }
        semVoz = 0
        if (ditas < VEZES) palavra()
        else if (falou > 25 * 5) return acabar()          // as pausas nas vírgulas não estragam a leitura
        else if (++calado == 25 * 4) dizer("Continue a ler:\n\n«$FRASE»")
        return false
    }

    private fun palavra() {
        val alto = volumes.max()
        val fim = volumes.indexOfLast { it > alto * .12 }
        val inicio = (fim downTo 0).firstOrNull { k -> (k downTo maxOf(0, k - 7)).all { volumes[it] <= alto * .12 } } ?: 0
        val ms = (fim - inicio) * 40
        val j = fim / 2
        if (alto < 350) dizer("Mais alto, por favor.\nDiga «Jarvis».  (${ditas + 1} de $VEZES)")
        else if (ms !in 200..1500 || j + 3 >= janelas.size) dizer("Só a palavra «Jarvis», e depois uma pausa.  (${ditas + 1} de $VEZES)")
        else {
            sim += janelas.subList(j, j + 4)
            if (j - 7 > 10) dele += janelas.subList(maxOf(10, j - 40), j - 7)
            ditas++
            dizer(if (ditas < VEZES) "Outra vez: «Jarvis».  (${ditas + 1} de $VEZES)" else "Agora leia em voz alta:\n\n«$FRASE»")
        }
        recomecar()
    }

    private fun acabar(): Boolean {
        dizer("A aprender…")
        dele += janelas.drop(10)
        resultado = MinhaVoz.treinar(sim, dele, outras())
        return true
    }
}
