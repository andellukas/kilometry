package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.time.ZonedDateTime
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/** Testovací SMTP server s TLS (certifikát pro localhost v test-smtp.p12). */
class FakeSmtpServer(
    val implicitTls: Boolean,
    val authMechs: String = "PLAIN LOGIN",
    val rejectAuth: Boolean = false,
    val dropAfterData: Boolean = false,
    val offerStartTls: Boolean = true,
) : AutoCloseable {
    val ctx: SSLContext = run {
        val ks = KeyStore.getInstance("PKCS12")
        javaClass.classLoader.getResourceAsStream("test-smtp.p12")!!.use { ks.load(it, "testpass".toCharArray()) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "testpass".toCharArray()) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, tmf.trustManagers, null) }
    }
    private val server = if (implicitTls) ctx.serverSocketFactory.createServerSocket(0) else ServerSocket(0)
    val port: Int get() = server.localPort
    @Volatile var received: String? = null
    @Volatile var authUser: String? = null
    @Volatile var authPass: String? = null
    val rcpts = ArrayList<String>()
    @Volatile var mailFrom: String? = null
    @Volatile var sawTls = false

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { try { session(s) } catch (_: Exception) { } finally { s.close() } }
            }
        }
    }

    private fun session(s0: Socket) {
        var s = s0
        if (s is SSLSocket) sawTls = true
        var r = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
        var w = s.getOutputStream()
        fun send(l: String) { w.write((l + "\r\n").toByteArray()); w.flush() }
        send("220 test ESMTP")
        while (true) {
            val line = r.readLine() ?: return
            val up = line.uppercase()
            when {
                up.startsWith("EHLO") -> {
                    send("250-test")
                    if (!implicitTls && !sawTls && offerStartTls) send("250-STARTTLS")
                    send("250-AUTH $authMechs")
                    send("250 8BITMIME")
                }
                up == "STARTTLS" -> {
                    send("220 go")
                    val t = ctx.socketFactory.createSocket(s, "localhost", s.port, true) as SSLSocket
                    t.useClientMode = false
                    t.startHandshake()
                    s = t; sawTls = true
                    r = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                    w = s.getOutputStream()
                }
                up.startsWith("AUTH PLAIN ") -> {
                    val p = String(Base64.getDecoder().decode(line.substring(11))).split('\u0000')
                    authUser = p[1]; authPass = p[2]
                    send(if (rejectAuth) "535 5.7.8 bad credentials" else "235 ok")
                }
                up == "AUTH LOGIN" -> {
                    send("334 VXNlcm5hbWU6")
                    authUser = String(Base64.getDecoder().decode(r.readLine()))
                    send("334 UGFzc3dvcmQ6")
                    authPass = String(Base64.getDecoder().decode(r.readLine()))
                    send(if (rejectAuth) "535 5.7.8 bad credentials" else "235 ok")
                }
                up.startsWith("MAIL FROM:") -> { mailFrom = line.substringAfter('<').substringBefore('>'); send("250 ok") }
                up.startsWith("RCPT TO:") -> { synchronized(rcpts) { rcpts += line.substringAfter('<').substringBefore('>') }; send("250 ok") }
                up == "DATA" -> {
                    send("354 go")
                    val sb = StringBuilder()
                    while (true) {
                        val l = r.readLine() ?: return
                        if (l == ".") break
                        sb.append(if (l.startsWith("..")) l.substring(1) else l).append("\r\n")
                    }
                    received = sb.toString()
                    if (dropAfterData) { s.close(); return }
                    send("250 queued")
                }
                up == "QUIT" -> { send("221 bye"); return }
                else -> send("500 ?")
            }
        }
    }

    /** Klient důvěřující testovacímu certifikátu. */
    fun client(): SmtpClient {
        val ks = KeyStore.getInstance("PKCS12")
        javaClass.classLoader.getResourceAsStream("test-smtp.p12")!!.use { ks.load(it, "testpass".toCharArray()) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        val c = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
        return SmtpClient(c.socketFactory, timeoutMs = 5_000)
    }

    override fun close() = server.close()
}

class SmtpTest {
    private fun cfg(port: Int, sec: SmtpSecurity, host: String = "localhost") =
        SmtpConfig(host, port, sec, "jan.novak@example.cz", "tajné heslo", "jan.novak@example.cz", listOf("mzdy@firma.cz", "vedouci@firma.cz"))

    private val textBody = "Přehled pracovních jízd – listopad 2026\r\n.řádek začínající tečkou\r\nŽluťoučký kůň úpěl ďábelské ódy"
    private fun msg() = MailMessage(
        "Pracovní kilometry – listopad 2026 – Jan Novák, velmi dlouhý předmět se spoustou diakritiky ěščřžýáíé",
        textBody, "<p>Žluťoučký kůň</p>",
        listOf(Attachment("pracovni-km-2026-11.csv", "text/csv", "﻿typ;km\r\npracovní;12,3\r\n".toByteArray())),
        "km-2026-11-abc@example.cz", ZonedDateTime.of(2026, 12, 1, 7, 0, 0, 0, PRAGUE),
    )

