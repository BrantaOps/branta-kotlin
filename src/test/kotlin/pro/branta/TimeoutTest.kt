package pro.branta

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import pro.branta.enums.VerifyStatus
import pro.branta.exceptions.IncompleteException
import pro.branta.models.Destination
import pro.branta.models.Payment
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.test.assertFailsWith

class TimeoutTest {
    private val bolt11 = "lnbc100n1ptest"
    private var server: ServerSocket? = null

    @AfterEach
    fun closeServer() {
        server?.close()
    }

    /** Localhost's port 3000 accepts connections and never answers. Skips the test if something else holds the port. */
    private fun silentLocalhost() {
        val bound = try {
            ServerSocket(3000, 50, InetAddress.getByName("127.0.0.1"))
        } catch (_: IOException) {
            null
        }
        assumeTrue(bound != null, "port 3000 is in use")
        server = bound
    }

    private fun assertTimeouts(client: OkHttpClient, seconds: Long) {
        val millis = seconds * 1000
        assertEquals(millis, client.callTimeoutMillis.toLong())
        assertEquals(millis, client.connectTimeoutMillis.toLong())
        assertEquals(millis, client.readTimeoutMillis.toLong())
        assertEquals(millis, client.writeTimeoutMillis.toLong())
    }

    // ---- value handling ----

    @Test
    fun `the default is 30 seconds`() {
        assertEquals(Duration.ofSeconds(30), DEFAULT_TIMEOUT)
        assertEquals(DEFAULT_TIMEOUT, effectiveTimeout(null))
        assertTimeouts(defaultHttpClient(), 30)
        assertTimeouts(defaultHttpClient(null), 30)
    }

    @Test
    fun `a positive timeout is used`() {
        assertEquals(Duration.ofSeconds(5), effectiveTimeout(Duration.ofSeconds(5)))
        assertEquals(Duration.ofMillis(1), effectiveTimeout(Duration.ofMillis(1)))
        assertTimeouts(defaultHttpClient(Duration.ofSeconds(5)), 5)
    }

    @Test
    fun `zero and negative mean the default, and never throw`() {
        assertEquals(DEFAULT_TIMEOUT, effectiveTimeout(Duration.ZERO))
        assertEquals(DEFAULT_TIMEOUT, effectiveTimeout(Duration.ofSeconds(-1)))
        assertEquals(DEFAULT_TIMEOUT, effectiveTimeout(Duration.ofNanos(-1)))
        assertTimeouts(defaultHttpClient(Duration.ZERO), 30)
        assertTimeouts(defaultHttpClient(Duration.ofSeconds(-5)), 30)
    }

    @Test
    fun `a sub-millisecond timeout rounds up and a huge one is capped, so OkHttp never reads 0 or rejects it`() {
        val tiny = defaultHttpClient(Duration.ofNanos(1))
        assertEquals(1, tiny.callTimeoutMillis)
        assertEquals(1, tiny.readTimeoutMillis)
        val huge = defaultHttpClient(Duration.ofDays(365))
        assertEquals(Int.MAX_VALUE, huge.callTimeoutMillis)
        assertEquals(Int.MAX_VALUE, huge.connectTimeoutMillis)
    }

    @Test
    fun `a supplied client keeps its own timeouts unless a positive timeout is given`() {
        val supplied = OkHttpClient.Builder()
            .callTimeout(Duration.ofSeconds(90))
            .readTimeout(Duration.ofSeconds(91))
            .build()
        assertSame(supplied, resolveHttpClient(supplied, null))
        assertSame(supplied, resolveHttpClient(supplied, Duration.ZERO))
        assertSame(supplied, resolveHttpClient(supplied, Duration.ofSeconds(-1)))

        val applied = resolveHttpClient(supplied, Duration.ofSeconds(7))
        assertTimeouts(applied, 7)
        assertEquals(90_000, supplied.callTimeoutMillis)

        assertTimeouts(resolveHttpClient(null, null), 30)
        assertTimeouts(resolveHttpClient(null, Duration.ofSeconds(3)), 3)
    }

    // ---- behavior ----

    @Test
    fun `a lookup that times out is incomplete, and a post that times out throws`() = runTest {
        val timedOut = OkHttpClient.Builder().addInterceptor { throw SocketTimeoutException("timeout") }.build()
        val client = HttpBrantaClient(
            BrantaApiOptions(environment = BrantaEnvironment.Localhost, apiKey = "key"),
            timedOut
        )
        assertFailsWith<IncompleteException> { client.getPayments("value") }
        assertFailsWith<SocketTimeoutException> {
            client.postPayment(Payment(destinations = mutableListOf(Destination(value = "cipher"))))
        }
    }

    @Test
    fun `verify with a server that never answers is incomplete after the timeout`() = runTest {
        silentLocalhost()
        val service = BrantaService(environment = BrantaEnvironment.Localhost, timeout = Duration.ofMillis(300))
        val started = System.nanoTime()
        val result = service.verify(bolt11)
        val elapsed = Duration.ofNanos(System.nanoTime() - started)
        assertEquals(VerifyStatus.Incomplete, result.status)
        assertTrue(elapsed < Duration.ofSeconds(10), "took $elapsed")
    }

    @Test
    fun `addPayment with a server that never answers throws after the timeout`() = runTest {
        silentLocalhost()
        val payment = PaymentBuilder().addDestination("bc1qmerchant", DestinationType.BitcoinAddress).build()
        val service = BrantaService(
            environment = BrantaEnvironment.Localhost,
            apiKey = "plain-key",
            timeout = Duration.ofMillis(300)
        )
        val started = System.nanoTime()
        assertFailsWith<IOException> { service.addPayment(payment) }
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(10))
    }

    @Test
    fun `the hmac constructor applies the timeout, to a supplied client too`() = runTest {
        silentLocalhost()
        val slowClient = OkHttpClient.Builder().callTimeout(Duration.ofMinutes(5)).build()
        val service = BrantaService(
            environment = BrantaEnvironment.Localhost,
            apiKey = null,
            hmacSecret = "secret",
            httpClient = slowClient,
            timeout = Duration.ofMillis(300)
        )
        assertEquals(VerifyStatus.Incomplete, service.verify(bolt11).status)
    }

    @Test
    fun `an invalid timeout falls back to the default client and a lookup still completes`() = runTest {
        val service = BrantaService(environment = BrantaEnvironment.Localhost, timeout = Duration.ofSeconds(-1))
        // Nothing listens, or the port is held by a silent server: a bare address never calls out either way.
        assertEquals(VerifyStatus.Unknown, service.verify("bc1qmerchant").status)
    }
}
