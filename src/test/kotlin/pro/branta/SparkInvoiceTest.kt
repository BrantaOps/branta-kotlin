package pro.branta

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import pro.branta.enums.VerifyStatus
import pro.branta.exceptions.BrantaPaymentException
import pro.branta.models.Destination
import pro.branta.models.Payment
import kotlin.test.assertFailsWith

/**
 * Spark invoices. The vectors in `fixtures/spark-invoices.json` are shared by every Branta SDK.
 * `crypto` pins the derived key and the deterministic ciphertext.
 */
class SparkInvoiceTest {
    private class FakeClient : BrantaClient {
        val lookups = mutableListOf<String>()
        val posted = mutableListOf<Payment>()
        var payments: List<Payment>? = null

        override suspend fun getPayments(destinationValue: String, options: BrantaApiOptions?): List<Payment> {
            lookups += destinationValue
            return (payments ?: posted).map { payment ->
                payment.copy(destinations = payment.destinations.map { it.copy() }.toMutableList())
            }
        }

        override suspend fun postPayment(payment: Payment, options: BrantaApiOptions?): Payment {
            posted += payment.copy(destinations = payment.destinations.map { it.copy() }.toMutableList())
            return payment
        }

        override suspend fun isApiKeyValid(options: BrantaApiOptions?): Boolean = true
    }

    private data class CryptoVector(
        val name: String,
        val invoice: String,
        val secret: String,
        val lookupValue: String
    )

    private fun cryptoVectors(): List<CryptoVector> {
        val stream = checkNotNull(SparkInvoiceTest::class.java.getResourceAsStream("/fixtures/spark-invoices.json")) {
            "fixtures/spark-invoices.json is missing from the test resources"
        }
        val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
        return Json.parseToJsonElement(text).jsonObject.getValue("crypto").jsonArray.map { element ->
            val vector = element.jsonObject
            CryptoVector(
                name = vector.getValue("name").jsonPrimitive.content,
                invoice = vector.getValue("invoice").jsonPrimitive.content,
                secret = vector.getValue("secret").jsonPrimitive.content,
                lookupValue = vector.getValue("lookupValue").jsonPrimitive.content
            )
        }
    }

    private fun service(client: FakeClient): BrantaService =
        BrantaService(BrantaApiOptions(environment = BrantaEnvironment.Localhost), client, UuidSecretGenerator())

    private fun sparkPayment(vector: CryptoVector): Payment = Payment(
        destinations = mutableListOf(
            Destination(value = vector.lookupValue, type = DestinationType.SparkInvoice, isEncrypted = true)
        )
    )

    private val sparkAddress = "spark1pgssyuuuhnrrdjswal5c3s3rafw9w3y5dd4cjy3duxlf7hjzkp0rqx6dj6mrhu"
    private val bitcoin = "bc1qmerchant"

    @Test
    fun `crypto fixture has both shared vectors`() {
        val vectors = cryptoVectors()
        assertEquals(2, vectors.size)
        assertEquals(vectors.size, vectors.map { it.name }.toSet().size)
    }

    @TestFactory
    fun `derived key matches every sdk`(): List<DynamicTest> = cryptoVectors().map { vector ->
        DynamicTest.dynamicTest(vector.name) {
            val lowered = vector.invoice.lowercase()
            assertEquals(vector.secret, vector.invoice.toNormalizedHash())
            assertEquals(vector.lookupValue, AesEncryption.encrypt(lowered, vector.secret, deterministicNonce = true))
            assertEquals(lowered, AesEncryption.decrypt(vector.lookupValue, vector.secret))
            // The same ciphertext whatever case the invoice was scanned in.
            assertEquals(vector.secret, vector.invoice.uppercase().toNormalizedHash())
        }
    }

    @Test
    fun `addPayment encrypts a spark invoice with the derived key`() = runTest {
        val vector = cryptoVectors().first()
        val client = FakeClient()
        val payment = PaymentBuilder()
            .addDestination(vector.invoice, DestinationType.SparkInvoice)
            .setTtl(3600)
            .build()

        service(client).addPayment(payment)

        val posted = client.posted.single().destinations.single()
        assertEquals(DestinationType.SparkInvoice, posted.type)
        assertEquals(vector.lookupValue, posted.value)
        val wire = paymentToJson(client.posted.single())
        assertTrue(wire.contains("\"type\":\"spark_invoice\""))
        assertFalse(wire.contains(vector.invoice))
        assertFalse(wire.contains(vector.invoice.take(40)))
        // The caller's Payment is unchanged, so a failed post can be retried.
        assertEquals(vector.invoice, payment.destinations.single().value)
    }

    @Test
    fun `addPayment detects a spark invoice when the type is omitted`() = runTest {
        val vector = cryptoVectors()[1]
        val client = FakeClient()
        val payment = PaymentBuilder().addDestination(vector.invoice).build()

        service(client).addPayment(payment)

        val posted = client.posted.single().destinations.single()
        assertEquals(DestinationType.SparkInvoice, posted.type)
        assertEquals(vector.lookupValue, posted.value)
        assertNull(payment.destinations.single().type)
        assertEquals(vector.invoice, payment.destinations.single().value)
    }

    @Test
    fun `addPayment throws for a spark address because it is not an invoice`() = runTest {
        val client = FakeClient()
        val payment = PaymentBuilder().addDestination(sparkAddress, DestinationType.SparkInvoice).build()

        val error = assertFailsWith<BrantaPaymentException> { service(client).addPayment(payment) }
        assertEquals("destination type 'spark_invoice' cannot be encrypted", error.message)
        assertTrue(client.posted.isEmpty())
        assertEquals(sparkAddress, payment.destinations.single().value)
    }

