package pro.branta

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import pro.branta.enums.VerifyStatus
import pro.branta.exceptions.BrantaPaymentException
import pro.branta.exceptions.BrantaPaymentReason
import pro.branta.models.Destination
import pro.branta.models.Payment
import kotlin.test.assertFailsWith

class ApiKeyEnvironmentTest {
    private val hex = "a".repeat(64)
    private val liveKey = "branta_live_$hex"
    private val stagingKey = "branta_staging_$hex"
    private val devKey = "branta_dev_$hex"
    private val legacyKey = hex

    private val production = BrantaEnvironment.Production
    private val staging = BrantaEnvironment.Staging
    private val localhost = BrantaEnvironment.Localhost

    private val payment get() = Payment(destinations = mutableListOf(Destination(value = "cipher")))

    /** An HTTP client whose calls go to [requests] and answer 200, never to the network. */
    private fun recording(requests: MutableList<Request>): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requests += chain.request()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"destinations":[{"value":"cipher","zk":true}]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }
        .build()

    private fun client(
        environment: BrantaEnvironment?,
        apiKey: String?,
        requests: MutableList<Request>
    ): HttpBrantaClient = HttpBrantaClient(BrantaApiOptions(environment = environment, apiKey = apiKey), recording(requests))

    // ---- mapping ----

    @Test
    fun `a key prefix names the environment that issued it`() {
        assertEquals(production, apiKeyEnvironment(liveKey))
        assertEquals(staging, apiKeyEnvironment(stagingKey))
        assertEquals(localhost, apiKeyEnvironment(devKey))
    }

    @Test
    fun `an unprefixed or mis-cased key has no environment`() {
        assertNull(apiKeyEnvironment(legacyKey))
        assertNull(apiKeyEnvironment(""))
        assertNull(apiKeyEnvironment("BRANTA_LIVE_$hex"))
        assertNull(apiKeyEnvironment("Branta_Staging_$hex"))
        assertNull(apiKeyEnvironment("branta_live$hex"))
        assertNull(apiKeyEnvironment("branta_prod_$hex"))
        assertNull(apiKeyEnvironment("x$liveKey"))
        assertNull(apiKeyEnvironment(" $liveKey"))
    }

    @Test
    fun `labels are the names every SDK uses`() {
        assertEquals("Production", production.label)
        assertEquals("Staging", staging.label)
        assertEquals("Localhost", localhost.label)
    }

    @Test
    fun `hosts are api branta pro`() {
        assertEquals("https://api.branta.pro", BrantaEnvironment.Production.url)
        assertEquals("https://api.staging.branta.pro", BrantaEnvironment.Staging.url)
        assertEquals("http://localhost:3000", BrantaEnvironment.Localhost.url)
    }

    @Test
    fun `effective environment is the override, then the default, then staging`() {
        val options = BrantaApiOptions(environment = production)
        assertEquals(production, options.effectiveEnvironment(null))
        assertEquals(staging, options.effectiveEnvironment(BrantaApiOptions(environment = staging)))
        assertEquals(production, options.effectiveEnvironment(BrantaApiOptions()))
        assertEquals(staging, BrantaApiOptions().effectiveEnvironment(null))
        assertEquals(staging, null.effectiveEnvironment(null))
        assertEquals("https://api.staging.branta.pro", BrantaApiOptions().environmentUrl(null))
        assertEquals("https://api.branta.pro", BrantaApiOptions().environmentUrl(BrantaApiOptions(environment = production)))
    }

    // ---- error ----

    @Test
    fun `the exception carries the reason and the exact message`() {
        val message = BrantaApiOptions(environment = production).wrongEnvironmentMessage(stagingKey, null)
        assertEquals(
            "This API key was issued for Staging but the SDK is set to Production. " +
                "Use a Production key, or change the environment.",
            message
        )
        val error = BrantaPaymentException(message!!, BrantaPaymentReason.ApiKeyWrongEnvironment)
        assertEquals(BrantaPaymentReason.ApiKeyWrongEnvironment, error.reason)
        assertEquals("api_key_wrong_environment", error.reason!!.wire)
        assertNull(BrantaPaymentException("Unauthorized").reason)
    }

    @Test
    fun `no message when the key matches or has no prefix`() {
        assertNull(BrantaApiOptions(environment = production).wrongEnvironmentMessage(liveKey, null))
        assertNull(BrantaApiOptions(environment = production).wrongEnvironmentMessage(legacyKey, null))
        assertNull(null.wrongEnvironmentMessage(stagingKey, null))
    }

    // ---- postPayment ----

    @Test
    fun `postPayment checks the key against the environment before any request`() = runTest {
        data class Case(val name: String, val environment: BrantaEnvironment?, val key: String, val wrong: Boolean)
        val cases = listOf(
            Case("live on production", production, liveKey, false),
            Case("staging on staging", staging, stagingKey, false),
            Case("dev on localhost", localhost, devKey, false),
            Case("staging on production", production, stagingKey, true),
            Case("live on staging", staging, liveKey, true),
            Case("live on localhost", localhost, liveKey, true),
            Case("dev on production", production, devKey, true),
            Case("dev on staging", staging, devKey, true),
            Case("staging on localhost", localhost, stagingKey, true),
            Case("live with environment unset (staging)", null, liveKey, true),
            Case("dev with environment unset (staging)", null, devKey, true),
            Case("staging with environment unset (staging)", null, stagingKey, false),
            Case("legacy on production", production, legacyKey, false),
            Case("legacy on staging", staging, legacyKey, false),
            Case("legacy on localhost", localhost, legacyKey, false),
            Case("legacy with environment unset", null, legacyKey, false)
        )
        for (case in cases) {
            val requests = mutableListOf<Request>()
            val client = client(case.environment, case.key, requests)
            if (case.wrong) {
                val error = assertFailsWith<BrantaPaymentException>(case.name) { client.postPayment(payment) }
                assertEquals(BrantaPaymentReason.ApiKeyWrongEnvironment, error.reason, case.name)
                assertTrue(requests.isEmpty(), "${case.name}: sent ${requests.size} requests")
                assertFalse(error.message!!.contains(hex), "${case.name}: the message contains the key")
                assertFalse(error.message!!.contains("branta_"), "${case.name}: the message contains a prefix")
            } else {
                client.postPayment(payment)
                assertEquals(1, requests.size, case.name)
                assertEquals("Bearer ${case.key}", requests.single().header("Authorization"), case.name)
            }
        }
    }

    @Test
    fun `postPayment goes to the host of the environment`() = runTest {
        val expected = mapOf(
            production to ("https://api.branta.pro" to liveKey),
            staging to ("https://api.staging.branta.pro" to stagingKey),
            localhost to ("http://localhost:3000" to devKey)
        )
        for ((environment, hostAndKey) in expected) {
            val requests = mutableListOf<Request>()
            client(environment, hostAndKey.second, requests).postPayment(payment)
            assertEquals("${hostAndKey.first}/v2/payments", requests.single().url.toString(), environment.name)
        }
        val unsetRequests = mutableListOf<Request>()
        client(null, stagingKey, unsetRequests).postPayment(payment)
        assertEquals("https://api.staging.branta.pro/v2/payments", unsetRequests.single().url.toString())
    }

    @Test
    fun `the message names both environments and the one to use`() = runTest {
        val requests = mutableListOf<Request>()
        val error = assertFailsWith<BrantaPaymentException> {
            client(staging, liveKey, requests).postPayment(payment)
        }
        assertEquals(
            "This API key was issued for Production but the SDK is set to Staging. Use a Staging key, or change the environment.",
            error.message
        )
        val unset = assertFailsWith<BrantaPaymentException> {
            client(null, devKey, requests).postPayment(payment)
        }
        assertEquals(
            "This API key was issued for Localhost but the SDK is set to Staging. Use a Staging key, or change the environment.",
            unset.message
        )
        val toLocalhost = assertFailsWith<BrantaPaymentException> {
            client(localhost, stagingKey, requests).postPayment(payment)
        }
        assertEquals(
            "This API key was issued for Staging but the SDK is set to Localhost. Use a Localhost key, or change the environment.",
            toLocalhost.message
        )
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a per-call environment override is the one checked`() = runTest {
        val requests = mutableListOf<Request>()
        val client = client(production, liveKey, requests)

        val error = assertFailsWith<BrantaPaymentException> {
            client.postPayment(payment, BrantaApiOptions(environment = staging))
        }
        assertEquals(BrantaPaymentReason.ApiKeyWrongEnvironment, error.reason)
        assertTrue(error.message!!.contains("Production but the SDK is set to Staging"))
        assertTrue(requests.isEmpty())

        // A matching override passes even though the default would not.
        val stagingDefault = client(staging, liveKey, requests)
        stagingDefault.postPayment(payment, BrantaApiOptions(environment = production))
        assertEquals("https://api.branta.pro/v2/payments", requests.single().url.toString())
    }

    @Test
    fun `a per-call api key override is the one checked`() = runTest {
        val requests = mutableListOf<Request>()
        val client = client(production, liveKey, requests)

        assertFailsWith<BrantaPaymentException> {
            client.postPayment(payment, BrantaApiOptions(apiKey = stagingKey))
        }
        assertTrue(requests.isEmpty())

        // A bad default key does not matter when the call brings a good one.
        val badDefault = client(production, stagingKey, requests)
        badDefault.postPayment(payment, BrantaApiOptions(apiKey = liveKey))
        assertEquals("Bearer $liveKey", requests.single().header("Authorization"))
    }

    @Test
    fun `a missing key is still unauthorized first`() = runTest {
        val requests = mutableListOf<Request>()
        val post = assertFailsWith<BrantaPaymentException> { client(production, null, requests).postPayment(payment) }
        assertEquals("Unauthorized", post.message)
        assertNull(post.reason)
        val health = assertFailsWith<BrantaPaymentException> { client(production, null, requests).isApiKeyValid() }
        assertEquals("Unauthorized", health.message)
        assertNull(health.reason)
        assertTrue(requests.isEmpty())
    }

    // ---- isApiKeyValid ----

    @Test
    fun `isApiKeyValid is false with no request on a mismatch`() = runTest {
        val mismatches = listOf(
            production to stagingKey,
            production to devKey,
            staging to liveKey,
            localhost to liveKey,
            null to liveKey
        )
        for ((environment, key) in mismatches) {
            val requests = mutableListOf<Request>()
            assertFalse(client(environment, key, requests).isApiKeyValid(), "$environment $key")
            assertTrue(requests.isEmpty(), "$environment sent ${requests.size} requests")
        }
        val requests = mutableListOf<Request>()
        assertFalse(
            client(production, liveKey, requests).isApiKeyValid(BrantaApiOptions(environment = staging))
        )
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `isApiKeyValid sends the request when the key matches or has no prefix`() = runTest {
        val matches = listOf(
            production to liveKey,
            staging to stagingKey,
            localhost to devKey,
            null to stagingKey,
            production to legacyKey,
            null to legacyKey
        )
        for ((environment, key) in matches) {
            val requests = mutableListOf<Request>()
            assertTrue(client(environment, key, requests).isApiKeyValid(), "$environment $key")
            assertEquals(1, requests.size, "$environment")
            assertEquals("Bearer $key", requests.single().header("Authorization"))
            assertTrue(requests.single().url.encodedPath.endsWith("/v2/api-keys/health-check"))
        }
    }

    @Test
    fun `isApiKeyValid is false for a rejected key on the right environment`() = runTest {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(401).message("no")
                .body("".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = HttpBrantaClient(BrantaApiOptions(environment = production, apiKey = liveKey), http)
        assertFalse(client.isApiKeyValid())
    }

    // ---- through the service ----

    @Test
    fun `addPayment throws the reason before any request`() = runTest {
        val requests = mutableListOf<Request>()
        val service = BrantaService(environment = production, apiKey = stagingKey, httpClient = recording(requests))
        val payment = PaymentBuilder().addDestination("bc1qmerchant", DestinationType.BitcoinAddress).build()
        val error = assertFailsWith<BrantaPaymentException> { service.addPayment(payment) }
        assertEquals(BrantaPaymentReason.ApiKeyWrongEnvironment, error.reason)
        assertEquals(
            "This API key was issued for Staging but the SDK is set to Production. " +
                "Use a Production key, or change the environment.",
            error.message
        )
        assertFalse(error.message!!.contains(hex))
        assertTrue(requests.isEmpty())
        // The caller's payment is untouched.
        assertEquals("bc1qmerchant", payment.destinations.single().value)
    }

    @Test
    fun `addPayment with a matching key posts, and with an hmac secret too`() = runTest {
        val requests = mutableListOf<Request>()
        val plain = BrantaService(environment = production, apiKey = liveKey, httpClient = recording(requests))
        val payment = PaymentBuilder().addDestination("bc1qmerchant", DestinationType.BitcoinAddress).build()
        plain.addPayment(payment)
        assertEquals(1, requests.size)
        assertEquals("https://api.branta.pro/v2/payments", requests.single().url.toString())

        val signed = BrantaService(
            environment = staging,
            apiKey = liveKey,
            hmacSecret = "secret",
            httpClient = recording(requests)
        )
        val error = assertFailsWith<BrantaPaymentException> { signed.addPayment(payment) }
        assertEquals(BrantaPaymentReason.ApiKeyWrongEnvironment, error.reason)
        assertEquals(1, requests.size)
    }

    @Test
    fun `service isApiKeyValid is false with no request on a mismatch`() = runTest {
        val requests = mutableListOf<Request>()
        val service = BrantaService(environment = staging, apiKey = liveKey, httpClient = recording(requests))
        assertFalse(service.isApiKeyValid())
        assertTrue(requests.isEmpty())
        assertTrue(service.isApiKeyValid(BrantaApiOptions(environment = production)))
        assertEquals(1, requests.size)
    }

    @Test
    fun `verify needs no key and is unchanged by a key for another environment`() = runTest {
        val requests = mutableListOf<Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("nf")
                .body("".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val bolt11 = "lnbc100n1ptest"
        for (key in listOf(null, liveKey, stagingKey, devKey, legacyKey)) {
            requests.clear()
            val service = BrantaService(environment = staging, apiKey = key, httpClient = http)
            val result = service.verify(bolt11)
            assertEquals(VerifyStatus.Unknown, result.status, "$key")
            assertEquals(1, requests.size)
            assertNull(requests.single().header("Authorization"))
            assertTrue(requests.single().url.toString().startsWith("https://api.staging.branta.pro/v2/payments/"))
            assertTrue(result.verifyUrl.startsWith("https://api.staging.branta.pro/v2/verify/"))
        }
    }
}
