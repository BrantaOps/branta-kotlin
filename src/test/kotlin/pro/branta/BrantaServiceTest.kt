package pro.branta

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import pro.branta.enums.VerifyStatus
import pro.branta.exceptions.BrantaPaymentException
import pro.branta.exceptions.IncompleteException
import pro.branta.models.Destination
import pro.branta.models.Payment
import kotlin.test.assertFailsWith

class BrantaServiceTest {
    private val secret = "test-secret"
    private val address = "bc1qmerchant"
    private val swapped = "bc1qattacker"
    private val bolt11 = "lnbc100n1ptest"

    private class FakeClient : BrantaClient {
        val lookups = mutableListOf<String>()
        var payments: List<Payment> = emptyList()
        var posted: Payment? = null
        var failIncomplete = false
        var incompleteMessage: String? = null
        override suspend fun getPayments(destinationValue: String, options: BrantaApiOptions?): List<Payment> {
            lookups += destinationValue
            if (failIncomplete) throw IncompleteException(incompleteMessage ?: "InternalServerError")
            return payments
        }
        override suspend fun postPayment(payment: Payment, options: BrantaApiOptions?): Payment {
            posted = payment
            return payment
        }
        override suspend fun isApiKeyValid(options: BrantaApiOptions?): Boolean = true
    }

    private class FixedSecret : SecretGenerator {
        private val values: ArrayDeque<String>
        constructor(vararg values: String) {
            this.values = ArrayDeque(values.toList())
        }
        override fun generate(): String = values.removeFirst()
        override val deterministicNonce: Boolean = false
    }

    private fun service(client: FakeClient, secrets: SecretGenerator = FixedSecret(secret)): BrantaService =
        BrantaService(
            BrantaApiOptions(environment = BrantaEnvironment.Localhost),
            client,
            secrets
        )

    @Test
    fun `bare address is unknown and does not look up`() = runTest {
        val client = FakeClient()
        val result = service(client).verify(address)
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(client.lookups.isEmpty())
        assertEquals("", result.verifyUrl)
    }

    /** The link for a derived-key value: the same ciphertext the lookup sends, never the value. */
    private fun derivedVerifyUrl(value: String): String {
        val cipher = AesEncryption.encrypt(value, value.toNormalizedHash(), deterministicNonce = true)
        return "http://localhost:3000/v2/verify/${encodeUriComponent(cipher)}"
    }

