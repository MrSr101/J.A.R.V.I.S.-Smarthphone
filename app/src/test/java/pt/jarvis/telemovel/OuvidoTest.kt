package pt.jarvis.telemovel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Fala imitada: sílabas de 200 ms com pausas entre palavras. */
private fun fala(segundos: Double, forca: Double, hz: Double, semente: Int): ShortArray {
    val r = Random(semente)
    val o = ShortArray((segundos * 16000).toInt())
    var i = 0
    while (i < o.size) {
        val n = 3200
        val alto = if (r.nextInt(6) == 0) 0.03 else 0.5 + r.nextDouble() * 0.5
        for (k in 0 until n) if (i + k < o.size) {
            val t = (i + k) / 16000.0
            val s = sin(2 * PI * hz * t) + .6 * sin(2 * PI * hz * 3 * t) + .4 * sin(2 * PI * hz * 7 * t)
            o[i + k] = (s * forca * alto * sin(PI * k / n)).toInt().coerceIn(-32000, 32000).toShort()
        }
        i += n
    }
    return o
}
private fun ruido(n: Int, forca: Int, semente: Int) = Random(semente).let { r -> ShortArray(n) { r.nextInt(-forca, forca + 1).toShort() } }
private fun ShortArray.blocos() = (0 until size / 640).map { copyOfRange(it * 640, it * 640 + 640) }

class OuvidoTest {
    @Test fun `ouve quem fala e nao o ruido da sala`() {
        for (chao in listOf(5, 60, 250)) {
            val voz = Voz()
            assertFalse("ruído $chao", ruido(16000 * 10, chao, 1).blocos().any { voz.bloco(volume(it)) })
            val sala = ruido(48000, chao, 4)
            val f = fala(3.0, 3000.0, 140.0, 2).let { a -> ShortArray(a.size) { k -> (a[k] + sala[k]).toShort() } }
            val ouvidos = f.blocos().count { voz.bloco(volume(it)) }
            assertTrue("ruído $chao: só ouviu $ouvidos de 75", ouvidos > 60)
            val depois = ruido(16000 * 3, chao, 3).blocos().map { voz.bloco(volume(it)) }
            assertTrue("ruído $chao: cortou logo", depois.first())                          // espera pelo fim da frase…
            assertFalse("ruído $chao: não se calou", depois[27])                             // …e cala-se ao fim de 1 s
        }
    }

    @Test fun `interrompe com a voz e nao com o eco`() {
        for (eco in listOf(0.0, 0.02, 0.15, 0.4)) {             // auscultadores … altifalante no máximo sem cancelamento de eco
            val i = Interrupcao()
            val dela = fala(20.0, 9000.0, 210.0, 7).blocos()
            val sala = ruido(16000 * 20, 25, 8).blocos()
            fun tocado(k: Int) = (maxOf(0, k - 7)..k).maxOf { volume(dela[it]) }
            fun micro(k: Int, eu: ShortArray?) = ShortArray(640) { s ->
                (dela[maxOf(0, k - 2)][s] * eco + sala[k][s] + (eu?.get(s) ?: 0)).toInt().coerceIn(-32000, 32000).toShort() }
            var falsas = 0
            for (k in 0 until 300) if (micro(k, null).let { m -> i.bloco(volumeDaVoz(m, volume(m)), tocado(k), 20.0) }) falsas++
            assertEquals("eco $eco cortou-se a si própria", 0, falsas)
            val eu = fala(4.0, 6000.0, 120.0, 9).blocos()
            val quando = (300 until 400).firstOrNull { k -> micro(k, eu[k - 300]).let { m -> i.bloco(volumeDaVoz(m, volume(m)), tocado(k), 20.0) } }
            assertTrue("eco $eco: não ouviu", quando != null)
            assertTrue("eco $eco: demorou ${(quando!! - 300) * 40} ms", quando - 300 < (if (eco < 0.3) 25 else 90))
        }
    }

    @Test fun `a memoria guarda o principio da frase`() {
        val m = Memoria(5)
        repeat(9) { m.juntar(ShortArray(1) { _ -> it.toShort() }) }
        assertEquals(listOf(6, 7, 8), m.tirar(3).map { it[0].toInt() })
        assertTrue(m.tirar().isEmpty())
    }

