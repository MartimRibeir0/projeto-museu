package pt.ipleiria.museuvirtual.domain

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.ipleiria.museuvirtual.data.FakePhotoRepository
import pt.ipleiria.museuvirtual.data.LabelDto
import pt.ipleiria.museuvirtual.data.PickedPhoto
import pt.ipleiria.museuvirtual.data.toDomain
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class RulesTest {
    @Test
    fun fichaPedeTituloELimites() {
        assertEquals(setOf("title"), CardRules.validate("  ", emptyList()).keys)
        assertEquals(setOf("title"), CardRules.validate("x".repeat(201), emptyList()).keys)
        assertTrue(CardRules.validate("Praia", listOf(Label("Mar"))).isEmpty())
        assertEquals(setOf("labels"), CardRules.validate("Praia", List(11) { Label("c$it") }).keys)
    }

    @Test
    fun sugestaoDaIaTemDeSerConfirmada() {
        val ai = LabelDto("Paisagem", 0.9f, source = "ai").toDomain()
        assertEquals(setOf("labels"), CardRules.validate("Praia", listOf(ai)).keys)
        assertTrue(CardRules.validate("Praia", listOf(ai.copy(confirmed = true))).isEmpty())
        assertTrue(LabelDto("Mar").toDomain().confirmed)  // escolha humana já conta como confirmada
    }

    @Test
    fun ficheirosAceites() {
        assertNull(PhotoRules.reject("image/jpeg", 5_000_000))
        assertNull(PhotoRules.reject("image/heic", -1))
        assertEquals("maior que 20 MB", PhotoRules.reject("image/png", 21L shl 20))
        assertTrue(PhotoRules.reject("video/mp4", 1)!!.startsWith("formato"))
        assertTrue(PhotoRules.reject(null, 1)!!.startsWith("formato"))
    }

    @Test
    fun guardarFichaAtualizaExposicoes() = runBlocking {
        val repo = FakePhotoRepository()
        val (a, b) = repo.add(listOf(PickedPhoto("content://a", 4, 3), PickedPhoto("content://b", 3, 4)))
        repo.saveCard(a, " Praia ", "", "", listOf(Label("Mar")), listOf("ex-ferias"))
        assertEquals("Praia", repo.photos.value.first { it.id == a }.title)
        assertEquals(listOf(a), repo.exhibitions.value.first { it.id == "ex-ferias" }.photoIds)
        repo.saveCard(a, "Praia", "", "", emptyList(), listOf("ex-familia"))
        assertEquals(emptyList<String>(), repo.exhibitions.value.first { it.id == "ex-ferias" }.photoIds)
        repo.delete(a)
        assertEquals(listOf(b), repo.photos.value.map { it.id })
        assertEquals(emptyList<String>(), repo.exhibitions.value.first { it.id == "ex-familia" }.photoIds)
    }

    @Test
    fun criarExposicaoMantemPredefinidasESemDuplicados() = runBlocking {
        val repo = FakePhotoRepository()
        assertEquals(listOf("Férias", "Família"), repo.exhibitions.value.map { it.name })

        val nova = repo.createExhibition("  Viagem 2026  ")
        assertEquals("Viagem 2026", nova.name)
        assertEquals(listOf("Férias", "Família", "Viagem 2026"), repo.exhibitions.value.map { it.name })

        val existente = repo.createExhibition("férias")
        assertEquals("ex-ferias", existente.id)
        assertEquals(3, repo.exhibitions.value.size)

        val (photoId) = repo.add(listOf(PickedPhoto("content://c", 4, 3)))
        repo.saveCard(photoId, " Porto ", "", "", emptyList(), listOf(nova.id))
        assertEquals(listOf(photoId), repo.exhibitions.value.first { it.id == nova.id }.photoIds)
    }

    @Test
    fun revisaoAceitaRejeitaEEditaSugestoesSemMostrarPercentagemComoCerteza() {
        val rawAi = listOf(
            LabelDto("praia", score = 0.92f, source = "ai", modelVersion = "mobilenetv2-0.2").toDomain(),
            LabelDto("mar", score = 0.68f, source = "ai", modelVersion = "mobilenetv2-0.2").toDomain(),
            LabelDto("barco", score = 0.41f, source = "ai", modelVersion = "mobilenetv2-0.2").toDomain(),
        )
        // Nenhuma dica textual apresenta percentagem (%) nem palavras de certeza absoluta
        rawAi.forEach { lbl ->
            val hint = lbl.suggestionRelevanceHint()
            assertFalse("Não deve exibir percentagem como certeza: $hint", "%" in hint)
            assertFalse("certeza" in hint.lowercase())
            assertTrue(lbl.isPendingAi)
        }
        assertEquals("sugestão IA · relevância alta", rawAi[0].suggestionRelevanceHint())
        assertEquals("sugestão IA · relevância moderada", rawAi[1].suggestionRelevanceHint())
        assertEquals("sugestão IA · relevância baixa", rawAi[2].suggestionRelevanceHint())

        // 1) Aceitar 1.ª sugestão -> mantém origem IA mas passa a confirmada
        var reviewed = LabelReview.accept(rawAi, 0)
        assertTrue(reviewed[0].fromAi && reviewed[0].confirmed)
        assertFalse(reviewed[0].isPendingAi)

        // 2) Editar 2.ª sugestão ("mar" -> "Oceano Atlântico") -> passa a categoria humana confirmada, distinta das candidatas
        reviewed = LabelReview.edit(reviewed, 1, "  Oceano Atlântico  ")
        assertEquals("Oceano Atlântico", reviewed[1].name)
        assertFalse(reviewed[1].fromAi)
        assertTrue(reviewed[1].confirmed)
        assertNull(reviewed[1].score)
        assertNull(reviewed[1].modelVersion)

        // Enquanto a 3.ª sugestão ("barco") estiver pendente, a ficha continua bloqueada
        assertEquals(setOf("labels"), CardRules.validate("Nazaré", reviewed).keys)

        // 3) Rejeitar 3.ª sugestão -> ficha fica válida para gravar
        reviewed = LabelReview.reject(reviewed, 2)
        assertEquals(2, reviewed.size)
        assertTrue(CardRules.validate("Nazaré", reviewed).isEmpty())
    }

    @Test
    fun bloquearGravacaoDeFichasIncompletasOuEmAnalise() = runBlocking {
        val pendingAi = Label("floresta", fromAi = true, score = 0.85f, confirmed = false)
        // Bloqueia durante análise em curso e quando há duplicados
        assertEquals(setOf("labels"), CardRules.validate("Serra", emptyList(), analysisInProgress = true).keys)
        assertEquals(setOf("labels"), CardRules.validate("Serra", listOf(Label("Sol"), Label("sol"))).keys)

        // Photo.hasCard exige título e zero sugestões pendentes da IA
        val incompletePhoto = Photo("p1", "http://10.0.2.2/p1", 800, 600, "Serra", "", "", listOf(pendingAi), emptyList())
        assertFalse(incompletePhoto.hasCard)
        assertTrue(incompletePhoto.confirmedLabels.isEmpty())

        // Repositório também recusa gravar fichas incompletas (título vazio ou IA pendente)
        val repo = FakePhotoRepository()
        val (id) = repo.add(listOf(PickedPhoto("http://10.0.2.2/p1", 800, 600)))
        assertTrue(runCatching { repo.saveCard(id, "   ", "", "", emptyList(), emptyList()) }.isFailure)
        assertTrue(runCatching { repo.saveCard(id, "Serra", "", "", listOf(pendingAi), emptyList()) }.isFailure)

        val accepted = LabelReview.accept(listOf(pendingAi), 0)
        repo.saveCard(id, "Serra", "", "", accepted, emptyList())
        val saved = repo.photos.value.single { it.id == id }
        assertTrue(saved.hasCard)
        assertEquals(listOf("floresta"), saved.confirmedLabels.map { it.name })
    }

    @Test
    fun validaLimitesDeDescricaoMemoriaERascunhosDeCategoriaEExposicao() = runBlocking {
        // Limites de descrição e memória
        assertEquals(
            setOf("description"),
            CardRules.validate("Praia", emptyList(), description = "d".repeat(CardRules.DESCRIPTION_MAX + 1)).keys,
        )
        assertEquals(
            setOf("memory"),
            CardRules.validate("Praia", emptyList(), memory = "m".repeat(CardRules.MEMORY_MAX + 1)).keys,
        )
        assertTrue(
            CardRules.validate(
                title = "Praia",
                labels = emptyList(),
                description = "d".repeat(CardRules.DESCRIPTION_MAX),
                memory = "m".repeat(CardRules.MEMORY_MAX),
            ).isEmpty(),
        )

        // Validação em tempo real de nova categoria humana
        val current = listOf(
            Label("Mar", fromAi = false, confirmed = true),
            Label("Areia", fromAi = true, score = 0.7f, confirmed = false),
        )
        assertNull(CardRules.validateDraftLabel(current, ""))
        assertTrue(CardRules.validateDraftLabel(current, "   ") != null)
        assertTrue(CardRules.validateDraftLabel(current, "x".repeat(CardRules.LABEL_MAX + 1)) != null)
        assertTrue(CardRules.validateDraftLabel(current, "mar") != null) // duplicada humana já confirmada
        assertNull(CardRules.validateDraftLabel(current, "areia")) // permitido: promove candidata IA a humana

        val fullTen = List(CardRules.LABELS_MAX - 1) { Label("cat$it") } + Label("pendente", fromAi = true, confirmed = false)
        assertTrue(CardRules.validateDraftLabel(fullTen, "extra") != null)
        assertNull(CardRules.validateDraftLabel(fullTen, "pendente")) // promover candidata existente não excede o limite

        // Validação em tempo real de nova exposição
        assertNull(CardRules.validateDraftExhibition(""))
        assertNull(CardRules.validateDraftExhibition("Verão 2026"))
        assertTrue(CardRules.validateDraftExhibition("   ") != null)
        assertTrue(CardRules.validateDraftExhibition("e".repeat(CardRules.EXHIBITION_MAX + 1)) != null)

        // Metadados auxiliares na Photo (rascunho local e dimensões)
        val localPhoto = Photo("p-loc", "content://media/1", 1920, 1080, "", "", "", emptyList(), emptyList())
        assertTrue(localPhoto.isLocalDraft)
        assertEquals("1920 × 1080 px", localPhoto.dimensionsLabel)
        val unknownDims = localPhoto.copy(uri = "http://10.0.2.2/file", width = 0, height = 0)
        assertFalse(unknownDims.isLocalDraft)
        assertNull(unknownDims.dimensionsLabel)
    }

    @Test
    fun errosDeRedeConvertemMensagensTecnicasEmPortuguesCompreensivel() {
        val connectErr = ConnectException("Failed to connect to /10.0.2.2:8000")
        assertTrue(NetworkErrors.isOffline(connectErr))
        val msgConnect = NetworkErrors.toUserMessage(connectErr, "Tenta novamente.")
        assertTrue(msgConnect.startsWith("Sem ligação ao servidor."))
        assertFalse("Failed to connect" in msgConnect)

        val dnsErr = UnknownHostException("Unable to resolve host \"api.museu.local\"")
        assertTrue(NetworkErrors.isOffline(dnsErr))
        assertTrue(NetworkErrors.toUserMessage(dnsErr, "Verifica o Wi-Fi.").startsWith("Sem ligação ao servidor."))

        val timeoutErr = SocketTimeoutException("timeout")
        assertTrue(NetworkErrors.isOffline(timeoutErr))
        assertTrue(NetworkErrors.isTimeout(timeoutErr))
        assertTrue(NetworkErrors.toUserMessage(timeoutErr, "Tenta mais tarde.").startsWith("O servidor demorou demasiado"))

        // Mensagens de domínio já em português são preservadas
        val domainErr = IOException("Imagem ilegível para inferência")
        assertFalse(NetworkErrors.isOffline(domainErr))
        assertEquals("Imagem ilegível para inferência", NetworkErrors.toUserMessage(domainErr, "Ignorado"))
    }
}
