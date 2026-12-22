package pro.branta

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import pro.branta.models.Payment
import pro.branta.models.Platform

class BrandTest {
    private val address = "bc1qmerchant"

    private class FakeClient : BrantaClient {
        var posted: Payment? = null
        override suspend fun getPayments(destinationValue: String, options: BrantaApiOptions?): List<Payment> =
            emptyList()
        override suspend fun postPayment(payment: Payment, options: BrantaApiOptions?): Payment {
            posted = payment
            return payment
        }
        override suspend fun isApiKeyValid(options: BrantaApiOptions?): Boolean = true
    }

    private class FixedSecret(vararg values: String) : SecretGenerator {
        private val values = ArrayDeque(values.toList())
        override fun generate(): String = values.removeFirst()
        override val deterministicNonce: Boolean = false
    }

    private fun wire(payment: Payment): JsonObject =
        Json.parseToJsonElement(paymentToJson(payment)).jsonObject

    private fun obj(payment: Payment, key: String): JsonObject = wire(payment)[key]!!.jsonObject

    @Test
    fun `setBrand writes brand and nothing else`() {
        val payment = PaymentBuilder().addDestination(address).setBrand("Acme", "https://l/a.png", "https://l/b.png").build()
        assertEquals(Platform("Acme", "https://l/a.png", "https://l/b.png"), payment.brand)
        val json = wire(payment)
        assertFalse(json.containsKey("child_platform"))
        val brand = json["brand"]!!.jsonObject
        assertEquals("Acme", brand["name"]!!.toString().trim('"'))
        assertEquals("https://l/a.png", brand["logo_url"]!!.toString().trim('"'))
        assertEquals("https://l/b.png", brand["logo_light_url"]!!.toString().trim('"'))
    }

    @Test
    fun `setBrand omits null logo keys`() {
        val payment = PaymentBuilder().setBrand("Acme").build()
        val brand = obj(payment, "brand")
        assertEquals(setOf("name"), brand.keys)
    }

    @Test
    fun `no brand means neither key is sent`() {
        val json = wire(Payment())
        assertFalse(json.containsKey("brand"))
        assertFalse(json.containsKey("child_platform"))
    }

    @Test
    fun `parsing reads brand`() {
        val payment = paymentFromJson("""{"destinations":[],"brand":{"name":"B","logo_url":"u","logo_light_url":"l"}}""")
        assertEquals(Platform("B", "u", "l"), payment.brand)
    }

    @Test
    fun `parsing ignores child_platform`() {
        val payment = paymentFromJson("""{"destinations":[],"child_platform":{"name":"C","logo_url":"u"}}""")
        assertNull(payment.brand)
    }

    @Test
    fun `parsing ignores child_platform even when brand is null or present`() {
        val nullBrand = paymentFromJson("""{"destinations":[],"brand":null,"child_platform":{"name":"C"}}""")
        assertNull(nullBrand.brand)
        val both = paymentFromJson(
            """{"destinations":[],"brand":{"name":"B"},"child_platform":{"name":"C"}}"""
        )
        assertEquals(Platform("B"), both.brand)
    }

    @Test
    fun `parsing with neither leaves brand absent`() {
        assertNull(paymentFromJson("""{"destinations":[],"brand":null,"child_platform":null}""").brand)
        assertNull(paymentFromJson("""{"destinations":[]}""").brand)
    }

    @Test
    fun `addPayment leaves the caller unchanged and the copy carries brand`() = runTest {
        val client = FakeClient()
        val service = BrantaService(BrantaApiOptions(environment = BrantaEnvironment.Localhost), client, FixedSecret("dek", "s"))
        val payment = PaymentBuilder()
            .addDestination(address, DestinationType.BitcoinAddress)
            .setBrand("Acme", "http://localhost/a.png")
            .build()
        val before = payment.copy()
        service.addPayment(payment)
        val posted = client.posted!!
        assertEquals(Platform("Acme", "http://localhost/a.png"), posted.brand)
        assertNotSame(payment.brand, posted.brand)
        assertEquals(before, payment)
        assertEquals(address, payment.destinations.single().value)
        val json = wire(posted)
        assertFalse(json.containsKey("child_platform"))
        assertEquals("Acme", json["brand"]!!.jsonObject["name"]!!.toString().trim('"'))
    }
}