    private fun decodePart(mime: String, contentType: String): String {
        val idx = mime.indexOf("Content-Type: $contentType")
        assertTrue("část $contentType", idx >= 0)
        val body = mime.substring(mime.indexOf("\r\n\r\n", idx) + 4).substringBefore("\r\n--")
        return String(Base64.getMimeDecoder().decode(body), StandardCharsets.UTF_8)
    }

    @Test
    fun implicitTls_authPlain_fullMessage() {
        FakeSmtpServer(implicitTls = true).use { srv ->
            srv.client().send(cfg(srv.port, SmtpSecurity.SSL_TLS), msg())
            assertTrue(srv.sawTls)
            assertEquals("jan.novak@example.cz", srv.authUser)
            assertEquals("tajné heslo", srv.authPass)
            assertEquals(listOf("mzdy@firma.cz", "vedouci@firma.cz", "jan.novak@example.cz"), srv.rcpts)
            val m = srv.received!!
            assertTrue(m.contains("Message-ID: <km-2026-11-abc@example.cz>"))
            assertTrue(m.contains("Date: Tue, 1 Dec 2026 07:00:00 +0100"))
            assertTrue(m.contains("To: mzdy@firma.cz, vedouci@firma.cz"))
            assertFalse("skrytá kopie nesmí být v záhlaví", m.contains("Bcc"))
            assertEquals(textBody, decodePart(m, "text/plain"))
            assertEquals("<p>Žluťoučký kůň</p>", decodePart(m, "text/html"))
            assertTrue(decodePart(m, "text/csv").contains("pracovní;12,3"))
            // předmět: RFC 2047, žádný řádek delší než 78 znaků
            val subj = m.substringAfter("Subject: ").substringBefore("\r\nDate:")
            val decoded = subj.split("\r\n ").joinToString("") {
                String(Base64.getDecoder().decode(it.removePrefix("=?UTF-8?B?").removeSuffix("?=")), StandardCharsets.UTF_8)
            }
            assertEquals(msg().subject, decoded)
            assertTrue(m.split("\r\n").all { it.length <= 78 })
        }
    }

    @Test
    fun startTls_authLogin() {
        FakeSmtpServer(implicitTls = false, authMechs = "LOGIN").use { srv ->
            srv.client().send(cfg(srv.port, SmtpSecurity.STARTTLS), msg())
            assertTrue(srv.sawTls)
            assertEquals("tajné heslo", srv.authPass)
            assertEquals(textBody, decodePart(srv.received!!, "text/plain"))
        }
    }

    @Test
    fun refusesUnencryptedServer() {
        FakeSmtpServer(implicitTls = false, offerStartTls = false).use { srv ->
            try {
                srv.client().send(cfg(srv.port, SmtpSecurity.STARTTLS), msg()); fail("mělo selhat")
            } catch (e: SmtpException) {
                assertTrue(e.permanent)
                assertEquals(null, srv.authPass) // heslo nikdy neodešlo nešifrovaně
            }
        }
    }

    @Test
    fun wrongHostname_isRejected() {
        FakeSmtpServer(implicitTls = true).use { srv ->
            try {
                // certifikát je vystaven pro „localhost“ a 127.0.0.1, ne pro jiné jméno
                srv.client().send(cfg(srv.port, SmtpSecurity.SSL_TLS, host = "127.0.0.2"), msg()); fail("mělo selhat")
            } catch (e: SmtpException) {
                assertEquals(null, srv.authPass)
            }
        }
    }

    @Test
    fun rejectedPassword_isPermanentError() {
        FakeSmtpServer(implicitTls = true, rejectAuth = true).use { srv ->
            try {
                srv.client().send(cfg(srv.port, SmtpSecurity.SSL_TLS), msg()); fail("mělo selhat")
            } catch (e: SmtpException) {
                assertTrue(e.permanent)
                assertTrue(e.message!!.contains("535"))
            }
        }
    }

    @Test
    fun connectionLostAfterData_isFlagged() {
        FakeSmtpServer(implicitTls = true, dropAfterData = true).use { srv ->
            try {
                srv.client().send(cfg(srv.port, SmtpSecurity.SSL_TLS), msg()); fail("mělo selhat")
            } catch (e: SmtpException) {
                assertFalse(e.permanent)
                assertTrue(e.afterData)
            }
        }
    }

    @Test
    fun noServer_isTransientError() {
        val port = ServerSocket(0).use { it.localPort }
        try {
            SmtpClient(SSLSocketFactory.getDefault() as SSLSocketFactory, timeoutMs = 2000)
                .send(cfg(port, SmtpSecurity.SSL_TLS), msg()); fail("mělo selhat")
        } catch (e: SmtpException) {
            assertFalse(e.permanent)
            assertFalse(e.afterData)
        }
    }

    @Test
    fun incompleteConfig_isRejectedBeforeConnecting() {
        try {
            SmtpClient().send(cfg(465, SmtpSecurity.SSL_TLS).copy(password = ""), msg()); fail()
        } catch (e: SmtpException) {
            assertTrue(e.permanent)
        }
    }

    @Test
    fun plainTextOnly_message() {
        FakeSmtpServer(implicitTls = true).use { srv ->
            val m = msg().copy(html = null, attachments = emptyList())
            srv.client().send(cfg(srv.port, SmtpSecurity.SSL_TLS), m)
            assertEquals(textBody, decodePart(srv.received!!, "text/plain"))
        }
    }
}
