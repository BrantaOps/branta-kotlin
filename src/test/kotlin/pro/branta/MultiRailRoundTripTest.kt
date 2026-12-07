package pro.branta

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import pro.branta.enums.VerifyStatus
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.stream.Stream

/** Live staging addPayment → verify for every rail. Skipped unless BRANTA_RUN_INTEGRATION=1 and BRANTA_API_KEY is set. */
class MultiRailRoundTripTest {
    private fun service(): BrantaService {
        val token = System.getenv("BRANTA_INTEGRATION_METRICS_TOKEN")
        val httpClient = if (token.isNullOrEmpty()) {
            defaultHttpClient()
        } else {
            defaultHttpClient().newBuilder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("X-Branta-Integration-Token", token).build())
            }.build()
        }
        return BrantaService(
            environment = BrantaEnvironment.Staging,
            apiKey = System.getenv("BRANTA_API_KEY"),
            httpClient = httpClient
        )
    }

    private fun rail(type: DestinationType): DestinationType.EvmTokenRail =
        DestinationType.EvmTokenRails.first { it.type == type }

    private fun urlQueryEscape(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    /** ERC-681 transfer URI for one EVM rail, as a wallet would show it. */
    private fun transferUri(type: DestinationType, recipient: String, encrypted: String, secret: String): String {
        val rail = rail(type)
        return "ethereum:${rail.contract}@${rail.chainId}/transfer?address=$recipient&uint256=1000000" +
            "&branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(secret)}"
    }

    private fun bitcoinUri(address: String, encrypted: String, secret: String): String =
        "bitcoin:$address?branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(secret)}"

    /** Mixed-case deposit per rail, so the lowercase-scan check differs from the stored text. */
    private fun depositFor(type: DestinationType): String {
        val index = DestinationType.EvmTokenRails.indexOfFirst { it.type == type } + 1
        val hex = index.toString(16)
        return "0xAb" + "1".repeat(38 - hex.length) + hex
    }

    @Test
    fun `bitcoin round trip`() = runBlocking {
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder().addDestination(BITCOIN, DestinationType.BitcoinAddress).setTtl(180).build()
        )
        val encrypted = added.payment.destinations.single().value
        assertNotEquals(BITCOIN, encrypted)

        val match = svc.verify(bitcoinUri(BITCOIN, encrypted, added.secret))
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(DestinationType.BitcoinAddress), match.matchedDestinations.map { it.type })
        assertEquals(BITCOIN, match.matchedDestinations.single().value)

        assertEquals(VerifyStatus.Tampered, svc.verify(bitcoinUri(BITCOIN_SWAPPED, encrypted, added.secret)).status)
        assertEquals(VerifyStatus.Unknown, svc.verify(BITCOIN).status)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("evmTypes")
    fun `evm rail round trips through erc681`(type: DestinationType) = runBlocking {
        val rail = rail(type)
        val address = depositFor(type)
        val svc = service()
        val added = svc.addPayment(PaymentBuilder().addDestination(address, type).setTtl(180).build())
        val encrypted = added.payment.destinations.single().value
        assertEquals(type, added.payment.destinations.single().type)
        assertNotEquals(address, encrypted)

        val match = svc.verify(transferUri(type, address, encrypted, added.secret))
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(type), match.matchedDestinations.map { it.type })
        assertEquals(address, match.matchedDestinations.single().value)

        val folded = svc.verify(transferUri(type, address.lowercase(), encrypted, added.secret))
        assertEquals(VerifyStatus.Match, folded.status)

        val tampered = svc.verify(transferUri(type, SWAPPED_EVM, encrypted, added.secret))
        assertEquals(VerifyStatus.Tampered, tampered.status)

        assertEquals(VerifyStatus.Unknown, svc.verify(address).status)
        val noBranta = svc.verify(
            "ethereum:${rail.contract}@${rail.chainId}/transfer?address=$address&uint256=1000000"
        )
        assertEquals(VerifyStatus.Unknown, noBranta.status)
    }

    /** Solana Pay transfer URI for one Solana rail, as a wallet would show it. */
    private fun solanaUri(type: DestinationType, recipient: String, encrypted: String, secret: String): String {
        val mint = DestinationType.SolanaTokenRails.first { it.type == type }.mint
        return "solana:$recipient?spl-token=$mint&amount=1" +
            "&branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(secret)}"
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("solanaCases")
    fun `solana rail round trips through solana pay`(type: DestinationType, recipient: String, swapped: String) = runBlocking {
        val mint = DestinationType.SolanaTokenRails.first { it.type == type }.mint
        val svc = service()
        val added = svc.addPayment(PaymentBuilder().addDestination(recipient, type).setTtl(180).build())
        val encrypted = added.payment.destinations.single().value
        assertEquals(type, added.payment.destinations.single().type)
        assertNotEquals(recipient, encrypted)

        val match = svc.verify(solanaUri(type, recipient, encrypted, added.secret))
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(type), match.matchedDestinations.map { it.type })
        assertEquals(recipient, match.matchedDestinations.single().value)

        val tampered = svc.verify(solanaUri(type, swapped, encrypted, added.secret))
        assertEquals(VerifyStatus.Tampered, tampered.status)

        assertEquals(VerifyStatus.Unknown, svc.verify(recipient).status)
        val noBranta = svc.verify("solana:$recipient?spl-token=$mint&amount=1")
        assertEquals(VerifyStatus.Unknown, noBranta.status)
    }

    @Test
    fun `a dual solana payment binds only the scanned token`() = runBlocking {
        val usdc = USDC_SOLANA_RECIPIENT
        val usdt = USDT_SOLANA_RECIPIENT
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder()
                .addDestination(usdc, DestinationType.UsdcSolana)
                .addDestination(usdt, DestinationType.UsdtSolana)
                .setTtl(180)
                .build()
        )
        val encryptedUsdc = added.payment.destinations.first { it.type == DestinationType.UsdcSolana }.value

        val matchUsdc = svc.verify(solanaUri(DestinationType.UsdcSolana, usdc, encryptedUsdc, added.secret))
        assertEquals(VerifyStatus.Match, matchUsdc.status)
        assertEquals(listOf(DestinationType.UsdcSolana), matchUsdc.matchedDestinations.map { it.type })
        assertTrue(matchUsdc.payments.single().destinations.first { it.type == DestinationType.UsdtSolana }.isEncrypted)

        // A USDT scan carrying the USDC ciphertext decrypts nothing, because the mint names the other rail.
        val cross = svc.verify(solanaUri(DestinationType.UsdtSolana, usdt, encryptedUsdc, added.secret))
        assertEquals(listOf(DestinationType.UsdtSolana), cross.matchedDestinations.map { it.type })
        assertTrue(cross.payments.single().destinations.first { it.type == DestinationType.UsdcSolana }.isEncrypted)

        val swapped = svc.verify(solanaUri(DestinationType.UsdcSolana, usdt, encryptedUsdc, added.secret))
        assertEquals(VerifyStatus.Tampered, swapped.status)
    }

    /** `tron:` transfer URI for USDT on Tron, as a wallet would show it. */
    private fun tronUri(recipient: String, encrypted: String, secret: String): String =
        "tron:$recipient?token=$TRON_CONTRACT" +
            "&branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(secret)}"

    @Test
    fun `tron rail round trips through tron uri`() = runBlocking {
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder().addDestination(TRON_RECIPIENT, DestinationType.UsdtTron).setTtl(180).build()
        )
        val encrypted = added.payment.destinations.single().value
        assertEquals(DestinationType.UsdtTron, added.payment.destinations.single().type)
        assertNotEquals(TRON_RECIPIENT, encrypted)

        val match = svc.verify(tronUri(TRON_RECIPIENT, encrypted, added.secret))
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(DestinationType.UsdtTron), match.matchedDestinations.map { it.type })
        assertEquals(TRON_RECIPIENT, match.matchedDestinations.single().value)

        val tampered = svc.verify(tronUri(TRON_SWAPPED, encrypted, added.secret))
        assertEquals(VerifyStatus.Tampered, tampered.status)
        val caseOnly = svc.verify(tronUri(TRON_RECIPIENT.replace('y', 'Y'), encrypted, added.secret))
        assertEquals(VerifyStatus.Tampered, caseOnly.status)

        assertEquals(VerifyStatus.Unknown, svc.verify(TRON_RECIPIENT).status)
        val noBranta = svc.verify("tron:$TRON_RECIPIENT?token=$TRON_CONTRACT")
        assertEquals(VerifyStatus.Unknown, noBranta.status)
        val noToken = svc.verify(
            "tron:$TRON_RECIPIENT?branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(added.secret)}"
        )
        assertEquals(VerifyStatus.Unknown, noToken.status)
    }

    /** `ton://transfer` jetton URI for USDT on TON, as a wallet would show it. */
    private fun tonUri(recipient: String, encrypted: String, secret: String): String =
        "ton://transfer/$recipient?jetton=$TON_MASTER" +
            "&branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(secret)}"

    @Test
    fun `ton rail round trips through ton transfer uri`() = runBlocking {
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder().addDestination(TON_RECIPIENT, DestinationType.UsdtTon).setTtl(180).build()
        )
        val encrypted = added.payment.destinations.single().value
        assertEquals(DestinationType.UsdtTon, added.payment.destinations.single().type)
        assertNotEquals(TON_RECIPIENT, encrypted)

        val match = svc.verify(tonUri(TON_RECIPIENT, encrypted, added.secret))
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(DestinationType.UsdtTon), match.matchedDestinations.map { it.type })
        assertEquals(TON_RECIPIENT, match.matchedDestinations.single().value)

        val tampered = svc.verify(tonUri(TON_SWAPPED, encrypted, added.secret))
        assertEquals(VerifyStatus.Tampered, tampered.status)
        val otherForm = svc.verify(tonUri("UQ" + TON_RECIPIENT.drop(2), encrypted, added.secret))
        assertEquals(VerifyStatus.Tampered, otherForm.status)

        assertEquals(VerifyStatus.Unknown, svc.verify(TON_RECIPIENT).status)
        val noBranta = svc.verify("ton://transfer/$TON_RECIPIENT?jetton=$TON_MASTER")
        assertEquals(VerifyStatus.Unknown, noBranta.status)
        val noJetton = svc.verify(
            "ton://transfer/$TON_RECIPIENT?branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(added.secret)}"
        )
        assertEquals(VerifyStatus.Unknown, noJetton.status)
    }

    /** Native ETH URI, `ethereum:<recipient>@1`, as a wallet would show it. */
    private fun ethUri(recipient: String, encrypted: String, secret: String): String =
        "ethereum:$recipient@1?value=1000000000000000000" +
            "&branta_id=${urlQueryEscape(encrypted)}&branta_secret=${urlQueryEscape(secret)}"

    @Test
    fun `native eth round trips through ethereum uri`() = runBlocking {
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder().addDestination(ETH_RECIPIENT, DestinationType.EthEthereum).setTtl(180).build()
        )
        val encrypted = added.payment.destinations.single().value
        assertEquals(DestinationType.EthEthereum, added.payment.destinations.single().type)
        assertNotEquals(ETH_RECIPIENT, encrypted)

        val match = svc.verify(ethUri(ETH_RECIPIENT, encrypted, added.secret))
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(DestinationType.EthEthereum), match.matchedDestinations.map { it.type })
        assertEquals(ETH_RECIPIENT, match.matchedDestinations.single().value)

        val folded = svc.verify(ethUri(ETH_RECIPIENT.lowercase(), encrypted, added.secret))
        assertEquals(VerifyStatus.Match, folded.status)

        val tampered = svc.verify(ethUri(ETH_SWAPPED, encrypted, added.secret))
        assertEquals(VerifyStatus.Tampered, tampered.status)

        assertEquals(VerifyStatus.Unknown, svc.verify(ETH_RECIPIENT).status)
        val noBranta = svc.verify("ethereum:$ETH_RECIPIENT@1?value=1000000000000000000")
        assertEquals(VerifyStatus.Unknown, noBranta.status)
    }

    @Test
    fun `spark invoice round trip`() = runBlocking {
        val invoice = sparkInvoice()
        val other = sparkInvoice()
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder().addDestination(invoice, DestinationType.SparkInvoice).setTtl(180).build()
        )
        val encrypted = added.payment.destinations.single().value
        assertEquals(DestinationType.SparkInvoice, added.payment.destinations.single().type)
        assertNotEquals(invoice, encrypted)

        val match = svc.verify(invoice)
        assertEquals(VerifyStatus.Match, match.status)
        assertEquals(listOf(DestinationType.SparkInvoice), match.matchedDestinations.map { it.type })
        assertEquals(invoice, match.matchedDestinations.single().value.lowercase())

        // A different invoice is a different derived lookup, so it is unknown.
        assertEquals(VerifyStatus.Unknown, svc.verify(other).status)
    }

    /** Long enough to be an invoice, with only Bech32 characters. `b` and `1` are not in the set. */
    private fun sparkInvoice(): String {
        val suffix = UUID.randomUUID().toString().replace("-", "").replace('1', 'q').replace('b', 'q')
        return "spark1" + "q".repeat(100) + suffix
    }

    @Test
    fun `an ethereum scan does not bind a polygon-only payment`() = runBlocking {
        val address = depositFor(DestinationType.UsdtPolygon)
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder().addDestination(address, DestinationType.UsdtPolygon).setTtl(180).build()
        )
        val encrypted = added.payment.destinations.single().value

        val cross = svc.verify(transferUri(DestinationType.UsdtEthereum, address, encrypted, added.secret))
        assertEquals(VerifyStatus.Unknown, cross.status)
        val correct = svc.verify(transferUri(DestinationType.UsdtPolygon, address, encrypted, added.secret))
        assertEquals(VerifyStatus.Match, correct.status)
    }

    @Test
    fun `a dual-token payment binds only the scanned token`() = runBlocking {
        val usdt = depositFor(DestinationType.UsdtEthereum)
        val usdc = depositFor(DestinationType.UsdcEthereum)
        val svc = service()
        val added = svc.addPayment(
            PaymentBuilder()
                .addDestination(usdt, DestinationType.UsdtEthereum)
                .addDestination(usdc, DestinationType.UsdcEthereum)
                .setTtl(180)
                .build()
        )
        val encryptedUsdt = added.payment.destinations.first { it.type == DestinationType.UsdtEthereum }.value

        val matchUsdt = svc.verify(transferUri(DestinationType.UsdtEthereum, usdt, encryptedUsdt, added.secret))
        assertEquals(VerifyStatus.Match, matchUsdt.status)
        assertEquals(listOf(DestinationType.UsdtEthereum), matchUsdt.matchedDestinations.map { it.type })
        assertTrue(matchUsdt.payments.single().destinations.first { it.type == DestinationType.UsdcEthereum }.isEncrypted)

        val swapped = svc.verify(transferUri(DestinationType.UsdtEthereum, SWAPPED_EVM, encryptedUsdt, added.secret))
        assertEquals(VerifyStatus.Tampered, swapped.status)
    }

    companion object {
        @JvmStatic
        @BeforeAll
        fun skipUnlessOptIn() {
            assumeTrue(System.getenv("BRANTA_RUN_INTEGRATION") == "1", "Live lookups skipped unless BRANTA_RUN_INTEGRATION=1")
            assumeTrue(!System.getenv("BRANTA_API_KEY").isNullOrEmpty(), "Live POST skipped unless BRANTA_API_KEY is set")
        }

        private const val BITCOIN = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"
        private const val TRON_CONTRACT = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
        private const val TRON_RECIPIENT = "T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb"
        private const val TRON_SWAPPED = "TD5gsCwxykWsLN9aPrq2TAfNjByuZKYp4E"
        private const val TON_MASTER = "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs"
        private const val TON_RECIPIENT = "EQDtFpEwcFAEcRe5mLVh2N6C0y-_tur3BYOM93pEZPw390by"
        private const val TON_SWAPPED = "UQDYzZmfsrGzhObKJUw4gzdeIxEai3jAFbiGKGwxvxHinf4K"
        private const val ETH_RECIPIENT = "0x278297528c32eCa01295B0d2135984d3442ec963"
        private const val ETH_SWAPPED = "0xAb5801a7D398351b8bE11C439e05C5B3259aeC9B"
        private const val BITCOIN_SWAPPED = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        private const val USDC_SOLANA_RECIPIENT = "H7yyW3Sf7DMRwpovc3DaAsJrkrZ7qxthwdxi45V1EgvA"
        private const val USDT_SOLANA_RECIPIENT = "DcMXDhhFJnoutz8oisA9XKUZRAarDVDqtpGjAcjxcQYL"
        private val SWAPPED_EVM = "0x" + "9".repeat(40)

        @JvmStatic
        fun evmTypes(): Stream<DestinationType> = DestinationType.EvmTokenRails.map { it.type }.stream()

        @JvmStatic
        fun solanaCases(): Stream<Arguments> = Stream.of(
            Arguments.of(DestinationType.UsdcSolana, USDC_SOLANA_RECIPIENT, USDT_SOLANA_RECIPIENT),
            Arguments.of(DestinationType.UsdtSolana, USDT_SOLANA_RECIPIENT, USDC_SOLANA_RECIPIENT)
        )
    }
}
