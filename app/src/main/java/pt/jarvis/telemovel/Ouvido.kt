package pt.jarvis.telemovel

import kotlin.math.max
import kotlin.math.sqrt

/** Volume (RMS) de um bloco de som. */
fun volume(b: ShortArray, n: Int = b.size): Double {
    if (n == 0) return 0.0
    var s = 0.0
    for (i in 0 until n) s += b[i].toDouble() * b[i]
    return sqrt(s / n)
}

/** Há alguém a falar? Compara o volume com o silêncio desta sala (o mínimo dos últimos 8 s). Blocos de 40 ms. */
class Voz(private val calarMs: Int = 1000) {
    private val minimos = DoubleArray(8) { 80.0 }
    private var i = 0
    private var n = 0
    private var fortes = 0
    private var calado = 0
    var aFalar = false
        private set

    val silencio: Double get() = minimos.min().coerceIn(8.0, 1500.0)

    fun bloco(v: Double): Boolean {
        if (n == 0) minimos[i] = v else minimos[i] = minOf(minimos[i], v)
        if (++n >= 25) { n = 0; i = (i + 1) % minimos.size }
        if (v > max(silencio * 3.0, 140.0)) { fortes++; calado = 0 } else { fortes = 0; calado += 40 }
        if (!aFalar && fortes >= 2) aFalar = true
        if (aFalar && calado >= calarMs) aFalar = false
        return aFalar
    }
}

/**
 * O senhor falou por cima da Jarvis? O micro ouve também o altifalante, por isso aprende quanto do som que
 * está a tocar volta ao micro neste telemóvel e só acredita no que passa bem acima disso, durante ~0,25 s.
 */
class Interrupcao {
    private var retorno = -1.0                  // quanto do que toca volta ao micro
    private var aquecer = 0
    private var pontos = 0.0

    fun recomecar() { pontos = 0.0 }

    /** v = volume do micro; tocado = volume do que o altifalante está a dar agora; silencio = o da sala. */
    fun bloco(v: Double, tocado: Double, silencio: Double): Boolean {
        val r = v / max(tocado, 200.0)
        if (aquecer < 12) {                     // primeira fala de todas: só aprende
            if (tocado > 200.0) { aquecer++; retorno = if (retorno < 0) r else max(retorno * 0.9, r) }
            return false
        }
        val limite = max(max(260.0, silencio * 3.5), retorno * max(tocado, 200.0) * 1.6)
        if (v >= limite) pontos += 1.0 else {
            pontos = max(0.0, pontos - 0.5)
            retorno += (r - retorno) * (if (r > retorno) 0.12 else 0.02)    // aprende mais depressa que faz eco
        }
        if (pontos < 6.0) return false
        pontos = 0.0
        return true
    }
}

/** Os últimos blocos ouvidos, para não perder o princípio da frase. */
class Memoria(private val max: Int) {
    private val fila = ArrayDeque<ShortArray>()
    fun juntar(b: ShortArray) { fila.addLast(b); while (fila.size > max) fila.removeFirst() }
    fun ver(quantos: Int): List<ShortArray> = fila.takeLast(quantos)
    fun tirar(quantos: Int = max): List<ShortArray> = fila.takeLast(quantos).also { fila.clear() }
}
