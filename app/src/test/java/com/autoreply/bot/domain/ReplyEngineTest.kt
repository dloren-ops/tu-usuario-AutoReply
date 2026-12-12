package com.autoreply.bot.domain

import com.autoreply.bot.domain.model.AutoReplySettings
import com.autoreply.bot.domain.model.GroupCategory
import com.autoreply.bot.domain.model.MatchType
import com.autoreply.bot.domain.model.ReplyFrequency
import com.autoreply.bot.domain.model.ReplyScope
import com.autoreply.bot.domain.model.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyEngineTest {

    private val settings = AutoReplySettings(awayMessageEnabled = true, awayMessage = "Ausente")

    @Test
    fun devuelveTodasLasReglasQueCoincidenEnOrden() {
        val r1 = Rule(id = 1, keyword = "", response = "A", matchType = MatchType.ANY)
        val r2 = Rule(id = 2, keyword = "precio", response = "B")
        val out = ReplyEngine.candidates("el precio?", listOf(r1, r2), settings, isGroup = false)
        assertEquals(listOf(r1, r2), out.map { it.rule })
    }

    @Test
    fun ausenciaSoloSiNingunaReglaCoincide() {
        val r = Rule(id = 1, keyword = "precio", response = "B")
        assertEquals(listOf<Rule?>(r), ReplyEngine.candidates("precio", listOf(r), settings, false).map { it.rule })
        val away = ReplyEngine.candidates("hola", listOf(r), settings, false)
        assertEquals(1, away.size)
        assertNull(away[0].rule)
        assertEquals("Ausente", away[0].text)
    }

    @Test
    fun respetaAlcanceYFiltroDeGrupos() {
        val soloGrupos = Rule(id = 1, keyword = "", response = "G", matchType = MatchType.ANY, scope = ReplyScope.GROUPS_ONLY)
        val grupo5 = Rule(id = 2, keyword = "", response = "5", matchType = MatchType.ANY, allowedGroupIds = setOf(5L))
        val s = settings.copy(awayMessageEnabled = false)
        assertTrue(ReplyEngine.candidates("x", listOf(soloGrupos), s, isGroup = false).isEmpty())
        assertEquals(1, ReplyEngine.candidates("x", listOf(soloGrupos), s, isGroup = true).size)
        assertTrue(ReplyEngine.candidates("x", listOf(grupo5), s, isGroup = true, groupId = 6).isEmpty())
        assertEquals(1, ReplyEngine.candidates("x", listOf(grupo5), s, isGroup = true, groupId = 5).size)
    }

    @Test
    fun laOpcionViejaSiempreSeLeeComoCadaXHoras() {
        assertEquals(ReplyFrequency.EVERY_HOURS, ReplyFrequency.fromStored("ALWAYS"))
        assertEquals(ReplyFrequency.EVERY_HOURS, ReplyFrequency.fromStored(null))
        assertEquals(ReplyFrequency.ONCE, ReplyFrequency.fromStored("ONCE"))
        assertEquals(ReplyFrequency.EVERY_HOURS, ReplyFrequency.fromStored("EVERY_HOURS"))
    }

    @Test
    fun gruposNoEnviarNuncaRecibenNada() {
        val todo = Rule(id = 1, keyword = "", response = "R", matchType = MatchType.ANY)
        val out = ReplyEngine.candidates("hola", listOf(todo), settings, isGroup = true, groupId = 3,
            groupCategory = GroupCategory.DO_NOT_SEND)
        assertTrue("ni reglas ni ausencia", out.isEmpty())
        // En un chat individual la categoria no aplica.
        assertEquals(1, ReplyEngine.candidates("hola", listOf(todo), settings, isGroup = false).size)
    }

    @Test
    fun reglaPorCategoria() {
        val s = settings.copy(awayMessageEnabled = false)
        val mayoristas = Rule(id = 1, keyword = "", response = "M", matchType = MatchType.ANY,
            allowedCategories = setOf(GroupCategory.WHOLESALE))
        val finales = Rule(id = 2, keyword = "", response = "F", matchType = MatchType.ANY,
            allowedCategories = setOf(GroupCategory.FINAL_CLIENT))
        val rules = listOf(mayoristas, finales)
        assertEquals(listOf("M"), ReplyEngine.candidates("x", rules, s, true, 10, GroupCategory.WHOLESALE).map { it.text })
        assertEquals(listOf("F"), ReplyEngine.candidates("x", rules, s, true, 11, GroupCategory.FINAL_CLIENT).map { it.text })
        assertTrue(ReplyEngine.candidates("x", rules, s, true, 12, GroupCategory.NONE).isEmpty())
    }

    @Test
    fun categoriaOGrupoElegido() {
        val s = settings.copy(awayMessageEnabled = false)
        val r = Rule(id = 1, keyword = "", response = "R", matchType = MatchType.ANY,
            allowedCategories = setOf(GroupCategory.WHOLESALE), allowedGroupIds = setOf(7L))
        assertEquals(1, ReplyEngine.candidates("x", listOf(r), s, true, 7, GroupCategory.FINAL_CLIENT).size)
        assertEquals(1, ReplyEngine.candidates("x", listOf(r), s, true, 8, GroupCategory.WHOLESALE).size)
        assertTrue(ReplyEngine.candidates("x", listOf(r), s, true, 9, GroupCategory.FINAL_CLIENT).isEmpty())
    }

    @Test
    fun reglaSinFiltrosSigueAplicandoATodos() {
        val s = settings.copy(awayMessageEnabled = false)
        val r = Rule(id = 1, keyword = "", response = "R", matchType = MatchType.ANY)
        GroupCategory.entries.filter { it != GroupCategory.DO_NOT_SEND }.forEach { cat ->
            assertEquals(cat.name, 1, ReplyEngine.candidates("x", listOf(r), s, true, 1, cat).size)
        }
    }

    @Test
    fun categoriasGuardadas() {
        assertEquals(GroupCategory.NONE, GroupCategory.fromStored(""))
        assertEquals(GroupCategory.NONE, GroupCategory.fromStored(null))
        assertEquals(GroupCategory.WHOLESALE, GroupCategory.fromStored("WHOLESALE"))
    }
}
