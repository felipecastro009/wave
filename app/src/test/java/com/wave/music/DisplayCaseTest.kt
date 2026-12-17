package com.wave.music

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayCaseTest {
    private val ptBr = Locale.forLanguageTag("pt-BR")

    @Test fun upperCaseBecomesTitleCase() {
        assertEquals("Podpah Podcast", "PODPAH PODCAST".displayCase(ptBr))
        assertEquals(
            "Beto Ribeiro - Crime, Comportamento e Mistério - Podcast",
            "BETO RIBEIRO - CRIME, COMPORTAMENTO E MISTÉRIO - PODCAST".displayCase(ptBr)
        )
        assertEquals("Contos da Vovó 2", "CONTOS DA VOVÓ 2".displayCase(ptBr))
    }

    @Test fun smallWordsStayLowerExceptFirst() {
        assertEquals("De Volta para o Futuro", "DE VOLTA PARA O FUTURO".displayCase(ptBr))
    }

    @Test fun mixedCaseAndShortLettersUnchanged() {
        assertEquals("Contos da Vovó", "Contos da Vovó".displayCase(ptBr))
        assertEquals("iFood News", "iFood News".displayCase(ptBr))
        assertEquals("U2", "U2".displayCase(ptBr))
        assertEquals("123", "123".displayCase(ptBr))
    }

    @Test fun otherLanguagesUseTheirOwnConnectorsOrJustCapitalise() {
        assertEquals("The Lord of the Rings", "THE LORD OF THE RINGS".displayCase(Locale.ENGLISH))
        assertEquals("El Señor de los Anillos", "EL SEÑOR DE LOS ANILLOS".displayCase(Locale.forLanguageTag("es")))
        assertEquals("Подкаст О Музыке", "ПОДКАСТ О МУЗЫКЕ".displayCase(Locale.forLanguageTag("ru")))
        assertEquals("音楽ポッドキャスト", "音楽ポッドキャスト".displayCase(Locale.JAPANESE))
    }
}