    @Test
    fun `an unknown address or text has no verify url`() = runTest {
        val client = FakeClient()
        for (input in listOf("bitcoin:$address", swappedPolygonAddr, "not a payment")) {
            val result = service(client).verify(input)
            assertEquals(VerifyStatus.Unknown, result.status, input)
            assertEquals("", result.verifyUrl, input)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `an incomplete derived key lookup links the encrypted value`() = runTest {
        for (value in listOf(bolt11, "ark1test", "sp1test", "spark1" + "q".repeat(95))) {
            val client = FakeClient()
            client.failIncomplete = true
            val result = service(client).verify(value.uppercase())
            assertEquals(VerifyStatus.Incomplete, result.status, value)
            assertEquals(derivedVerifyUrl(value), result.verifyUrl, value)
            assertEquals(1, client.lookups.size, value)
        }
    }

    @Test
    fun `an invoice with an unverifiable instruction links the encrypted value`() = runTest {
        val client = FakeClient()
        val result = service(client).verify("lightning:$bolt11?lno=lno1example")
        assertEquals(VerifyStatus.Unknown, result.status)
        assertEquals(derivedVerifyUrl(bolt11), result.verifyUrl)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `an encryption failure leaves the verify url empty and keeps the status`() = runTest {
        mockkObject(AesEncryption)
        try {
            every { AesEncryption.encrypt(any(), any(), any()) } throws Exception("Encryption failed")
            val result = service(FakeClient()).verify("lightning:$bolt11?lno=lno1example")
            assertEquals(VerifyStatus.Unknown, result.status)
            assertEquals("", result.verifyUrl)
        } finally {
            unmockkObject(AesEncryption)
        }
    }

    @Test
    fun `branta bitcoin qr decrypts the registered address`() = runTest {
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = cipher, type = DestinationType.BitcoinAddress, id = "id 1", isEncrypted = true)
                )
            )
        )
        val result = service(client).verify(
            "bitcoin:$address?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret"
        )
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(address, result.payments.single().destinations.single().value)
        assertFalse(result.payments.single().destinations.single().isEncrypted)
        assertTrue(result.verifyUrl.contains("k-id%201="))
        assertEquals(cipher, client.lookups.single())
    }

    @Test
    fun `swapped address is tampered`() = runTest {
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = cipher, type = DestinationType.BitcoinAddress, id = "id", isEncrypted = true)
                )
            )
        )
        val result = service(client).verify("bitcoin:bc1qother?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret")
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.payments.isEmpty())
        // `branta_id` is already encrypted, so it is what the link carries.
        assertEquals("http://localhost:3000/v2/verify/${encodeUriComponent(cipher)}", result.verifyUrl)
    }

    @Test
    fun `wrong secret is unknown`() = runTest {
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = cipher, type = DestinationType.BitcoinAddress, isEncrypted = true)
                )
            )
        )
        val result = service(client).verify(
            "bitcoin:$address?branta_id=${encodeUriComponent(cipher)}&branta_secret=wrong"
        )
        assertEquals(VerifyStatus.Unknown, result.status)
    }

    @Test
    fun `swapped address with wrong secret is unknown`() = runTest {
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = cipher, type = DestinationType.BitcoinAddress, isEncrypted = true)
                )
            )
        )
        val result = service(client).verify(
            "bitcoin:$swapped?branta_id=${encodeUriComponent(cipher)}&branta_secret=00000000-0000-4000-8000-000000000000"
        )
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.payments.isEmpty())
    }

    @Test
    fun `attacker lightning or ark leg is unknown`() = runTest {
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = cipher, type = DestinationType.BitcoinAddress, isEncrypted = true)
                )
            )
        )
        assertEquals(
            VerifyStatus.Unknown,
            service(client).verify(
                "bitcoin:$address?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret&lightning=lnbc1attacker"
            ).status,
        )
        assertEquals(
            VerifyStatus.Unknown,
            service(client).verify(
                "bitcoin:$address?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret&ark=ark1attacker"
            ).status,
        )
    }

    @Test
    fun `bip321 bc swap is tampered and matching bc is match`() = runTest {
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = cipher, type = DestinationType.BitcoinAddress, isEncrypted = true)
                )
            )
        )
        assertEquals(
            VerifyStatus.Tampered,
            service(client).verify(
                "bitcoin:?bc=$swapped&branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret"
            ).status,
        )
        assertEquals(
            VerifyStatus.Tampered,
            service(client).verify(
                "bitcoin:$address?bc=$swapped&branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret"
            ).status,
        )
        val match = service(client).verify(
            "bitcoin:?bc=$address&branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret"
        )
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(address, match.payments.single().destinations.single().value)
    }

    @Test
    fun `control char scheme with swapped address is tampered`() = runTest {
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(value = cipher, type = DestinationType.BitcoinAddress, isEncrypted = true)
                )
            )
        )
        for (uri in listOf(
            "bitcoi\tn:$swapped?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret",
            "bitcoi\nn:$swapped?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret",
            "\u0001bitcoin:$swapped?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret",
        )) {
            assertEquals(VerifyStatus.Tampered, service(client).verify(uri).status, uri)
        }
    }

    @Test
    fun `uppercase bech32 matches and base58 case does not`() = runTest {
        val base58 = "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa"
        val cipher = AesEncryption.encrypt(base58, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(destinations = mutableListOf(Destination(value = cipher, type = DestinationType.BitcoinAddress, isEncrypted = true)))
        )
        val swappedCase = service(client).verify(
            "bitcoin:${base58.lowercase()}?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret"
        )
        assertEquals(VerifyStatus.Tampered, swappedCase.status)

        val bech32Cipher = AesEncryption.encrypt(address, secret)
        client.payments = listOf(
            Payment(destinations = mutableListOf(Destination(value = bech32Cipher, type = DestinationType.BitcoinAddress, isEncrypted = true)))
        )
        val upper = service(client).verify(
            "bitcoin:${address.uppercase()}?branta_id=${encodeUriComponent(bech32Cipher)}&branta_secret=$secret"
        )
        assertEquals(VerifyStatus.Match, upper.status)
        assertEquals(address, upper.payments.single().destinations.single().value)
    }

    @Test
    fun `bolt11 resolves from its value and a plaintext mismatch is tampered`() = runTest {
        val normalized = bolt11.lowercase()
        val key = normalized.toNormalizedHash()
        val cipher = AesEncryption.encrypt(normalized, key, deterministicNonce = true)
        val client = FakeClient()
        client.payments = listOf(
            Payment(destinations = mutableListOf(Destination(value = cipher, type = DestinationType.Bolt11, isEncrypted = true)))
        )
        val match = service(client).verify(bolt11.uppercase())
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(cipher, client.lookups.single())

        client.payments = listOf(
            Payment(
                destinations = mutableListOf(
                    Destination(
                        value = AesEncryption.encrypt("lnbcother", key, deterministicNonce = true),
                        type = DestinationType.Bolt11,
                        isEncrypted = true
                    )
                )
            )
        )
        val tampered = service(client).verify(bolt11)
        assertEquals(VerifyStatus.Tampered, tampered.status)
        assertEquals(derivedVerifyUrl(bolt11), tampered.verifyUrl)
    }

    @Test
    fun `lno and an id with no payable destination are unknown without a lookup`() = runTest {
        val client = FakeClient()
        val lno = service(client).verify("bitcoin:bc1qmerchant?lno=lno1example")
        assertEquals(VerifyStatus.Unknown, lno.status)
        val idOnly = service(client).verify("bitcoin:?branta_id=abc&branta_secret=$secret")
        assertEquals(VerifyStatus.Unknown, idOnly.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `malformed lookup is incomplete`() = runTest {
        val client = FakeClient()
        client.failIncomplete = true
        client.incompleteMessage = "MalformedResponse"
        val result = service(client).verify(bolt11)
        assertEquals(VerifyStatus.Incomplete, result.status)
        assertTrue(result.payments.isEmpty())
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `a failed lookup is incomplete`() = runTest {
        val client = FakeClient()
        client.failIncomplete = true
        val result = service(client).verify(bolt11)
        assertEquals(VerifyStatus.Incomplete, result.status)
    }

    @Test
    fun `addPayment encrypts a copy and leaves the caller plaintext`() = runTest {
        val client = FakeClient()
        val payment = PaymentBuilder()
            .setDescription("Invoice")
            .addDestination(address, DestinationType.BitcoinAddress)
            .setBrand("Child")
            .build()
        val result = service(client, FixedSecret("dek", secret)).addPayment(payment)
        assertEquals(address, payment.destinations.single().value)
        assertTrue(payment.metadata!!.contains("Invoice"))
        val posted = client.posted!!
        assertEquals(secret, result.secret)
        assertTrue(posted.metadata != payment.metadata)
        assertEquals("Child", posted.brand?.name)
        assertNull(posted.description)
        val wire = paymentToJson(posted)
        assertTrue(wire.contains("\"zk\":true"))
        assertTrue(wire.contains("\"brand\""))
        assertFalse(wire.contains("child_platform"))
        assertFalse(wire.contains("\"description\""))
    }

    @Test
    fun `a value that cannot be encrypted throws before the client is called`() = runTest {
        val client = FakeClient()
        val payment = PaymentBuilder().addDestination("not-a-destination").build()
        assertFailsWith<BrantaPaymentException> { service(client).addPayment(payment) }
        assertEquals("not-a-destination", payment.destinations.single().value)
    }

    @Test
    fun `null platform objects parse as absent`() {
        val payment = paymentFromJson(
            """{"destinations":[],"ttl":null,"parent_platform":null,"child_platform":null}"""
        )
        assertNull(payment.ttl)
        assertNull(payment.parentPlatform)
        assertNull(payment.brand)
    }

    @Test
    fun `description is lifted after the DEK decrypts`() = runTest {
        val dek = "dek-secret"
        val metadata = """{"description":"Invoice"}"""
        val encryptedMetadata = AesEncryption.encrypt(metadata, dek)
        val encryptedDek = AesEncryption.encrypt(dek, secret)
        val cipher = AesEncryption.encrypt(address, secret)
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                metadata = encryptedMetadata,
                destinations = mutableListOf(
                    Destination(
                        value = cipher,
                        type = DestinationType.BitcoinAddress,
                        id = "id",
                        encryptedDek = encryptedDek,
                        isEncrypted = true
                    )
                )
            )
        )
        val result = service(client).verify("bitcoin:$address?branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret")
        assertEquals("Invoice", result.payments.single().description)
    }

    private fun rail(type: DestinationType): DestinationType.EvmTokenRail =
        DestinationType.EvmTokenRails.first { it.type == type }

    /** ERC-681 transfer URI for one EVM rail, as a wallet would show it. */
    private fun transferUri(
        type: DestinationType,
        recipient: String,
        encrypted: String,
        secretParam: String = secret,
        amount: String = "1000000"
    ): String {
        val rail = rail(type)
        return "ethereum:${rail.contract}@${rail.chainId}/transfer?address=$recipient&uint256=$amount" +
            "&branta_id=${encodeUriComponent(encrypted)}&branta_secret=${encodeUriComponent(secretParam)}"
    }

    /** One mixed-case deposit per rail, so a lowercase scan still differs from the stored text. */
    private fun depositFor(type: DestinationType): String {
        val index = DestinationType.EvmTokenRails.indexOfFirst { it.type == type } + 1
        val hex = index.toString(16)
        return "0xAb" + "1".repeat(38 - hex.length) + hex
    }

    /** A fresh client and payment. The service mutates the payments it gets back, so never reuse one. */
    private fun clientWith(vararg destinations: Pair<DestinationType, String>): FakeClient {
        val client = FakeClient()
        client.payments = listOf(
            Payment(
                destinations = destinations.mapIndexed { i, (type, cipher) ->
                    Destination(value = cipher, type = type, id = "zk-$i", isEncrypted = true)
                }.toMutableList()
            )
        )
        return client
    }

    private fun cipherOf(address: String): String = AesEncryption.encrypt(address, secret)

    // ---- Polygon

    @Test
    fun `polygon usdt match ignores amount and sets matchedDestinations`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        val client = clientWith(DestinationType.UsdtPolygon to cipher)
        val result = service(client).verify(transferUri(DestinationType.UsdtPolygon, usdtPolygonAddr, cipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
        assertEquals(DestinationType.UsdtPolygon, result.payments.single().destinations.single().type)
        assertEquals(usdtPolygonAddr, result.payments.single().destinations.single().value)
        assertEquals(1, result.matchedDestinations.size)
        assertEquals(DestinationType.UsdtPolygon, result.matchedDestinations.single().type)
    }

    @Test
    fun `amount is not part of the match`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        for (amount in listOf("1", "50000000", "999999999999")) {
            val client = clientWith(DestinationType.UsdtPolygon to cipher)
            val result = service(client).verify(
                transferUri(DestinationType.UsdtPolygon, usdtPolygonAddr, cipher, amount = amount)
            )
            assertEquals(VerifyStatus.Match, result.status, amount)
        }
    }

    @Test
    fun `polygon usdt case-insensitive and 0X prefix match`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        val lower = service(clientWith(DestinationType.UsdtPolygon to cipher))
            .verify(transferUri(DestinationType.UsdtPolygon, usdtPolygonAddr.lowercase(), cipher))
        assertEquals(VerifyStatus.Match, lower.status)
        val mixed = "0X" + usdtPolygonAddr.substring(2)
        val prefixed = service(clientWith(DestinationType.UsdtPolygon to cipher))
            .verify(transferUri(DestinationType.UsdtPolygon, mixed, cipher))
        assertEquals(VerifyStatus.Match, prefixed.status)
    }

    @Test
    fun `polygon usdt swapped is tampered`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        val result = service(clientWith(DestinationType.UsdtPolygon to cipher))
            .verify(transferUri(DestinationType.UsdtPolygon, swappedPolygonAddr, cipher))
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `polygon scan ignores sibling bitcoin rail`() = runTest {
        val usdtCipher = cipherOf(usdtPolygonAddr)
        val btcCipher = cipherOf(address)
        val client = clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.UsdtPolygon to usdtCipher)
        val result = service(client).verify(transferUri(DestinationType.UsdtPolygon, usdtPolygonAddr, usdtCipher))
        assertEquals(VerifyStatus.Match, result.status)
        val dests = result.payments.single().destinations
        assertTrue(dests[0].isEncrypted)
        assertEquals(DestinationType.BitcoinAddress, dests[0].type)
        assertFalse(dests[1].isEncrypted)
        assertEquals(usdtPolygonAddr, dests[1].value)
    }

    @Test
    fun `bitcoin scan ignores sibling usdt rail`() = runTest {
        val usdtCipher = cipherOf(usdtPolygonAddr)
        val btcCipher = cipherOf(address)
        val client = clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.UsdtPolygon to usdtCipher)
        val result = service(client).verify("bitcoin:$address?branta_id=${encodeUriComponent(btcCipher)}&branta_secret=$secret")
        assertEquals(VerifyStatus.Match, result.status)
        val dests = result.payments.single().destinations
        assertFalse(dests[0].isEncrypted)
        assertEquals(address, dests[0].value)
        assertTrue(dests[1].isEncrypted)
        assertEquals(DestinationType.UsdtPolygon, dests[1].type)
    }

    @Test
    fun `polygon swapped is still tampered with a sibling bitcoin rail`() = runTest {
        val usdtCipher = cipherOf(usdtPolygonAddr)
        val client = clientWith(
            DestinationType.BitcoinAddress to cipherOf(address),
            DestinationType.UsdtPolygon to usdtCipher
        )
        val result = service(client).verify(transferUri(DestinationType.UsdtPolygon, swappedPolygonAddr, usdtCipher))
        assertEquals(VerifyStatus.Tampered, result.status)
    }

    @Test
    fun `a second usdt destination with another address stays encrypted`() = runTest {
        val matchCipher = cipherOf(usdtPolygonAddr)
        val siblingCipher = cipherOf(siblingUsdtAddr)
        val client = clientWith(
            DestinationType.UsdtPolygon to siblingCipher,
            DestinationType.UsdtPolygon to matchCipher
        )
        val result = service(client).verify(transferUri(DestinationType.UsdtPolygon, usdtPolygonAddr, matchCipher))
        assertEquals(VerifyStatus.Match, result.status)
        val dests = result.payments.single().destinations
        assertTrue(dests[0].isEncrypted)
        assertEquals(siblingCipher, dests[0].value)
        assertFalse(dests[1].isEncrypted)
        assertEquals(usdtPolygonAddr, dests[1].value)
    }

    @Test
    fun `swapped is tampered when no destination of the type matches`() = runTest {
        val matchCipher = cipherOf(usdtPolygonAddr)
        val client = clientWith(
            DestinationType.UsdtPolygon to cipherOf(siblingUsdtAddr),
            DestinationType.UsdtPolygon to matchCipher
        )
        val result = service(client).verify(transferUri(DestinationType.UsdtPolygon, swappedPolygonAddr, matchCipher))
        assertEquals(VerifyStatus.Tampered, result.status)
    }

    @Test
    fun `polygon usdc match and swapped`() = runTest {
        val cipher = cipherOf(usdcPolygonAddr)
        val match = service(clientWith(DestinationType.UsdcPolygon to cipher))
            .verify(transferUri(DestinationType.UsdcPolygon, usdcPolygonAddr, cipher))
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(DestinationType.UsdcPolygon, match.matchedDestinations.single().type)
        val swapped = service(clientWith(DestinationType.UsdcPolygon to cipher))
            .verify(transferUri(DestinationType.UsdcPolygon, swappedPolygonAddr, cipher))
        assertEquals(VerifyStatus.Tampered, swapped.status)
    }

    @Test
    fun `a scan binds the scanned token and leaves the other encrypted`() = runTest {
        val usdtCipher = cipherOf(usdtPolygonAddr)
        val usdcCipher = cipherOf(usdcPolygonAddr)
        val cases = listOf(
            Triple(DestinationType.UsdtPolygon, usdtPolygonAddr, usdtCipher) to 0,
            Triple(DestinationType.UsdcPolygon, usdcPolygonAddr, usdcCipher) to 1
        )
        for ((scan, boundIndex) in cases) {
            val client = clientWith(
                DestinationType.UsdtPolygon to usdtCipher,
                DestinationType.UsdcPolygon to usdcCipher
            )
            val result = service(client).verify(transferUri(scan.first, scan.second, scan.third))
            assertEquals(VerifyStatus.Match, result.status, scan.first.wire)
            result.payments.single().destinations.forEachIndexed { i, d ->
                assertEquals(i != boundIndex, d.isEncrypted, "${scan.first.wire} #$i")
            }
        }
    }

    @Test
    fun `polygon wrong secret is unknown`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        val result = service(clientWith(DestinationType.UsdtPolygon to cipher))
            .verify(transferUri(DestinationType.UsdtPolygon, usdtPolygonAddr, cipher, secretParam = "wrong-secret"))
        assertEquals(VerifyStatus.Unknown, result.status)
    }

    @Test
    fun `the same address under two tokens binds only the scanned token`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        for (scan in listOf(DestinationType.UsdtPolygon, DestinationType.UsdcPolygon)) {
            val client = clientWith(DestinationType.UsdtPolygon to cipher, DestinationType.UsdcPolygon to cipher)
            val result = service(client).verify(transferUri(scan, usdtPolygonAddr, cipher))
            assertEquals(VerifyStatus.Match, result.status, scan.wire)
            assertEquals(listOf(scan), result.matchedDestinations.map { it.type }, scan.wire)
        }
    }

    @Test
    fun `addPayment encrypts usdt and usdc polygon`() = runTest {
        val client = FakeClient()
        val caller = PaymentBuilder().addDestination(usdtPolygonAddr, DestinationType.UsdtPolygon).build()
        val usdt = service(client, FixedSecret("polygon-secret")).addPayment(caller)
        assertEquals(usdtPolygonAddr, caller.destinations.single().value)
        assertTrue(client.posted!!.destinations.single().value != usdtPolygonAddr)
        assertEquals(DestinationType.UsdtPolygon, client.posted!!.destinations.single().type)
        assertEquals("polygon-secret", usdt.secret)

        val usdcClient = FakeClient()
        service(usdcClient, FixedSecret("polygon-secret")).addPayment(
            PaymentBuilder().addDestination(usdcPolygonAddr, DestinationType.UsdcPolygon).build()
        )
        assertEquals(DestinationType.UsdcPolygon, usdcClient.posted!!.destinations.single().type)
        assertTrue(usdcClient.posted!!.destinations.single().value != usdcPolygonAddr)
    }

    // ---- Every EVM rail

    @Test
    fun `every evm rail matches and returns the scanned type`() = runTest {
        for (rail in DestinationType.EvmTokenRails) {
            val type = rail.type
            val addr = depositFor(type)
            val cipher = cipherOf(addr)

            val client = clientWith(type to cipher)
            val result = service(client).verify(transferUri(type, addr, cipher))
            assertEquals(VerifyStatus.Match, result.status, type.wire)
            assertEquals(listOf(cipher), client.lookups, type.wire)
            assertEquals(listOf(type), result.matchedDestinations.map { it.type }, type.wire)
            assertEquals(listOf(addr), result.matchedDestinations.map { it.value }, type.wire)

            val lower = service(clientWith(type to cipher)).verify(transferUri(type, addr.lowercase(), cipher))
            assertEquals(VerifyStatus.Match, lower.status, type.wire)

            val tampered = service(clientWith(type to cipher)).verify(transferUri(type, swappedEvmAddr, cipher))
            assertEquals(VerifyStatus.Tampered, tampered.status, type.wire)
            assertTrue(tampered.matchedDestinations.isEmpty(), type.wire)
        }
    }

    @Test
    fun `every evm rail on the wrong chain or without branta params is unknown without a lookup`() = runTest {
        val client = FakeClient()
        for (rail in DestinationType.EvmTokenRails) {
            val addr = depositFor(rail.type)
            val wrongChain = service(client).verify(
                "ethereum:${rail.contract}@999999/transfer?address=$addr&branta_id=enc&branta_secret=$secret"
            )
            assertEquals(VerifyStatus.Unknown, wrongChain.status, rail.type.wire)
            val noParams = service(client).verify(
                "ethereum:${rail.contract}@${rail.chainId}/transfer?address=$addr&uint256=1000000"
            )
            assertEquals(VerifyStatus.Unknown, noParams.status, rail.type.wire)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `an ethereum scan ignores a sibling bitcoin rail`() = runTest {
        val usdtCipher = cipherOf(usdtEthereumAddr)
        val btcCipher = cipherOf(address)
        val result = service(
            clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.UsdtEthereum to usdtCipher)
        ).verify(transferUri(DestinationType.UsdtEthereum, usdtEthereumAddr, usdtCipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertTrue(result.payments.single().destinations[0].isEncrypted)
        assertEquals(DestinationType.UsdtEthereum, result.matchedDestinations.single().type)

        val swapped = service(
            clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.UsdtEthereum to usdtCipher)
        ).verify(transferUri(DestinationType.UsdtEthereum, swappedEvmAddr, usdtCipher))
        assertEquals(VerifyStatus.Tampered, swapped.status)
    }

    @Test
    fun `a dual-token payment binds only the scanned token`() = runTest {
        val usdtCipher = cipherOf(usdtEthereumAddr)
        val usdcCipher = cipherOf(usdcEthereumAddr)
        fun dual() = clientWith(
            DestinationType.UsdtEthereum to usdtCipher,
            DestinationType.UsdcEthereum to usdcCipher
        )

        val usdt = service(dual()).verify(transferUri(DestinationType.UsdtEthereum, usdtEthereumAddr, usdtCipher))
        assertEquals(VerifyStatus.Match, usdt.status)
        assertEquals(listOf(DestinationType.UsdtEthereum), usdt.matchedDestinations.map { it.type })
        assertFalse(usdt.payments.single().destinations[0].isEncrypted)
        assertTrue(usdt.payments.single().destinations[1].isEncrypted)

        val usdc = service(dual()).verify(transferUri(DestinationType.UsdcEthereum, usdcEthereumAddr, usdtCipher))
        assertEquals(VerifyStatus.Match, usdc.status)
        assertEquals(listOf(DestinationType.UsdcEthereum), usdc.matchedDestinations.map { it.type })
        assertTrue(usdc.payments.single().destinations[0].isEncrypted)
        assertFalse(usdc.payments.single().destinations[1].isEncrypted)

        val swapped = service(dual()).verify(transferUri(DestinationType.UsdtEthereum, swappedEvmAddr, usdtCipher))
        assertEquals(VerifyStatus.Tampered, swapped.status)
    }

    @Test
    fun `a usdc scan against a usdt-only payment is unknown`() = runTest {
        val cipher = cipherOf(usdtEthereumAddr)
        val result = service(clientWith(DestinationType.UsdtEthereum to cipher))
            .verify(transferUri(DestinationType.UsdcEthereum, usdcEthereumAddr, cipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `an ethereum scan does not match a polygon-only payment`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        val result = service(clientWith(DestinationType.UsdtPolygon to cipher))
            .verify(transferUri(DestinationType.UsdtEthereum, usdtEthereumAddr, cipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `an ethereum scan leaves a polygon rail in the same payment encrypted`() = runTest {
        val polCipher = cipherOf(usdtPolygonAddr)
        val ethCipher = cipherOf(usdtEthereumAddr)
        val result = service(
            clientWith(DestinationType.UsdtPolygon to polCipher, DestinationType.UsdtEthereum to ethCipher)
        ).verify(transferUri(DestinationType.UsdtEthereum, usdtEthereumAddr, ethCipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertTrue(result.payments.single().destinations[0].isEncrypted)
        assertFalse(result.payments.single().destinations[1].isEncrypted)
        assertEquals(1, result.matchedDestinations.size)
    }

    // ---- Solana Pay

    private fun solanaMint(type: DestinationType): String =
        DestinationType.SolanaTokenRails.first { it.type == type }.mint

    /** Solana Pay transfer URI for one Solana rail, as a wallet would show it. */
    private fun solanaUri(
        type: DestinationType,
        recipient: String,
        encrypted: String,
        secretParam: String = secret,
        amount: String = "1"
    ): String =
        "solana:$recipient?spl-token=${solanaMint(type)}&amount=$amount" +
            "&branta_id=${encodeUriComponent(encrypted)}&branta_secret=${encodeUriComponent(secretParam)}"

    @Test
    fun `every solana rail matches and returns the scanned type`() = runTest {
        val recipients = mapOf(
            DestinationType.UsdcSolana to usdcSolanaRecipient,
            DestinationType.UsdtSolana to usdtSolanaRecipient
        )
        for (rail in DestinationType.SolanaTokenRails) {
            val type = rail.type
            val recipient = recipients.getValue(type)
            val cipher = cipherOf(recipient)

            val client = clientWith(type to cipher)
            val result = service(client).verify(solanaUri(type, recipient, cipher))
            assertEquals(VerifyStatus.Match, result.status, type.wire)
            assertEquals(listOf(cipher), client.lookups, type.wire)
            assertEquals(listOf(type), result.matchedDestinations.map { it.type }, type.wire)
            assertEquals(listOf(recipient), result.matchedDestinations.map { it.value }, type.wire)

            val swapped = recipients.getValue(DestinationType.SolanaTokenRails.first { it.type != type }.type)
            val tampered = service(clientWith(type to cipher)).verify(solanaUri(type, swapped, cipher))
            assertEquals(VerifyStatus.Tampered, tampered.status, type.wire)
            assertTrue(tampered.matchedDestinations.isEmpty(), type.wire)
        }
    }

    @Test
    fun `solana amount is not part of the match`() = runTest {
        val cipher = cipherOf(usdcSolanaRecipient)
        for (amount in listOf("1", "0.000001", "999999999999")) {
            val result = service(clientWith(DestinationType.UsdcSolana to cipher)).verify(
                solanaUri(DestinationType.UsdcSolana, usdcSolanaRecipient, cipher, amount = amount)
            )
            assertEquals(VerifyStatus.Match, result.status, amount)
        }
    }

    @Test
    fun `solana recipient is case-sensitive`() = runTest {
        val cipher = cipherOf(usdcSolanaRecipient)
        // Fold one letter, so the result is still valid base58 and still binds.
        val lowerFirst = "h" + usdcSolanaRecipient.drop(1)
        val upperThird = usdcSolanaRecipient.take(2) + "Y" + usdcSolanaRecipient.drop(3)
        for (changed in listOf(lowerFirst, upperThird)) {
            assertTrue(changed != usdcSolanaRecipient)
            assertEquals(changed, QrParser(solanaUri(DestinationType.UsdcSolana, changed, "e")).destination)
            val result = service(clientWith(DestinationType.UsdcSolana to cipher))
                .verify(solanaUri(DestinationType.UsdcSolana, changed, cipher))
            assertEquals(VerifyStatus.Tampered, result.status, changed)
            assertTrue(result.matchedDestinations.isEmpty(), changed)
        }
    }

    @Test
    fun `a solana recipient that starts with bc1 is compared exactly`() = runTest {
        val recipient = bc1LookingSolanaRecipient
        assertEquals(recipient, QrParser(solanaUri(DestinationType.UsdtSolana, recipient, "e")).destination)
        val cipher = cipherOf(recipient)

        val exact = service(clientWith(DestinationType.UsdtSolana to cipher))
            .verify(solanaUri(DestinationType.UsdtSolana, recipient, cipher))
        assertEquals(VerifyStatus.Match, exact.status)
        assertEquals(listOf(recipient), exact.matchedDestinations.map { it.value })

        val folded = recipient.replace("Q", "q")
        assertTrue(folded != recipient)
        val tampered = service(clientWith(DestinationType.UsdtSolana to cipher))
            .verify(solanaUri(DestinationType.UsdtSolana, folded, cipher))
        assertEquals(VerifyStatus.Tampered, tampered.status)
        assertTrue(tampered.matchedDestinations.isEmpty())
    }

    @Test
    fun `solana scheme and keys are case-insensitive`() = runTest {
        val cipher = cipherOf(usdtSolanaRecipient)
        val client = clientWith(DestinationType.UsdtSolana to cipher)
        val result = service(client).verify(
            "SOLANA:$usdtSolanaRecipient?SPL-TOKEN=${solanaMint(DestinationType.UsdtSolana)}" +
                "&Branta_Id=${encodeUriComponent(cipher)}&BRANTA_SECRET=$secret"
        )
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
    }

    @Test
    fun `a usdc solana scan against a usdt-only payment is unknown`() = runTest {
        val cipher = cipherOf(usdtSolanaRecipient)
        val result = service(clientWith(DestinationType.UsdtSolana to cipher))
            .verify(solanaUri(DestinationType.UsdcSolana, usdtSolanaRecipient, cipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
        assertTrue(result.payments.isEmpty())
    }

    @Test
    fun `a solana scan does not match an evm-only payment`() = runTest {
        val cipher = cipherOf(usdtEthereumAddr)
        val result = service(clientWith(DestinationType.UsdtEthereum to cipher))
            .verify(solanaUri(DestinationType.UsdtSolana, usdtSolanaRecipient, cipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `a dual solana payment binds only the scanned rail`() = runTest {
        val usdtCipher = cipherOf(usdtSolanaRecipient)
        val usdcCipher = cipherOf(usdcSolanaRecipient)
        fun dual() = clientWith(
            DestinationType.UsdtSolana to usdtCipher,
            DestinationType.UsdcSolana to usdcCipher
        )

        val usdt = service(dual()).verify(solanaUri(DestinationType.UsdtSolana, usdtSolanaRecipient, usdtCipher))
        assertEquals(VerifyStatus.Match, usdt.status)
        assertEquals(listOf(DestinationType.UsdtSolana), usdt.matchedDestinations.map { it.type })
        assertEquals(listOf(usdtSolanaRecipient), usdt.matchedDestinations.map { it.value })
        assertFalse(usdt.payments.single().destinations[0].isEncrypted)
        assertTrue(usdt.payments.single().destinations[1].isEncrypted)
        assertEquals(usdcCipher, usdt.payments.single().destinations[1].value)

        val usdc = service(dual()).verify(solanaUri(DestinationType.UsdcSolana, usdcSolanaRecipient, usdtCipher))
        assertEquals(VerifyStatus.Match, usdc.status)
        assertEquals(listOf(DestinationType.UsdcSolana), usdc.matchedDestinations.map { it.type })
        assertEquals(listOf(usdcSolanaRecipient), usdc.matchedDestinations.map { it.value })
        assertTrue(usdc.payments.single().destinations[0].isEncrypted)
        assertFalse(usdc.payments.single().destinations[1].isEncrypted)

        val swapped = service(dual()).verify(solanaUri(DestinationType.UsdtSolana, usdcSolanaRecipient, usdtCipher))
        assertEquals(VerifyStatus.Tampered, swapped.status)
    }

    @Test
    fun `a solana scan leaves a sibling bitcoin rail encrypted`() = runTest {
        val btcCipher = cipherOf(address)
        val usdtCipher = cipherOf(usdtSolanaRecipient)
        val result = service(
            clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.UsdtSolana to usdtCipher)
        ).verify(solanaUri(DestinationType.UsdtSolana, usdtSolanaRecipient, usdtCipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertTrue(result.payments.single().destinations[0].isEncrypted)
        assertEquals(listOf(DestinationType.UsdtSolana), result.matchedDestinations.map { it.type })
    }

    @Test
    fun `solana forms that do not bind are unknown without a lookup`() = runTest {
        val client = FakeClient()
        val mint = solanaMint(DestinationType.UsdtSolana)
        val query = "branta_id=enc&branta_secret=$secret"
        val forms = listOf(
            // Native SOL.
            "solana:$usdtSolanaRecipient?amount=1&$query",
            // Mint not listed, or listed with the wrong case.
            "solana:$usdtSolanaRecipient?spl-token=$usdtSolanaRecipient&$query",
            "solana:$usdtSolanaRecipient?spl-token=${mint.lowercase()}&$query",
            "solana:$usdtSolanaRecipient?spl-token=${mint.uppercase()}&$query",
            // Transaction request.
            "solana:https://example.com/pay?spl-token=$mint&$query",
            // Recipient forms that do not bind.
            "solana:/$usdtSolanaRecipient?spl-token=$mint&$query",
            "solana://$usdtSolanaRecipient?spl-token=$mint&$query",
            "solana:?spl-token=$mint&$query",
            "solana:${usdtSolanaRecipient.dropLast(1)}0?spl-token=$mint&$query",
            "solana:${"1".repeat(31)}?spl-token=$mint&$query",
            "solana:${"1".repeat(45)}?spl-token=$mint&$query",
            // Wrong scheme.
            "sol:$usdtSolanaRecipient?spl-token=$mint&$query"
        )
        for (form in forms) {
            assertEquals(VerifyStatus.Unknown, service(client).verify(form).status, form)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `solana without branta params is unknown without a lookup`() = runTest {
        val client = FakeClient()
        for (rail in DestinationType.SolanaTokenRails) {
            val none = service(client).verify("solana:$usdtSolanaRecipient?spl-token=${rail.mint}&amount=1")
            assertEquals(VerifyStatus.Unknown, none.status, rail.type.wire)
            val partial = service(client).verify("solana:$usdtSolanaRecipient?spl-token=${rail.mint}&branta_id=enc")
            assertEquals(VerifyStatus.Unknown, partial.status, rail.type.wire)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `unparseable solana input is unknown and does not throw`() = runTest {
        val client = FakeClient()
        assertEquals(VerifyStatus.Unknown, service(client).verify("solana://[bad/transfer").status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `bare solana addresses are unknown without a lookup`() = runTest {
        val client = FakeClient()
        val mint = solanaMint(DestinationType.UsdcSolana)
        listOf(usdcSolanaRecipient, usdtSolanaRecipient, mint, bc1LookingSolanaRecipient).forEach {
            assertEquals(VerifyStatus.Unknown, service(client).verify(it).status, it)
        }
        assertTrue(client.lookups.isEmpty())
    }

    // ---- Tron

    /** `tron:` transfer URI for USDT on Tron, as a wallet would show it. */
    private fun tronUri(
        recipient: String,
        encrypted: String,
        secretParam: String = secret,
        token: String? = tronContract,
        extra: String = ""
    ): String =
        "tron:$recipient?" + (if (token == null) "" else "token=$token&") + extra +
            "branta_id=${encodeUriComponent(encrypted)}&branta_secret=${encodeUriComponent(secretParam)}"

    @Test
    fun `tron uri matches and returns usdt_tron`() = runTest {
        val cipher = cipherOf(usdtTronAddr)
        val client = clientWith(DestinationType.UsdtTron to cipher)
        val result = service(client).verify(tronUri(usdtTronAddr, cipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
        assertEquals(listOf(DestinationType.UsdtTron), result.matchedDestinations.map { it.type })
        assertEquals(listOf(usdtTronAddr), result.matchedDestinations.map { it.value })
        assertFalse(result.payments.single().destinations.single().isEncrypted)
    }

    @Test
    fun `tron amount is not part of the match`() = runTest {
        val cipher = cipherOf(usdtTronAddr)
        for (amount in listOf("", "amount=1&", "amount=999999&")) {
            val result = service(clientWith(DestinationType.UsdtTron to cipher))
                .verify(tronUri(usdtTronAddr, cipher, extra = amount))
            assertEquals(VerifyStatus.Match, result.status, amount)
        }
    }

    @Test
    fun `tron swapped recipient is tampered`() = runTest {
        val cipher = cipherOf(usdtTronAddr)
        val result = service(clientWith(DestinationType.UsdtTron to cipher)).verify(tronUri(swappedTronAddr, cipher))
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `tron recipient differing only by case is tampered`() = runTest {
        val cipher = cipherOf(usdtTronAddr)
        val changed = usdtTronAddr.replace('y', 'Y')
        assertTrue(changed != usdtTronAddr)
        assertEquals(changed, QrParser(tronUri(changed, "e")).destination)
        val result = service(clientWith(DestinationType.UsdtTron to cipher)).verify(tronUri(changed, cipher))
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `tron scheme and keys are case-insensitive`() = runTest {
        val cipher = cipherOf(usdtTronAddr)
        val client = clientWith(DestinationType.UsdtTron to cipher)
        val result = service(client).verify(
            "TRON:$usdtTronAddr?TOKEN=$tronContract&Branta_Id=${encodeUriComponent(cipher)}&BRANTA_SECRET=$secret"
        )
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
    }

    @Test
    fun `a tron scan leaves a sibling bitcoin rail encrypted`() = runTest {
        val btcCipher = cipherOf(address)
        val tronCipher = cipherOf(usdtTronAddr)
        val result = service(
            clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.UsdtTron to tronCipher)
        ).verify(tronUri(usdtTronAddr, tronCipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertTrue(result.payments.single().destinations[0].isEncrypted)
        assertFalse(result.payments.single().destinations[1].isEncrypted)
        assertEquals(listOf(DestinationType.UsdtTron), result.matchedDestinations.map { it.type })
    }

    @Test
    fun `a tron scan does not match a solana-only payment`() = runTest {
        val cipher = cipherOf(usdtSolanaRecipient)
        val result = service(clientWith(DestinationType.UsdtSolana to cipher)).verify(tronUri(usdtTronAddr, cipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `tron forms that do not bind are unknown without a lookup`() = runTest {
        val client = FakeClient()
        val query = "branta_id=enc&branta_secret=$secret"
        val forms = listOf(
            // Native TRX.
            tronUri(usdtTronAddr, "enc", token = null),
            // Contract not listed, or listed with the wrong case.
            tronUri(usdtTronAddr, "enc", token = usdtTronAddr),
            tronUri(usdtTronAddr, "enc", token = tronContract.lowercase()),
            tronUri(usdtTronAddr, "enc", token = tronContract.uppercase()),
            // Recipient forms that do not bind.
            tronUri("not-a-tron-address", "enc"),
            tronUri("0x1111111111111111111111111111111111111111", "enc"),
            tronUri("", "enc"),
            tronUri(usdtTronAddr.dropLast(1), "enc"),
            tronUri(usdtTronAddr.drop(1), "enc"),
            tronUri("B" + usdtTronAddr.drop(1), "enc"),
            tronUri("/$usdtTronAddr", "enc"),
            tronUri("//$usdtTronAddr", "enc"),
            tronUri("$usdtTronAddr/", "enc"),
            tronUri("%54" + usdtTronAddr.drop(1), "enc"),
            "tron:https://example.com/pay?token=$tronContract&$query",
            // Wrong scheme.
            "trx:$usdtTronAddr?token=$tronContract&$query"
        )
        for (form in forms) {
            assertEquals(VerifyStatus.Unknown, service(client).verify(form).status, form)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `tron without branta params is unknown without a lookup`() = runTest {
        val client = FakeClient()
        val none = service(client).verify("tron:$usdtTronAddr?token=$tronContract&amount=1")
        assertEquals(VerifyStatus.Unknown, none.status)
        val partial = service(client).verify("tron:$usdtTronAddr?token=$tronContract&branta_id=enc")
        assertEquals(VerifyStatus.Unknown, partial.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `unparseable tron input is unknown and does not throw`() = runTest {
        val client = FakeClient()
        assertEquals(VerifyStatus.Unknown, service(client).verify("tron://[bad/transfer").status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `bare tron addresses are unknown without a lookup`() = runTest {
        val client = FakeClient()
        listOf(usdtTronAddr, swappedTronAddr, tronContract).forEach {
            assertEquals(VerifyStatus.Unknown, service(client).verify(it).status, it)
        }
        assertTrue(client.lookups.isEmpty())
    }

    // ---- TON

    /** `ton://transfer` jetton URI for USDT on TON, as a wallet would show it. */
    private fun tonUri(
        recipient: String,
        encrypted: String,
        secretParam: String = secret,
        jetton: String? = tonMaster,
        extra: String = ""
    ): String =
        "ton://transfer/$recipient?" + (if (jetton == null) "" else "jetton=$jetton&") + extra +
            "branta_id=${encodeUriComponent(encrypted)}&branta_secret=${encodeUriComponent(secretParam)}"

    @Test
    fun `ton uri matches and returns usdt_ton`() = runTest {
        val cipher = cipherOf(usdtTonAddr)
        val client = clientWith(DestinationType.UsdtTon to cipher)
        val result = service(client).verify(tonUri(usdtTonAddr, cipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
        assertEquals(listOf(DestinationType.UsdtTon), result.matchedDestinations.map { it.type })
        assertEquals(listOf(usdtTonAddr), result.matchedDestinations.map { it.value })
        assertFalse(result.payments.single().destinations.single().isEncrypted)
    }

    @Test
    fun `ton amount, text and exp are not part of the match`() = runTest {
        val cipher = cipherOf(usdtTonAddr)
        for (extra in listOf("", "amount=1&", "amount=999999&", "text=hello&", "exp=1900000000&")) {
            val result = service(clientWith(DestinationType.UsdtTon to cipher))
                .verify(tonUri(usdtTonAddr, cipher, extra = extra))
            assertEquals(VerifyStatus.Match, result.status, extra)
        }
    }

    @Test
    fun `ton swapped recipient is tampered`() = runTest {
        val cipher = cipherOf(usdtTonAddr)
        val result = service(clientWith(DestinationType.UsdtTon to cipher)).verify(tonUri(swappedTonAddr, cipher))
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `ton recipient differing only by case is tampered`() = runTest {
        val cipher = cipherOf(usdtTonAddr)
        val changed = usdtTonAddr.replace('Q', 'q')
        assertTrue(changed != usdtTonAddr)
        assertEquals(changed, QrParser(tonUri(changed, "e")).destination)
        val result = service(clientWith(DestinationType.UsdtTon to cipher)).verify(tonUri(changed, cipher))
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `ton other form of the same wallet is tampered`() = runTest {
        val cipher = cipherOf(usdtTonAddr)
        // Same 46 trailing characters, non-bounceable prefix. The scan binds the exact string.
        val otherForm = "UQ" + usdtTonAddr.drop(2)
        val result = service(clientWith(DestinationType.UsdtTon to cipher)).verify(tonUri(otherForm, cipher))
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `ton scheme and keys are case-insensitive`() = runTest {
        val cipher = cipherOf(usdtTonAddr)
        val client = clientWith(DestinationType.UsdtTon to cipher)
        val result = service(client).verify(
            "TON://transfer/$usdtTonAddr?JETTON=$tonMaster&Branta_Id=${encodeUriComponent(cipher)}&BRANTA_SECRET=$secret"
        )
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
    }

    @Test
    fun `a ton scan leaves a sibling bitcoin rail encrypted`() = runTest {
        val btcCipher = cipherOf(address)
        val tonCipher = cipherOf(usdtTonAddr)
        val result = service(
            clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.UsdtTon to tonCipher)
        ).verify(tonUri(usdtTonAddr, tonCipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertTrue(result.payments.single().destinations[0].isEncrypted)
        assertFalse(result.payments.single().destinations[1].isEncrypted)
        assertEquals(listOf(DestinationType.UsdtTon), result.matchedDestinations.map { it.type })
    }

    @Test
    fun `a ton scan does not match a tron-only payment`() = runTest {
        val cipher = cipherOf(usdtTronAddr)
        val result = service(clientWith(DestinationType.UsdtTron to cipher)).verify(tonUri(usdtTonAddr, cipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `ton forms that do not bind are unknown without a lookup`() = runTest {
        val client = FakeClient()
        val query = "branta_id=enc&branta_secret=$secret"
        val forms = listOf(
            // Native Toncoin.
            tonUri(usdtTonAddr, "enc", jetton = null),
            // Master not listed, or listed with the wrong case.
            tonUri(usdtTonAddr, "enc", jetton = usdtTonAddr),
            tonUri(usdtTonAddr, "enc", jetton = tonMaster.lowercase()),
            // Recipient forms that do not bind.
            tonUri("not-a-ton-address", "enc"),
            tonUri(usdtTronAddr, "enc"),
            tonUri("0:83dfd552e63729b472fcbcc8c45ebcc6691702558b68ec7527e1ba403a0f31a8", "enc"),
            tonUri("", "enc"),
            tonUri(usdtTonAddr.dropLast(1), "enc"),
            tonUri(usdtTonAddr + "A", "enc"),
            tonUri("/$usdtTonAddr", "enc"),
            tonUri("$usdtTonAddr/", "enc"),
            // Host and shape.
            "ton://send/$usdtTonAddr?jetton=$tonMaster&$query",
            "ton:$usdtTonAddr?jetton=$tonMaster&$query",
            "ton:transfer/$usdtTonAddr?jetton=$tonMaster&$query",
            "ton://$usdtTonAddr?jetton=$tonMaster&$query"
        )
        for (form in forms) {
            assertEquals(VerifyStatus.Unknown, service(client).verify(form).status, form)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `ton without branta params is unknown without a lookup`() = runTest {
        val client = FakeClient()
        val none = service(client).verify("ton://transfer/$usdtTonAddr?jetton=$tonMaster&amount=1")
        assertEquals(VerifyStatus.Unknown, none.status)
        val partial = service(client).verify("ton://transfer/$usdtTonAddr?jetton=$tonMaster&branta_id=enc")
        assertEquals(VerifyStatus.Unknown, partial.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `unparseable ton input is unknown and does not throw`() = runTest {
        val client = FakeClient()
        assertEquals(VerifyStatus.Unknown, service(client).verify("ton://[bad/transfer").status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `bare ton addresses are unknown without a lookup`() = runTest {
        val client = FakeClient()
        listOf(usdtTonAddr, swappedTonAddr, tonMaster).forEach {
            assertEquals(VerifyStatus.Unknown, service(client).verify(it).status, it)
        }
        assertTrue(client.lookups.isEmpty())
    }

    // ---- Native ETH

    /** Native ETH URI, `ethereum:<recipient>@1`, as a wallet would show it. */
    private fun ethUri(
        recipient: String,
        encrypted: String,
        secretParam: String = secret,
        extra: String = "value=1000000000000000000&",
        chain: String = "@1"
    ): String =
        "ethereum:$recipient$chain?" + extra +
            "branta_id=${encodeUriComponent(encrypted)}&branta_secret=${encodeUriComponent(secretParam)}"

    @Test
    fun `native eth uri matches and returns eth_ethereum`() = runTest {
        val cipher = cipherOf(ethAddr)
        val client = clientWith(DestinationType.EthEthereum to cipher)
        val result = service(client).verify(ethUri(ethAddr, cipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
        assertEquals(listOf(DestinationType.EthEthereum), result.matchedDestinations.map { it.type })
        assertEquals(listOf(ethAddr), result.matchedDestinations.map { it.value })
        assertFalse(result.payments.single().destinations.single().isEncrypted)
        // The lookup sends the ciphertext id only. The address and the secret never reach the client.
        val sent = client.lookups.joinToString("|").lowercase()
        assertFalse(sent.contains(ethAddr.lowercase()))
        assertFalse(sent.contains(secret.lowercase()))
    }

    @Test
    fun `native eth value, gas, gasLimit, gasPrice and uint256 are not part of the match`() = runTest {
        val cipher = cipherOf(ethAddr)
        for (extra in listOf("", "value=999999&", "gas=21000&", "gasLimit=1&", "gasPrice=1&", "uint256=1&")) {
            val result = service(clientWith(DestinationType.EthEthereum to cipher))
                .verify(ethUri(ethAddr, cipher, extra = extra))
            assertEquals(VerifyStatus.Match, result.status, extra)
        }
    }

    @Test
    fun `native eth recipient differing only by case is a match`() = runTest {
        val cipher = cipherOf(ethAddr)
        for (recipient in listOf(ethAddr.lowercase(), "0x" + ethAddr.substring(2).uppercase())) {
            val result = service(clientWith(DestinationType.EthEthereum to cipher))
                .verify(ethUri(recipient, cipher))
            assertEquals(VerifyStatus.Match, result.status, recipient)
        }
    }

    @Test
    fun `native eth swapped recipient is tampered`() = runTest {
        val cipher = cipherOf(ethAddr)
        val result = service(clientWith(DestinationType.EthEthereum to cipher)).verify(ethUri(swappedEthAddr, cipher))
        assertEquals(VerifyStatus.Tampered, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `native eth scheme and keys are case-insensitive`() = runTest {
        val cipher = cipherOf(ethAddr)
        val client = clientWith(DestinationType.EthEthereum to cipher)
        val result = service(client).verify(
            "ETHEREUM:$ethAddr@1?VALUE=1&Branta_Id=${encodeUriComponent(cipher)}&BRANTA_SECRET=$secret"
        )
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
    }

    @Test
    fun `a native eth scan decrypts only the native rail`() = runTest {
        val ethCipher = cipherOf(ethAddr)
        val tokenCipher = cipherOf(usdtEthereumAddr)
        val result = service(
            clientWith(DestinationType.EthEthereum to ethCipher, DestinationType.UsdtEthereum to tokenCipher)
        ).verify(ethUri(ethAddr, ethCipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertFalse(result.payments.single().destinations[0].isEncrypted)
        assertTrue(result.payments.single().destinations[1].isEncrypted)
        assertEquals(listOf(DestinationType.EthEthereum), result.matchedDestinations.map { it.type })
    }

    @Test
    fun `a native eth scan leaves a sibling bitcoin rail encrypted`() = runTest {
        val btcCipher = cipherOf(address)
        val ethCipher = cipherOf(ethAddr)
        val result = service(
            clientWith(DestinationType.BitcoinAddress to btcCipher, DestinationType.EthEthereum to ethCipher)
        ).verify(ethUri(ethAddr, ethCipher))
        assertEquals(VerifyStatus.Match, result.status)
        assertTrue(result.payments.single().destinations[0].isEncrypted)
        assertFalse(result.payments.single().destinations[1].isEncrypted)
    }

    @Test
    fun `a native eth scan against a payment with only another rail is unknown`() = runTest {
        val tokenCipher = cipherOf(usdtEthereumAddr)
        val result = service(clientWith(DestinationType.UsdtEthereum to tokenCipher))
            .verify(ethUri(ethAddr, tokenCipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `a token scan does not match a native eth only payment`() = runTest {
        val cipher = cipherOf(ethAddr)
        val result = service(clientWith(DestinationType.EthEthereum to cipher))
            .verify(transferUri(DestinationType.UsdtEthereum, usdtEthereumAddr, cipher))
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(result.matchedDestinations.isEmpty())
    }

    @Test
    fun `native eth forms that do not bind are unknown without a lookup`() = runTest {
        val client = FakeClient()
        val forms = listOf(
            // No chain id, another chain, or a chain id that is not exactly 1.
            ethUri(ethAddr, "enc", chain = ""),
            ethUri(ethAddr, "enc", chain = "@137"),
            ethUri(ethAddr, "enc", chain = "@01"),
            ethUri(ethAddr, "enc", chain = "@+1"),
            // A function, or any other path segment.
            ethUri(ethAddr, "enc", chain = "@1/transfer"),
            ethUri(ethAddr, "enc", chain = "@1/"),
            ethUri(ethAddr, "enc", chain = "@1;foo=bar"),
            // An address key, which a wallet might read as the recipient.
            ethUri(ethAddr, "enc", extra = "address=$swappedEthAddr&"),
            ethUri(ethAddr, "enc", extra = "ADDRESS=$swappedEthAddr&"),
            ethUri(ethAddr, "enc", extra = "%61ddress=$swappedEthAddr&"),
            ethUri(ethAddr, "enc", extra = "address=%ZZ&"),
            // ENS, the pay- form, and recipient shapes that are not a lowercase 0x plus 40 hex digits.
            ethUri("vitalik.eth", "enc"),
            ethUri("pay-$ethAddr", "enc"),
            ethUri("0X" + ethAddr.substring(2), "enc"),
            ethUri(ethAddr.dropLast(1), "enc"),
            ethUri("/$ethAddr", "enc")
        )
        for (form in forms) {
            assertEquals(VerifyStatus.Unknown, service(client).verify(form).status, form)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `native eth without branta params is unknown without a lookup`() = runTest {
        val client = FakeClient()
        val none = service(client).verify("ethereum:$ethAddr@1?value=1")
        assertEquals(VerifyStatus.Unknown, none.status)
        val partial = service(client).verify("ethereum:$ethAddr@1?value=1&branta_id=enc")
        assertEquals(VerifyStatus.Unknown, partial.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `a bare eth address is unknown without a lookup`() = runTest {
        val client = FakeClient()
        listOf(ethAddr, swappedEthAddr).forEach {
            assertEquals(VerifyStatus.Unknown, service(client).verify(it).status, it)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `native eth that java net URI rejects still reaches the raw shape check`() = runTest {
        val cipher = cipherOf(ethAddr)
        val client = clientWith(DestinationType.EthEthereum to cipher)
        // A malformed escape in an unrelated key and a space in a value make java.net.URI throw.
        val uri = ethUri(ethAddr, cipher, extra = "value=%ZZ&label=My Shop&")
        assertTrue(runCatching { java.net.URI(uri) }.isFailure)
        val result = service(client).verify(uri)
        assertEquals(VerifyStatus.Match, result.status)
        assertEquals(listOf(cipher), client.lookups)
    }

    // ---- Forms that do not verify

    @Test
    fun `other functions are unknown without a lookup`() = runTest {
        val rail = rail(DestinationType.UsdtBase)
        val client = FakeClient()
        for (function in listOf("approve", "transferFrom", "transfer;x=1")) {
            val result = service(client).verify(
                "ethereum:${rail.contract}@${rail.chainId}/$function?address=$swappedEvmAddr&uint256=1&branta_id=abc&branta_secret=$secret"
            )
            assertEquals(VerifyStatus.Unknown, result.status, function)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `the authority form is unknown without a lookup`() = runTest {
        val rail = rail(DestinationType.UsdtBase)
        val client = FakeClient()
        val result = service(client).verify(
            "ethereum://${rail.contract}@${rail.chainId}/transfer?address=$swappedEvmAddr&branta_id=abc&branta_secret=$secret"
        )
        assertEquals(VerifyStatus.Unknown, result.status)
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `unparseable input is unknown and does not throw`() = runTest {
        val client = FakeClient()
        val inputs = listOf(
            "ethereum://[bad/transfer",
            "bitcoin://[bad",
            "ethereum:0xc2132d05d31c914a87c6611c10748aeb04b58e8f@" + "9".repeat(5000) +
                "/transfer?address=$swappedEvmAddr"
        )
        for (input in inputs) {
            assertEquals(VerifyStatus.Unknown, service(client).verify(input).status, input.take(40))
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `removed schemes are unknown without a lookup even with valid params`() = runTest {
        val cipher = cipherOf(usdtPolygonAddr)
        val client = clientWith(DestinationType.UsdtPolygon to cipher)
        for (scheme in listOf("pol", "eth", "bsc", "ton", "sol")) {
            val result = service(client).verify(
                "$scheme:$usdtPolygonAddr?value=50&branta_id=${encodeUriComponent(cipher)}&branta_secret=$secret"
            )
            assertEquals(VerifyStatus.Unknown, result.status, scheme)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `bare chain addresses are unknown without a lookup`() = runTest {
        val client = FakeClient()
        listOf(usdtPolygonAddr, usdtEthereumAddr, usdtTronAddr, usdtTonAddr, usdcSolanaAddr).forEach {
            assertEquals(VerifyStatus.Unknown, service(client).verify(it).status, it)
        }
        assertTrue(client.lookups.isEmpty())
    }

    @Test
    fun `addPayment encrypts every secret-key rail`() = runTest {
        val rails = listOf(
            usdtPolygonAddr to DestinationType.UsdtPolygon,
            usdcPolygonAddr to DestinationType.UsdcPolygon,
            usdtEthereumAddr to DestinationType.UsdtEthereum,
            usdcEthereumAddr to DestinationType.UsdcEthereum,
            usdtBscAddr to DestinationType.UsdtBsc,
            usdcBscAddr to DestinationType.UsdcBsc,
            depositFor(DestinationType.UsdtBase) to DestinationType.UsdtBase,
            depositFor(DestinationType.UsdcBase) to DestinationType.UsdcBase,
            depositFor(DestinationType.UsdtArbitrum) to DestinationType.UsdtArbitrum,
            depositFor(DestinationType.UsdcArbitrum) to DestinationType.UsdcArbitrum,
            usdtTronAddr to DestinationType.UsdtTron,
            usdtTonAddr to DestinationType.UsdtTon,
            usdtSolanaAddr to DestinationType.UsdtSolana,
            usdcSolanaAddr to DestinationType.UsdcSolana,
            ethAddr to DestinationType.EthEthereum,
            address to DestinationType.BitcoinAddress
        )
        for ((addr, type) in rails) {
            val client = FakeClient()
            val caller = PaymentBuilder().addDestination(addr, type).build()
            val result = service(client, FixedSecret("rail-secret")).addPayment(caller)
            assertEquals(addr, caller.destinations.single().value)
            val posted = client.posted!!.destinations.single()
            assertTrue(posted.value != addr, type.wire)
            assertEquals(type, posted.type)
            assertEquals("rail-secret", result.secret)
            assertEquals(addr, AesEncryption.decrypt(posted.value, "rail-secret"))
        }
    }

    @Test
    fun `addPayment encrypts native eth and the request body never carries the address`() = runTest {
        val client = FakeClient()
        val result = service(client, FixedSecret("eth-secret"))
            .addPayment(PaymentBuilder().addDestination(ethAddr, DestinationType.EthEthereum).build())
        val posted = client.posted!!.destinations.single()
        assertEquals(DestinationType.EthEthereum, posted.type)
        assertEquals("eth-secret", result.secret)
        assertEquals(ethAddr, AesEncryption.decrypt(posted.value, "eth-secret"))
        // The body carries the ciphertext and never the address, in any letter case.
        val body = paymentToJson(client.posted!!).lowercase()
        assertTrue(body.contains("eth_ethereum"))
        assertFalse(body.contains(ethAddr.lowercase()))
        assertFalse(body.contains(ethAddr.substring(2).lowercase()))
    }

    @Test
    fun `addPayment bare 0x without type is unsupported`() = runTest {
        val client = FakeClient()
        assertFailsWith<BrantaPaymentException> {
            service(client).addPayment(PaymentBuilder().addDestination(usdtPolygonAddr).build())
        }
        assertNull(client.posted)
    }

    companion object {
        private const val usdtPolygonAddr = "0x278297528c32eCa01295B0d2135984d3442ec963"
        private const val usdcPolygonAddr = "0xAb5801a7D398351b8bE11C439e05C5B3259aeC9B"
        private const val usdtEthereumAddr = "0xBF5550253939187432Ef4dccE8089765d3DCb47f"
        private const val usdcEthereumAddr = "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48"
        private const val usdtBscAddr = "0x55d398326f99059fF775485246999027B3197955"
        private const val usdcBscAddr = "0x8AC76a51cc950d9822D68b83fE1Ad97B32Cd580d"
        private const val usdtTronAddr = "T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb"
        private const val tronContract = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
        private const val swappedTronAddr = "TBXSw8fM4jpQkGc6zZjsVABFpVN7UvXPdV"
        private const val usdtTonAddr = "EQDtFpEwcFAEcRe5mLVh2N6C0y-_tur3BYOM93pEZPw390by"
        private const val tonMaster = "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs"
        private const val swappedTonAddr = "UQDYzZmfsrGzhObKJUw4gzdeIxEai3jAFbiGKGwxvxHinf4K"
        private const val usdtSolanaAddr = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"
        private const val usdcSolanaAddr = "7EqQdEULxWcraVx3mXKFjc84LhCkMGZCkRuDofycyinf"
        private const val usdcSolanaRecipient = "H7yyW3Sf7DMRwpovc3DaAsJrkrZ7qxthwdxi45V1EgvA"
        private const val usdtSolanaRecipient = "DcMXDhhFJnoutz8oisA9XKUZRAarDVDqtpGjAcjxcQYL"
        private const val bc1LookingSolanaRecipient = "bc1Q7xqzJ8nVdh2YtqkRw3PfLmTs6BaUe9GcXz"
        private const val siblingUsdtAddr = "0x2222222222222222222222222222222222222222"
        private const val swappedPolygonAddr = "0x1111111111111111111111111111111111111111"
        private const val swappedEvmAddr = "0x3333333333333333333333333333333333333333"
        private const val ethAddr = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F"
        private const val swappedEthAddr = "0x2546BcD3c84621e976D8185a91A922aE77ECEc30"
    }
}