    @Test fun `ouve num telemovel com o micro baixo`() {
        val sala = ruido(16000 * 6, 5, 4)
        val baixo = fala(6.0, 160.0, 140.0, 2).let { a -> ShortArray(a.size) { k -> (a[k] + sala[k]).toShort() } }.blocos()
        val surda = Voz()
        assertTrue("a falha já não se repete aqui", baixo.count { surda.bloco(volume(it)) } < 20)
        val g = Ganho()
        val voz = Voz()
        ruido(16000 * 3, 5, 9).blocos().forEach { voz.bloco(volume(it)); g.aprender(volume(it), true) }
        assertEquals("aprendeu com o silêncio", 1.0, g.vezes, 0.0)
        val ouvidos = baixo.count { b -> g.aprender(volume(b), true); voz.bloco(volume(g.subir(b))) }
        assertTrue("só ouviu $ouvidos de 150", ouvidos > 125)
        assertTrue("subiu ${g.vezes}", g.vezes in 3.0..12.0)
        assertFalse("o silêncio passou a voz", ruido(16000 * 6, 5, 6).blocos().map { voz.bloco(volume(g.subir(it))) }.drop(30).any { it })
    }

    @Test fun `num telemovel normal fica tudo como estava`() {
        val g = Ganho()
        fala(4.0, 3000.0, 140.0, 2).blocos().forEach { g.aprender(volume(it), true) }
        assertEquals(1.0, g.vezes, 0.0)
        val tv = Ganho()
        fala(4.0, 160.0, 140.0, 2).blocos().forEach { tv.aprender(volume(it), false) }
        assertEquals("subiu a televisão", 1.0, tv.vezes, 0.0)
        val enganado = Ganho(60.0)
        fala(3.0, 3000.0, 140.0, 2).blocos().forEach { enganado.aprender(volume(it), false) }
        assertEquals("não corrigiu", 1.0, enganado.vezes, 0.0)
    }

    /** Teclas, pancada, sopro e roupa, uns a seguir aos outros. */
    private fun barulhos(n: Int): ShortArray {
        val r = java.util.Random(5)
        val o = DoubleArray(n)
        fun junta(de: Int, quanto: Int, forca: (Int) -> Double) { for (k in 0 until quanto) if (de + k < n) o[de + k] += r.nextGaussian() * forca(k) }
        for (s in 0 until n step 64000) {
            for (t in 0 until 8) junta(s + t * 2000, 480) { k -> 9000 * kotlin.math.exp(-k / 130.0) }
            junta(s + 20000, 4800) { k -> 6000 * kotlin.math.exp(-k / 1000.0) }
            junta(s + 30000, 14000) { k -> 2500 * sin(PI * k / 14000) }
            junta(s + 48000, 12000) { k -> if (k / 640 % 3 == 0) 3500.0 else 300.0 }
        }
        return ShortArray(n) { o[it].toInt().coerceIn(-32000, 32000).toShort() }
    }

    @Test fun `barulhos nao a calam nem abrem a conversa`() {
        val sons = barulhos(16000 * 40).blocos()
        val voz = Voz()
        assertEquals("abriu a conversa", 0, sons.count { b -> voz.bloco(volume(b)) { periodicidade(b) > E_VOZ } })
        assertTrue("sem o teste da voz abria", Voz().let { v -> sons.count { v.bloco(volume(it)) } } > 200)
        for (eco in listOf(0.0, 0.05, 0.3)) {
            val i = Interrupcao()
            val dela = fala(40.0, 9000.0, 210.0, 7).blocos()
            val cortes = sons.indices.count { k ->
                val m = ShortArray(640) { s -> (dela[k][s] * eco + sons[k][s]).toInt().coerceIn(-32000, 32000).toShort() }
                i.bloco(volumeDaVoz(m, volume(m)), (maxOf(0, k - 7)..k).maxOf { volume(dela[it]) }, 20.0)
            }
            assertTrue("eco $eco: $cortes cortes em 40 s", cortes <= 1)
        }
    }
}
