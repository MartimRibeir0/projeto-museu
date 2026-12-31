package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pt.ipleiria.museuvirtual.ui.LoginRules
import pt.ipleiria.museuvirtual.ui.isLocalServer

class SessionManagerTest {
    private class MemoryStore(var session: Session? = null, var user: String? = session?.userId) : SessionStore {
        override fun read() = session
        override fun lastUserId() = user
        override fun save(session: Session) { this.session = session; user = session.userId }
        override fun removeToken() { session = null }
    }

    private val server = MockWebServer()
    private val ana = Session("tok-ana", "u-ana", "Ana", "ana@x.pt")

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.shutdown()

    private fun manager(store: SessionStore, base: String = server.url("/api/v1/").toString()) = SessionManager(base, store)

    private fun get(manager: SessionManager): Int {
        val client: OkHttpClient = ApiClient.createOkHttpClient(isDebug = false, session = manager)
        return client.newCall(Request.Builder().url(server.url("/api/v1/photos/p/thumbnail")).build()).execute().use { it.code }
    }

    private fun sessionBody(token: String, user: String) =
        MockResponse().setBody("""{"token":"$token","expiresAt":"2027-01-30T00:00:00Z","user":{"id":"$user","name":"N","email":"n@x.pt"}}""")

    @Test
    fun `login guarda a sessao e os pedidos seguintes levam o token`() = runBlocking {
        val store = MemoryStore()
        val manager = manager(store)
        var wiped = 0
        server.enqueue(sessionBody("novo", "u1"))
        manager.login(" n@x.pt ", "segredo") { wiped++ }
        val login = server.takeRequest()
        assertEquals("/api/v1/auth/login", login.path)
        assertEquals("""{"email":"n@x.pt","password":"segredo"}""", login.body.readUtf8())
        assertEquals("novo", store.session?.token)
        assertEquals("u1", manager.current.value?.userId)
        assertEquals(1, wiped)

        server.enqueue(MockResponse())
        assertEquals(200, get(manager))
        assertEquals("Bearer novo", server.takeRequest().getHeader("Authorization"))
        assertFalse("novo" in manager.current.value.toString())
    }

    @Test
    fun `registo usa o endpoint proprio e email repetido da mensagem clara`() = runBlocking {
        val manager = manager(MemoryStore())
        server.enqueue(MockResponse().setResponseCode(409))
        val error = runCatching { manager.register("Ana", "ana@x.pt", "12345678") }.exceptionOrNull()
        assertEquals("Já existe uma conta com este email.", error?.message)
        assertEquals("/api/v1/auth/register", server.takeRequest().path)
        assertNull(manager.current.value)
    }

    @Test
    fun `erros de login nao iniciam sessao nem apagam dados`() = runBlocking {
        val manager = manager(MemoryStore())
        var wiped = false
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(
            "Email ou palavra-passe incorretos.",
            runCatching { manager.login("a@x.pt", "x") { wiped = true } }.exceptionOrNull()?.message,
        )
        server.enqueue(MockResponse().setBody("<html>"))
        assertEquals(
            "Resposta inválida do servidor.",
            runCatching { manager.login("a@x.pt", "x") { wiped = true } }.exceptionOrNull()?.message,
        )
        server.shutdown()
        assertTrue(runCatching { manager.login("a@x.pt", "x") }.exceptionOrNull()?.message.orEmpty().startsWith("Sem ligação"))
        assertFalse(wiped)
        assertNull(manager.current.value)
    }

    @Test
    fun `sessao recusada volta ao login e so outra conta apaga os dados locais`() = runBlocking {
        val manager = manager(MemoryStore(ana))
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(401, get(manager))
        assertNull(manager.current.value)
        assertTrue(manager.expired.value)

        var wiped = 0
        server.enqueue(sessionBody("t2", "u-ana"))
        manager.login("ana@x.pt", "x") { wiped++ }
        assertEquals(0, wiped)
        assertFalse(manager.expired.value)

        server.enqueue(sessionBody("t3", "u-rui"))
        manager.login("rui@x.pt", "x") { wiped++ }
        assertEquals(1, wiped)
    }

    @Test
    fun `sem permissao (403) nao termina a sessao`() {
        val manager = manager(MemoryStore(ana))
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals(403, get(manager))
        assertEquals(ana, manager.current.value)
    }

    @Test
    fun `logout acaba a sessao mesmo sem rede, revoga o token e mantem os dados da conta`() = runBlocking {
        val store = MemoryStore(ana)
        val manager = manager(store)
        server.enqueue(MockResponse().setResponseCode(204))
        manager.logout()
        val request = server.takeRequest()
        assertEquals("/api/v1/auth/logout", request.path)
        assertEquals("Bearer tok-ana", request.getHeader("Authorization"))
        assertNull(store.session)
        assertEquals("u-ana", store.user) // a mesma conta volta a entrar sem apagar nada
        assertFalse(manager.expired.value)

        val offline = MemoryStore(ana)
        val other = manager(offline)
        server.shutdown()
        other.logout()
        assertNull(other.current.value)
        assertNull(offline.session)
    }

    @Test
    fun `token nunca segue para outro servidor`() {
        val manager = manager(MemoryStore(ana), base = "http://api.exemplo/api/v1/")
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(401, get(manager))
        assertNull(server.takeRequest().getHeader("Authorization"))
        assertEquals(ana, manager.current.value)
    }

    @Test
    fun `regras do formulario`() {
        assertNull(LoginRules.validate(false, "", "a@x.pt", "curta"))
        assertEquals("Escreve um email válido.", LoginRules.validate(false, "", "sem-arroba", "x"))
        assertEquals("Escreve o teu nome.", LoginRules.validate(true, " ", "a@x.pt", "12345678"))
        assertTrue(LoginRules.validate(true, "Ana", "a@x.pt", "1234567").orEmpty().contains("8"))
        assertNull(LoginRules.validate(true, "Ana", "a@x.pt", "12345678"))
    }

    @Test
    fun `reconhece servidores da rede local`() {
        listOf("http://10.0.2.2:8000/api/v1/", "http://192.168.1.129:8000/", "http://172.20.0.1/", "http://pc.local:8000/")
            .forEach { assertTrue(it, isLocalServer(it)) }
        listOf("https://museu.exemplo.pt/api/v1/", "https://172.32.0.1/")
            .forEach { assertFalse(it, isLocalServer(it)) }
    }
}