    @Test
    fun `verify of a posted spark invoice matches in either case`() = runTest {
        val vector = cryptoVectors().first()
        val client = FakeClient()
        client.payments = listOf(sparkPayment(vector))

        for (scanned in listOf(vector.invoice, vector.invoice.uppercase())) {
            client.lookups.clear()
            val result = service(client).verify(scanned)
            assertEquals(VerifyStatus.Match, result.status, scanned.take(12))
            assertEquals(listOf(vector.lookupValue), client.lookups)
            assertEquals(DestinationType.SparkInvoice, result.matchedDestinations.single().type)
            assertEquals(vector.invoice.lowercase(), result.matchedDestinations.single().value)
        }
    }

    @Test
    fun `verify of a different invoice is unknown`() = runTest {
        val vector = cryptoVectors().first()
        val client = FakeClient()
        client.payments = listOf(sparkPayment(vector))
        val altered = vector.invoice.dropLast(1) + if (vector.invoice.endsWith("v")) "w" else "v"

        val result = service(client).verify(altered)

        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(client.lookups.isNotEmpty())
    }

    @Test
    fun `a hit with no decrypting spark invoice destination is unknown`() = runTest {
        val vector = cryptoVectors().first()
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(
                        value = AesEncryption.encrypt(bitcoin, "test-secret"),
                        type = DestinationType.BitcoinAddress,
                        isEncrypted = true
                    )
                )
            )
        )

        val result = service(client).verify(vector.invoice)

        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.payments.isEmpty())
        assertTrue(client.lookups.isNotEmpty())
    }

    @Test
    fun `a spark address is unknown without a lookup`() = runTest {
        val client = FakeClient()
        val result = service(client).verify(sparkAddress)
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `a string of 100 characters is unknown without a lookup`() = runTest {
        val client = FakeClient()
        val result = service(client).verify("spark1" + "q".repeat(94))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `a string of 101 characters is looked up`() = runTest {
        val client = FakeClient()
        val result = service(client).verify("spark1" + "q".repeat(95))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertEquals(1, client.lookups.size)
    }

    @Test
    fun `a spark uri is unknown without a lookup`() = runTest {
        val vector = cryptoVectors().first()
        val client = FakeClient()
        client.payments = listOf(sparkPayment(vector))

        val result = service(client).verify("spark:${vector.invoice}")

        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `lightning scheme spark invoice is looked up as spark_invoice`() = runTest {
        val vector = cryptoVectors().first()
        val client = FakeClient()
        client.payments = listOf(sparkPayment(vector))

        val result = service(client).verify("lightning:${vector.invoice}")

        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(DestinationType.SparkInvoice, result.matchedDestinations.single().type)
        assertEquals(vector.invoice.lowercase(), result.matchedDestinations.single().value)
    }

    @Test
    fun `a spark invoice in bip21 params is bound by value format`() = runTest {
        val vector = cryptoVectors().first()
        val secret = "test-secret"
        val btcCipher = AesEncryption.encrypt(bitcoin, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = btcCipher, type = DestinationType.BitcoinAddress, isEncrypted = true),
                    Destination(value = vector.lookupValue, type = DestinationType.SparkInvoice, isEncrypted = true)
                )
            )
        )
        for (param in listOf("lightning", "ark", "silent_payment", "sp")) {
            val result = service(client).verify(
                "bitcoin:$bitcoin?$param=${vector.invoice}" +
                    "&branta_id=${encodeUriComponent(btcCipher)}&branta_secret=$secret"
            )
            assertEquals(VerifyStatus.Match, result.status, param)
            assertEquals(
                setOf(DestinationType.BitcoinAddress, DestinationType.SparkInvoice),
                result.matchedDestinations.map { it.type }.toSet(),
                param
            )
        }
    }

    @Test
    fun `a spark invoice in lightning with no spark destination is unknown`() = runTest {
        val vector = cryptoVectors().first()
        val secret = "test-secret"
        val btcCipher = AesEncryption.encrypt(bitcoin, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = btcCipher, type = DestinationType.BitcoinAddress, isEncrypted = true)
                )
            )
        )

        val result = service(client).verify(
            "bitcoin:$bitcoin?lightning=${vector.invoice}" +
                "&branta_id=${encodeUriComponent(btcCipher)}&branta_secret=$secret"
        )

        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.payments.isEmpty())
    }

    @Test
    fun `a spark param is ignored`() = runTest {
        val vector = cryptoVectors().first()
        val secret = "test-secret"
        val btcCipher = AesEncryption.encrypt(bitcoin, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = btcCipher, type = DestinationType.BitcoinAddress, isEncrypted = true)
                )
            )
        )

        val match = service(client).verify(
            "bitcoin:$bitcoin?spark=${vector.invoice}" +
                "&branta_id=${encodeUriComponent(btcCipher)}&branta_secret=$secret"
        )
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(DestinationType.BitcoinAddress), match.matchedDestinations.map { it.type })

        val bare = FakeClient()
        val unknown = service(bare).verify("bitcoin:?spark=${vector.invoice}")
        assertEquals(VerifyStatus.Unknown, unknown.status)
        assertTrue(bare.lookups.isEmpty())
    }
}
