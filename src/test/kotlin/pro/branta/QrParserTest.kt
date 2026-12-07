package pro.branta

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import pro.branta.enums.DestinationType
import java.net.URI

class QrParserTest {
    @Test
    fun `control character inside the scheme still types the address`() {
        val parser = QrParser("bitcoi\tn:bc1qtest")
        assertEquals(DestinationType.BitcoinAddress, parser.destinationType)
        assertEquals("bc1qtest", parser.destination)
    }

    @Test
    fun `lnurl and lno are not destination types`() {
        assertNull(QrParser("lnurl1example").destinationType)
        assertNull(QrParser("lno1qqexample").destinationType)
        val offer = QrParser("bitcoin:bc1qmerchant?lno=lno1example")
        assertTrue(offer.hasUnverifiableInstruction)
        assertTrue(offer.destinations.none { it.value.startsWith("lno") })
    }

    @Test
    fun `plus in a query value stays a plus`() {
        val parser = QrParser("bitcoin:bc1qtest?branta_id=ab&branta_secret=a+b")
        assertEquals("a+b", parser.onChainEncryptionSecret)
    }

    @Test
    fun `tb1 and bcrt1 are bitcoin addresses`() {
        assertEquals(DestinationType.BitcoinAddress, QrParser("tb1qtest").destinationType)
        assertEquals(DestinationType.BitcoinAddress, QrParser("bcrt1qtest").destinationType)
    }

    @Test
    fun `encodeUriComponent matches encodeURIComponent`() {
        assertEquals("a%2Bb%2Fc%3D%20d!*'()~", encodeUriComponent("a+b/c= d!*'()~"))
    }

    private val baseUsdcContract = "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913"
    private val deposit = "0x1111111111111111111111111111111111111111"

    @Test
    fun `erc681 transfer binds the deposit and one token`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@8453/transfer?address=$deposit&uint256=1000000&branta_id=abc%2Bdef%3D&branta_secret=1234"
        )
        assertEquals(deposit, parser.destination)
        assertEquals(DestinationType.UsdcBase, parser.destinationType)
        assertEquals(1, parser.destinations.size)
        assertTrue(parser.destinations.single().secretKey)
        assertEquals(listOf(DestinationType.UsdcBase), parser.expectedSecretKeyTypes)
        assertEquals("abc+def=", parser.onChainEncryptionText)
        assertEquals("1234", parser.onChainEncryptionSecret)
    }

    @Test
    fun `every rail binds the deposit and one type`() {
        for (rail in DestinationType.EvmTokenRails) {
            val parser = QrParser(
                "ethereum:${rail.contract}@${rail.chainId}/transfer?address=$deposit&branta_id=a&branta_secret=b"
            )
            assertEquals(deposit, parser.destination, rail.type.wire)
            assertEquals(rail.type, parser.destinationType, rail.type.wire)
            assertEquals(listOf(rail.type), parser.expectedSecretKeyTypes, rail.type.wire)
        }
    }

    @Test
    fun `erc681 contract matches case-insensitively`() {
        val parser = QrParser("ethereum:${baseUsdcContract.lowercase()}@8453/transfer?address=$deposit")
        assertEquals(DestinationType.UsdcBase, parser.destinationType)
    }

    @Test
    fun `erc681 uint256 is not part of the binding`() {
        for (amount in listOf("1", "50000000", "999999999999999999999")) {
            val parser = QrParser("ethereum:$baseUsdcContract@8453/transfer?address=$deposit&uint256=$amount")
            assertEquals(deposit, parser.destination, amount)
            assertEquals(DestinationType.UsdcBase, parser.destinationType, amount)
        }
    }

    @Test
    fun `erc681 tolerates one leading slash and an upper-case scheme`() {
        assertEquals(
            DestinationType.UsdcBase,
            QrParser("ethereum:/$baseUsdcContract@8453/transfer?address=$deposit").destinationType
        )
        assertEquals(
            DestinationType.UsdcBase,
            QrParser("ETHEREUM:$baseUsdcContract@8453/transfer?address=$deposit").destinationType
        )
    }

    @Test
    fun `erc681 accepts an upper-case 0X deposit prefix`() {
        val parser = QrParser("ethereum:$baseUsdcContract@8453/transfer?address=0X${deposit.substring(2)}")
        assertEquals(DestinationType.UsdcBase, parser.destinationType)
    }

    @Test
    fun `erc681 first address param wins`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@8453/transfer?address=$deposit&address=0x${"f".repeat(40)}"
        )
        assertEquals(deposit, parser.destination)
    }

    @Test
    fun `percent-encoded ampersand stays inside branta_id`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@8453/transfer?address=$deposit&branta_id=a%26b&branta_secret=s"
        )
        assertEquals("a&b", parser.onChainEncryptionText)
        assertEquals("s", parser.onChainEncryptionSecret)
    }

    @Test
    fun `erc681 params in the fragment are not read`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@8453/transfer?address=$deposit#&branta_id=abc&branta_secret=1234"
        )
        assertEquals(DestinationType.UsdcBase, parser.destinationType)
        assertNull(parser.onChainEncryptionText)
    }

    @Test
    fun `a query after a fragment is not read`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@8453/transfer#x?address=$deposit&branta_id=a&branta_secret=b"
        )
        assertNull(parser.destinationType)
        assertNull(parser.onChainEncryptionText)
        assertTrue(parser.expectedSecretKeyTypes.isEmpty())
    }

    @Test
    fun `a fragment after the query is dropped`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@8453/transfer?address=$deposit&branta_id=a&branta_secret=b#address=0x2"
        )
        assertEquals(deposit, parser.destination)
        assertEquals("a", parser.onChainEncryptionText)
        assertEquals("b", parser.onChainEncryptionSecret)
    }

    @Test
    fun `bitcoin query after a fragment is not read`() {
        val parser = QrParser("bitcoin:bc1qtest#x?branta_id=a&branta_secret=b")
        assertNull(parser.onChainEncryptionText)
        val ok = QrParser("bitcoin:bc1qtest?branta_id=a&branta_secret=b#frag")
        assertEquals("b", ok.onChainEncryptionSecret)
    }

    @Test
    fun `erc681 chain id beyond 15 digits is untyped`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@${"9".repeat(5000)}/transfer?address=$deposit"
        )
        assertNull(parser.destinationType)
    }

    @Test
    fun `erc681 leading-zero chain id still selects the rail`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@${"0".repeat(4500)}8453/transfer?address=$deposit"
        )
        assertEquals(DestinationType.UsdcBase, parser.destinationType)
    }

    @Test
    fun `incomplete erc681 forms do not bind`() {
        val forms = listOf(
            // No chain id.
            "ethereum:$baseUsdcContract/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            // Payment-request prefix and ENS-style forms.
            "ethereum:pay-$baseUsdcContract@8453/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            "ethereum:vitalik.eth@8453/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            // // makes the contract an authority, not a path.
            "ethereum://$baseUsdcContract@8453/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            // Only transfer is a payment. approve and transferFrom are not.
            "ethereum:$baseUsdcContract@8453/approve?address=$deposit&branta_id=abc&branta_secret=1234",
            "ethereum:$baseUsdcContract@8453/transferFrom?address=$deposit&branta_id=abc&branta_secret=1234",
            // Path parameters after the function name.
            "ethereum:$baseUsdcContract@8453/transfer;x=1?address=$deposit&branta_id=abc&branta_secret=1234",
            // Chain id forms that are not plain digits.
            "ethereum:$baseUsdcContract@0x2105/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            "ethereum:$baseUsdcContract@-8453/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            "ethereum:$baseUsdcContract@+8453/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            "ethereum:$baseUsdcContract@/transfer?address=$deposit&branta_id=abc&branta_secret=1234",
            // No address, a truncated address, or an ENS recipient.
            "ethereum:$baseUsdcContract@8453/transfer?branta_id=abc&branta_secret=1234",
            "ethereum:$baseUsdcContract@8453/transfer?address=0x1234&branta_id=abc&branta_secret=1234",
            "ethereum:$baseUsdcContract@8453/transfer?address=vitalik.eth&branta_id=abc&branta_secret=1234"
        )
        for (uri in forms) {
            val parser = QrParser(uri)
            assertNull(parser.destinationType, uri)
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), uri)
            assertNull(parser.onChainEncryptionText, uri)
            assertFalse(parser.destinations.first().secretKey, uri)
        }
    }

    @Test
    fun `unknown contract does not bind`() {
        val parser = QrParser(
            "ethereum:0x${"2".repeat(40)}@8453/transfer?address=$deposit&branta_id=a&branta_secret=b"
        )
        assertNull(parser.destinationType)
        assertNull(parser.onChainEncryptionText)
    }

    @Test
    fun `a contract on the wrong chain does not bind`() {
        val parser = QrParser(
            "ethereum:$baseUsdcContract@1/transfer?address=$deposit&branta_id=a&branta_secret=b"
        )
        assertNull(parser.destinationType)
        assertNull(parser.onChainEncryptionText)
    }

    @Test
    fun `unparseable authority is an untyped destination`() {
        val parser = QrParser("ethereum://[bad/transfer")
        assertNull(parser.destinationType)
        assertEquals("ethereum://[bad/transfer", parser.destination)
        // Other schemes never throw either. They carry no Branta params.
        assertNull(QrParser("bitcoin://[bad").onChainEncryptionText)
    }

    @Test
    fun `removed chain schemes do not bind`() {
        for (scheme in listOf("pol", "eth", "bsc", "ton", "sol")) {
            val text = "$scheme:0x278297528c32eCa01295B0d2135984d3442ec963?value=50&branta_id=abc&branta_secret=1234"
            val parser = QrParser(text)
            assertEquals(text, parser.destination, scheme)
            assertNull(parser.destinationType, scheme)
            assertFalse(parser.destinations.single().secretKey, scheme)
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), scheme)
            assertFalse(parser.hasBrantaParams(), scheme)
        }
    }

    private val usdcMint = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    private val usdtMint = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"
    private val solRecipient = "DcMXDhhFJnoutz8oisA9XKUZRAarDVDqtpGjAcjxcQYL"

    @Test
    fun `solana pay transfer binds the recipient and one token`() {
        for ((mint, type) in listOf(usdcMint to DestinationType.UsdcSolana, usdtMint to DestinationType.UsdtSolana)) {
            val parser = QrParser(
                "solana:$solRecipient?spl-token=$mint&amount=1.5&branta_id=abc%2Bdef%3D&branta_secret=1234"
            )
            assertEquals(solRecipient, parser.destination, type.wire)
            assertEquals(type, parser.destinationType)
            assertEquals(1, parser.destinations.size)
            assertTrue(parser.destinations.single().secretKey)
            assertEquals(listOf(type), parser.expectedSecretKeyTypes)
            assertEquals("abc+def=", parser.onChainEncryptionText)
            assertEquals("1234", parser.onChainEncryptionSecret)
            assertFalse(parser.hasUnverifiableInstruction)
        }
    }

    @Test
    fun `every solana rail binds the recipient and one type`() {
        for (rail in DestinationType.SolanaTokenRails) {
            val parser = QrParser("solana:$solRecipient?spl-token=${rail.mint}&branta_id=a&branta_secret=b")
            assertEquals(solRecipient, parser.destination, rail.type.wire)
            assertEquals(rail.type, parser.destinationType, rail.type.wire)
            assertEquals(listOf(rail.type), parser.expectedSecretKeyTypes, rail.type.wire)
        }
    }

    @Test
    fun `solana pay amount is not part of the binding`() {
        for (amount in listOf("1", "0.000001", "999999999999", "abc", "")) {
            val parser = QrParser("solana:$solRecipient?spl-token=$usdcMint&amount=$amount&label=x&memo=y")
            assertEquals(solRecipient, parser.destination, amount)
            assertEquals(DestinationType.UsdcSolana, parser.destinationType, amount)
            assertEquals(1, parser.destinations.size, amount)
            assertFalse(parser.hasUnverifiableInstruction, amount)
        }
    }

    @Test
    fun `solana pay scheme and query keys are case-insensitive`() {
        val parser = QrParser("SOLANA:$solRecipient?SPL-TOKEN=$usdtMint&Branta_Id=abc&BRANTA_SECRET=1234")
        assertEquals(solRecipient, parser.destination)
        assertEquals(DestinationType.UsdtSolana, parser.destinationType)
        assertEquals("abc", parser.onChainEncryptionText)
        assertEquals("1234", parser.onChainEncryptionSecret)
        assertEquals(DestinationType.UsdcSolana, QrParser("Solana:$solRecipient?spl-token=$usdcMint").destinationType)
    }

    @Test
    fun `solana pay first repeated key wins`() {
        val parser = QrParser(
            "solana:$solRecipient?spl-token=$usdtMint&spl-token=$usdcMint" +
                "&branta_id=ID1&branta_id=ID2&branta_secret=SEC1&branta_secret=SEC2"
        )
        assertEquals(DestinationType.UsdtSolana, parser.destinationType)
        assertEquals("ID1", parser.onChainEncryptionText)
        assertEquals("SEC1", parser.onChainEncryptionSecret)
    }

    @Test
    fun `solana pay params in the fragment are not read`() {
        val hashed = QrParser("solana:$solRecipient?spl-token=$usdcMint#&branta_id=abc&branta_secret=1234")
        assertEquals(DestinationType.UsdcSolana, hashed.destinationType)
        assertNull(hashed.onChainEncryptionText)

        // A "?" inside the fragment is not a query, so there is no mint and nothing binds.
        val fragmentQuery = QrParser("solana:$solRecipient#?spl-token=$usdcMint&branta_id=a&branta_secret=b")
        assertNull(fragmentQuery.destinationType)
        assertTrue(fragmentQuery.expectedSecretKeyTypes.isEmpty())
        assertNull(fragmentQuery.onChainEncryptionText)

        val trailing = QrParser(
            "solana:$solRecipient?spl-token=$usdcMint&branta_id=a&branta_secret=b#amount=2"
        )
        assertEquals(solRecipient, trailing.destination)
        assertEquals("b", trailing.onChainEncryptionSecret)
    }

    @Test
    fun `solana pay forms that do not bind`() {
        val query = "branta_id=abc&branta_secret=1234"
        val forms = listOf(
            // Native SOL has no spl-token.
            "solana:$solRecipient?amount=1&$query",
            "solana:$solRecipient?$query",
            "solana:$solRecipient&$query",
            // Mints that are not listed, or that differ only in case.
            "solana:$solRecipient?spl-token=$solRecipient&$query",
            "solana:$solRecipient?spl-token=${usdtMint.lowercase()}&$query",
            "solana:$solRecipient?spl-token=${usdtMint.uppercase()}&$query",
            "solana:$solRecipient?spl-token=&$query",
            // Transaction request.
            "solana:https://example.com/pay?spl-token=$usdcMint&$query",
            "solana:https%3A%2F%2Fexample.com%2Fpay?spl-token=$usdcMint&$query",
            // Recipient is empty, has a leading slash, or is not base58.
            "solana:?spl-token=$usdcMint&$query",
            "solana:/$solRecipient?spl-token=$usdcMint&$query",
            "solana://$solRecipient?spl-token=$usdcMint&$query",
            "solana:${solRecipient.dropLast(1)}0?spl-token=$usdcMint&$query",
            "solana:${solRecipient.dropLast(1)}O?spl-token=$usdcMint&$query",
            "solana:${solRecipient.dropLast(1)}I?spl-token=$usdcMint&$query",
            "solana:${solRecipient.dropLast(1)}l?spl-token=$usdcMint&$query",
            // A percent-encoded path is not decoded.
            "solana:${solRecipient.dropLast(1)}%4C?spl-token=$usdcMint&$query",
            // Recipient length outside 32 to 44.
            "solana:${"1".repeat(31)}?spl-token=$usdcMint&$query",
            "solana:${"1".repeat(45)}?spl-token=$usdcMint&$query",
            // Wrong scheme.
            "sol:$solRecipient?spl-token=$usdcMint&$query"
        )
        for (uri in forms) {
            val parser = QrParser(uri)
            assertNull(parser.destinationType, uri)
            assertEquals(uri, parser.destination, uri)
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), uri)
            assertNull(parser.onChainEncryptionText, uri)
            assertNull(parser.onChainEncryptionSecret, uri)
            assertFalse(parser.destinations.single().secretKey, uri)
        }
    }

    @Test
    fun `solana pay recipient length bounds bind`() {
        for (length in listOf(32, 44)) {
            val recipient = "A".repeat(length)
            val parser = QrParser("solana:$recipient?spl-token=$usdcMint&branta_id=a&branta_secret=b")
            assertEquals(recipient, parser.destination, "$length")
            assertEquals(DestinationType.UsdcSolana, parser.destinationType, "$length")
        }
    }

    @Test
    fun `unparseable solana pay is an untyped destination`() {
        val parser = QrParser("solana://[bad/transfer")
        assertNull(parser.destinationType)
        assertEquals("solana://[bad/transfer", parser.destination)
        assertTrue(parser.expectedSecretKeyTypes.isEmpty())
        assertNull(parser.onChainEncryptionText)
    }

    private val tronContract = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
    private val tronRecipient = "T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb"

    @Test
    fun `tron transfer binds the recipient and one type`() {
        val parser = QrParser(
            "tron:$tronRecipient?token=$tronContract&amount=1.5&branta_id=abc%2Bdef%3D&branta_secret=1234"
        )
        assertEquals(tronRecipient, parser.destination)
        assertEquals(DestinationType.UsdtTron, parser.destinationType)
        assertEquals(1, parser.destinations.size)
        assertTrue(parser.destinations.single().secretKey)
        assertEquals(listOf(DestinationType.UsdtTron), parser.expectedSecretKeyTypes)
        assertEquals("abc+def=", parser.onChainEncryptionText)
        assertEquals("1234", parser.onChainEncryptionSecret)
        assertFalse(parser.hasUnverifiableInstruction)
    }

    @Test
    fun `every tron rail binds the recipient and one type`() {
        for (rail in DestinationType.TronTokenRails) {
            val parser = QrParser("tron:$tronRecipient?token=${rail.contract}&branta_id=a&branta_secret=b")
            assertEquals(tronRecipient, parser.destination, rail.type.wire)
            assertEquals(rail.type, parser.destinationType, rail.type.wire)
            assertEquals(listOf(rail.type), parser.expectedSecretKeyTypes, rail.type.wire)
        }
    }

    @Test
    fun `tron keeps the recipient case, and the amount is not bound`() {
        for (amount in listOf("1", "0.000001", "999999999999", "abc", "")) {
            val parser = QrParser("tron:$tronRecipient?token=$tronContract&amount=$amount&branta_id=a&branta_secret=b")
            assertEquals(tronRecipient, parser.destination, amount)
            assertEquals(DestinationType.UsdtTron, parser.destinationType, amount)
            assertEquals(1, parser.destinations.size, amount)
        }
    }

    @Test
    fun `tron scheme and query keys are case-insensitive`() {
        val parser = QrParser("TRON:$tronRecipient?TOKEN=$tronContract&Branta_Id=abc&BRANTA_SECRET=1234")
        assertEquals(tronRecipient, parser.destination)
        assertEquals(DestinationType.UsdtTron, parser.destinationType)
        assertEquals("abc", parser.onChainEncryptionText)
        assertEquals("1234", parser.onChainEncryptionSecret)
        assertEquals(DestinationType.UsdtTron, QrParser("Tron:$tronRecipient?token=$tronContract").destinationType)
    }

    @Test
    fun `tron first repeated key wins`() {
        val parser = QrParser(
            "tron:$tronRecipient?token=$tronContract&token=${tronContract.lowercase()}" +
                "&branta_id=ID1&branta_id=ID2&branta_secret=SEC1&branta_secret=SEC2"
        )
        assertEquals(DestinationType.UsdtTron, parser.destinationType)
        assertEquals("ID1", parser.onChainEncryptionText)
        assertEquals("SEC1", parser.onChainEncryptionSecret)

        // The first token is the unlisted one, so nothing binds.
        val first = QrParser("tron:$tronRecipient?token=${tronContract.lowercase()}&token=$tronContract&branta_id=a&branta_secret=b")
        assertNull(first.destinationType)
    }

    @Test
    fun `tron params in the fragment are not read`() {
        val hashed = QrParser("tron:$tronRecipient?token=$tronContract#&branta_id=abc&branta_secret=1234")
        assertEquals(DestinationType.UsdtTron, hashed.destinationType)
        assertNull(hashed.onChainEncryptionText)

        // A "?" inside the fragment is not a query, so there is no token and nothing binds.
        val fragmentQuery = QrParser("tron:$tronRecipient#?token=$tronContract&branta_id=a&branta_secret=b")
        assertNull(fragmentQuery.destinationType)
        assertTrue(fragmentQuery.expectedSecretKeyTypes.isEmpty())
        assertNull(fragmentQuery.onChainEncryptionText)

        val trailing = QrParser("tron:$tronRecipient?token=$tronContract&branta_id=a&branta_secret=b#amount=2")
        assertEquals(tronRecipient, trailing.destination)
        assertEquals("b", trailing.onChainEncryptionSecret)
    }

    @Test
    fun `tron forms that do not bind`() {
        val query = "branta_id=abc&branta_secret=1234"
        val forms = listOf(
            // Native TRX has no token.
            "tron:$tronRecipient?amount=1&$query",
            "tron:$tronRecipient?$query",
            "tron:$tronRecipient&$query",
            "tron:$tronRecipient?token=&$query",
            // Contracts that are not listed, or that differ only in case.
            "tron:$tronRecipient?token=$tronRecipient&$query",
            "tron:$tronRecipient?token=${tronContract.lowercase()}&$query",
            "tron:$tronRecipient?token=${tronContract.uppercase()}&$query",
            // A URL is not a recipient.
            "tron:https://example.com/pay?token=$tronContract&$query",
            "tron:https%3A%2F%2Fexample.com%2Fpay?token=$tronContract&$query",
            // Recipient is empty, short, long, or has the wrong first character.
            "tron:?token=$tronContract&$query",
            "tron:${tronRecipient.dropLast(1)}?token=$tronContract&$query",
            "tron:${tronRecipient}x?token=$tronContract&$query",
            "tron:${tronRecipient.drop(1)}?token=$tronContract&$query",
            "tron:B${tronRecipient.drop(1)}?token=$tronContract&$query",
            "tron:t${tronRecipient.drop(1)}?token=$tronContract&$query",
            // Not base58.
            "tron:${tronRecipient.dropLast(1)}0?token=$tronContract&$query",
            "tron:${tronRecipient.dropLast(1)}O?token=$tronContract&$query",
            "tron:${tronRecipient.dropLast(1)}I?token=$tronContract&$query",
            "tron:${tronRecipient.dropLast(1)}l?token=$tronContract&$query",
            // Slashes are not stripped, and the path is not percent-decoded.
            "tron:/$tronRecipient?token=$tronContract&$query",
            "tron://$tronRecipient?token=$tronContract&$query",
            "tron:$tronRecipient/?token=$tronContract&$query",
            "tron:%54${tronRecipient.drop(1)}?token=$tronContract&$query",
            // Wrong scheme.
            "trx:$tronRecipient?token=$tronContract&$query"
        )
        for (uri in forms) {
            val parser = QrParser(uri)
            assertNull(parser.destinationType, uri)
            assertEquals(uri, parser.destination, uri)
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), uri)
            assertNull(parser.onChainEncryptionText, uri)
            assertNull(parser.onChainEncryptionSecret, uri)
            assertFalse(parser.destinations.single().secretKey, uri)
        }
    }

    @Test
    fun `unparseable tron is an untyped destination`() {
        val parser = QrParser("tron://[bad/transfer")
        assertNull(parser.destinationType)
        assertEquals("tron://[bad/transfer", parser.destination)
        assertTrue(parser.expectedSecretKeyTypes.isEmpty())
        assertNull(parser.onChainEncryptionText)
    }

    // ---- Native ETH

    /** One row of `fixtures/native-eth-uris.json`, the vector list shared by every Branta SDK. */
    private class EthVector(
        val name: String,
        val uri: String,
        val bound: Boolean,
        val address: String?,
        val id: String?,
        val secret: String?
    )

    private fun ethVectors(): List<EthVector> {
        val stream = checkNotNull(QrParserTest::class.java.getResourceAsStream("/fixtures/native-eth-uris.json")) {
            "fixtures/native-eth-uris.json is missing from the test resources"
        }
        val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
        return Json.parseToJsonElement(text).jsonObject.getValue("vectors").jsonArray.map { element ->
            val vector = element.jsonObject
            EthVector(
                name = vector.getValue("name").jsonPrimitive.content,
                uri = vector.getValue("uri").jsonPrimitive.content,
                bound = vector.getValue("bound").jsonPrimitive.boolean,
                address = vector["address"]?.jsonPrimitive?.contentOrNull,
                id = vector["id"]?.jsonPrimitive?.contentOrNull,
                secret = vector["secret"]?.jsonPrimitive?.contentOrNull
            )
        }
    }

    private fun assertEthVector(vector: EthVector) {
        val parser = QrParser(vector.uri)
        val name = vector.name
        if (vector.bound) {
            assertEquals(1, parser.destinations.size, name)
            val destination = parser.destinations.single()
            assertEquals(vector.address, destination.value, name)
            assertEquals(DestinationType.EthEthereum, destination.type, name)
            assertTrue(destination.secretKey, name)
            assertEquals(listOf(DestinationType.EthEthereum), parser.expectedSecretKeyTypes, name)
            assertEquals(vector.id, parser.onChainEncryptionText, name)
            assertEquals(vector.secret, parser.onChainEncryptionSecret, name)
            assertFalse(parser.hasUnverifiableInstruction, name)
        } else {
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), name)
            assertNull(parser.onChainEncryptionText, name)
            assertNull(parser.onChainEncryptionSecret, name)
            assertTrue(parser.destinations.none { it.secretKey }, name)
            assertTrue(parser.destinations.none { it.type != null }, name)
        }
    }

    @Test
    fun `native eth fixture has every shared vector`() {
        val vectors = ethVectors()
        assertEquals(38, vectors.size)
        assertEquals(10, vectors.count { it.bound })
        assertEquals(28, vectors.count { !it.bound })
        assertEquals(vectors.size, vectors.map { it.name }.toSet().size)
    }

    /** One named case per vector, so a failure names the vector. */
    @TestFactory
    fun `native eth vectors from the shared fixture`(): List<DynamicTest> =
        ethVectors().map { vector ->
            DynamicTest.dynamicTest("${if (vector.bound) "bound" else "not bound"}: ${vector.name}") {
                assertEthVector(vector)
            }
        }

    @Test
    fun `native eth does not change token transfers`() {
        val rail = DestinationType.EvmTokenRails.first()
        val recipient = "0x278297528c32eCa01295B0d2135984d3442ec963"
        val parser = QrParser(
            "ethereum:${rail.contract}@${rail.chainId}/transfer?address=$recipient&uint256=1&branta_id=abc&branta_secret=sec"
        )
        assertEquals(recipient, parser.destination)
        assertEquals(rail.type, parser.destinationType)
        assertEquals(listOf(rail.type), parser.expectedSecretKeyTypes)
        assertEquals("abc", parser.onChainEncryptionText)
        assertEquals("sec", parser.onChainEncryptionSecret)
    }

    @Test
    fun `a token uri for every evm rail never binds eth_ethereum`() {
        for (rail in DestinationType.EvmTokenRails) {
            val parser = QrParser(
                "ethereum:${rail.contract}@${rail.chainId}/transfer?address=0x278297528c32eCa01295B0d2135984d3442ec963" +
                    "&branta_id=abc&branta_secret=sec"
            )
            assertEquals(listOf(rail.type), parser.expectedSecretKeyTypes, rail.type.wire)
            assertTrue(DestinationType.EthEthereum !in parser.expectedSecretKeyTypes, rail.type.wire)
            assertTrue(parser.destinations.none { it.type == DestinationType.EthEthereum }, rail.type.wire)
        }
    }

    @Test
    fun `native eth reaches the raw shape check when java net URI rejects the text`() {
        val recipient = "0x278297528c32eCa01295B0d2135984d3442ec963"
        val tail = "branta_id=abc%2Bdef%3D&branta_secret=sec"

        // Bound: a malformed escape or a space in an unrelated value does not hide the native shape.
        val bound = listOf(
            "ethereum:$recipient@1?value=%ZZ&$tail",
            "ethereum:$recipient@1?label=My Shop&$tail",
            // A key that does not decode is compared as written, so it is not the address key.
            "ethereum:$recipient@1?%ZZaddress=1&$tail"
        )
        for (text in bound) {
            assertTrue(runCatching { URI(text) }.isFailure, text)
            val parser = QrParser(text)
            assertEquals(recipient, parser.destination, text)
            assertEquals(DestinationType.EthEthereum, parser.destinationType, text)
            assertEquals(listOf(DestinationType.EthEthereum), parser.expectedSecretKeyTypes, text)
            assertEquals("abc+def=", parser.onChainEncryptionText, text)
            assertEquals("sec", parser.onChainEncryptionSecret, text)
        }

        // Not bound: the address key is still found, and no other shape is recovered through the gate.
        val notBound = listOf(
            "ethereum:$recipient@1?address=%ZZ&$tail",
            "ethereum:$recipient@1?value=%ZZ&ADDRESS=$recipient&$tail",
            "ethereum:$recipient@1?%61ddress=%ZZ&$tail",
            "ethereum:$recipient@1/transfer?value=%ZZ&$tail",
            "ethereum:$recipient@137?value=%ZZ&$tail",
            "ethereum:0X${recipient.substring(2)}@1?value=%ZZ&$tail",
            "ethereum:${DestinationType.EvmTokenRails.first().contract}@1/transfer?address=$recipient&value=%ZZ&$tail"
        )
        for (text in notBound) {
            assertTrue(runCatching { URI(text) }.isFailure, text)
            val parser = QrParser(text)
            assertEquals(text, parser.destination, text)
            assertNull(parser.destinationType, text)
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), text)
            assertNull(parser.onChainEncryptionText, text)
            assertNull(parser.onChainEncryptionSecret, text)
            assertTrue(parser.destinations.none { it.secretKey }, text)
        }
    }

    private val tonMaster = "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs"
    private val tonRecipient = "UQDYzZmfsrGzhObKJUw4gzdeIxEai3jAFbiGKGwxvxHinf4K"

    @Test
    fun `ton transfer binds the recipient and one type`() {
        val parser = QrParser(
            "ton://transfer/$tonRecipient?jetton=$tonMaster&amount=5000&text=hello" +
                "&branta_id=abc%2Bdef%3D&branta_secret=sec"
        )
        assertEquals(tonRecipient, parser.destination)
        assertEquals(DestinationType.UsdtTon, parser.destinationType)
        assertEquals(1, parser.destinations.size)
        assertTrue(parser.destinations.single().secretKey)
        assertEquals(listOf(DestinationType.UsdtTon), parser.expectedSecretKeyTypes)
        assertEquals("abc+def=", parser.onChainEncryptionText)
        assertEquals("sec", parser.onChainEncryptionSecret)
        assertFalse(parser.hasUnverifiableInstruction)
    }

    @Test
    fun `every ton rail binds the recipient and one type`() {
        for (rail in DestinationType.TonTokenRails) {
            val parser = QrParser("ton://transfer/$tonRecipient?jetton=${rail.master}&branta_id=a&branta_secret=b")
            assertEquals(tonRecipient, parser.destination, rail.type.wire)
            assertEquals(rail.type, parser.destinationType, rail.type.wire)
            assertEquals(listOf(rail.type), parser.expectedSecretKeyTypes, rail.type.wire)
        }
    }

    @Test
    fun `ton keeps the recipient case and the first repeated key wins, and the fragment is ignored`() {
        val parser = QrParser(
            "TON://transfer/$tonRecipient?JETTON=$tonMaster&jetton=$tonRecipient" +
                "&branta_id=id&branta_secret=sec#jetton=$tonRecipient"
        )
        assertEquals(tonRecipient, parser.destination)
        assertEquals(DestinationType.UsdtTon, parser.destinationType)
        assertEquals(DestinationType.UsdtTon, QrParser("Ton://transfer/$tonRecipient?jetton=$tonMaster").destinationType)

        // The first jetton is the unlisted one, so nothing binds.
        val first = QrParser("ton://transfer/$tonRecipient?jetton=$tonRecipient&jetton=$tonMaster&branta_id=a&branta_secret=b")
        assertNull(first.destinationType)

        // A "?" inside the fragment is not a query.
        val fragmentQuery = QrParser("ton://transfer/$tonRecipient#?jetton=$tonMaster&branta_id=a&branta_secret=b")
        assertNull(fragmentQuery.destinationType)
        assertNull(fragmentQuery.onChainEncryptionText)
    }

    @Test
    fun `ton ignores text, bin and exp`() {
        val parser = QrParser(
            "ton://transfer/$tonRecipient?jetton=$tonMaster&amount=1&text=x&bin=te6cc&exp=1900000000" +
                "&branta_id=id&branta_secret=sec"
        )
        assertEquals(tonRecipient, parser.destination)
        assertEquals(DestinationType.UsdtTon, parser.destinationType)
        assertEquals(1, parser.destinations.size)
    }

    @Test
    fun `ton forms that do not bind`() {
        val query = "branta_id=abc&branta_secret=1234"
        val forms = listOf(
            // Native Toncoin has no jetton, and other masters are not listed.
            "ton://transfer/$tonRecipient?amount=5000&$query",
            "ton://transfer/$tonRecipient?jetton=&$query",
            "ton://transfer/$tonRecipient?jetton=$tonRecipient&$query",
            "ton://transfer/$tonRecipient?jetton=${tonMaster.lowercase()}&$query",
            "ton://transfer/$tonRecipient?jetton=${tonMaster.uppercase()}&$query",
            // Recipient is 47 or 49 characters, a raw address, or empty.
            "ton://transfer/${tonRecipient.drop(1)}?jetton=$tonMaster&$query",
            "ton://transfer/${tonRecipient}A?jetton=$tonMaster&$query",
            "ton://transfer/0:83dfd552e63729b472fcbcc8c45ebcc6691702558b68ec7527e1ba403a0f31a8?jetton=$tonMaster&$query",
            "ton://transfer/?jetton=$tonMaster&$query",
            // 48 characters, but not base64url.
            "ton://transfer/${tonRecipient.dropLast(1)}+?jetton=$tonMaster&$query",
            "ton://transfer/${tonRecipient.dropLast(1)}=?jetton=$tonMaster&$query",
            "ton://transfer/${tonRecipient.dropLast(1)}%?jetton=$tonMaster&$query",
            // Slashes are not stripped, and the path is not percent-decoded.
            "ton://transfer/$tonRecipient/?jetton=$tonMaster&$query",
            "ton://transfer//$tonRecipient?jetton=$tonMaster&$query",
            "ton://transfer/%55${tonRecipient.drop(1)}?jetton=$tonMaster&$query",
            // Any host but `transfer`, or no host.
            "ton://send/$tonRecipient?jetton=$tonMaster&$query",
            "ton://Transfer/$tonRecipient?jetton=$tonMaster&$query",
            "ton://transfer@evil.example/$tonRecipient?jetton=$tonMaster&$query",
            "ton://transfer:80/$tonRecipient?jetton=$tonMaster&$query",
            "ton://transfer.example/$tonRecipient?jetton=$tonMaster&$query",
            "ton://transfer?jetton=$tonMaster&$query",
            "ton:$tonRecipient?jetton=$tonMaster&$query",
            "ton:transfer/$tonRecipient?jetton=$tonMaster&$query",
            "ton://$tonRecipient?jetton=$tonMaster&$query",
            "ton:///transfer/$tonRecipient?jetton=$tonMaster&$query",
            // Wrong scheme.
            "tonkeeper://transfer/$tonRecipient?jetton=$tonMaster&$query"
        )
        for (uri in forms) {
            val parser = QrParser(uri)
            assertNull(parser.destinationType, uri)
            assertEquals(uri, parser.destination, uri)
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), uri)
            assertNull(parser.onChainEncryptionText, uri)
            assertNull(parser.onChainEncryptionSecret, uri)
            assertFalse(parser.destinations.single().secretKey, uri)
        }
    }

    @Test
    fun `ton does not bind userinfo, port, host case or dot segments`() {
        val other = "EQDtFpEwcFAEcRe5mLVh2N6C0y-_tur3BYOM93pEZPw390by"
        val query = "jetton=$tonMaster&branta_id=abc&branta_secret=1234"

        // Positive control: the plain form still binds.
        val control = QrParser("ton://transfer/$tonRecipient?$query")
        assertEquals(tonRecipient, control.destination)
        assertEquals(DestinationType.UsdtTon, control.destinationType)
        assertEquals(listOf(DestinationType.UsdtTon), control.expectedSecretKeyTypes)
        assertEquals("abc", control.onChainEncryptionText)
        assertEquals("1234", control.onChainEncryptionSecret)

        val forms = listOf(
            // Userinfo, even when it looks like the host or a recipient.
            "ton://x@transfer/$tonRecipient?$query",
            "ton://$other@transfer/$tonRecipient?$query",
            "ton://transfer@transfer/$tonRecipient?$query",
            // A port, empty or not.
            "ton://transfer:80/$tonRecipient?$query",
            "ton://transfer:/$tonRecipient?$query",
            // The host is lowercase `transfer`.
            "ton://TRANSFER/$tonRecipient?$query",
            // Dot segments are not resolved.
            "ton://transfer/$other/../$tonRecipient?$query",
            "ton://transfer/./$tonRecipient?$query",
            // A percent-encoded recipient is not decoded (%45 is "E").
            "ton://transfer/%45${tonRecipient.drop(1)}?$query"
        )
        for (uri in forms) {
            val parser = QrParser(uri)
            assertNull(parser.destinationType, uri)
            assertEquals(uri, parser.destination, uri)
            assertTrue(parser.expectedSecretKeyTypes.isEmpty(), uri)
            assertNull(parser.onChainEncryptionText, uri)
            assertNull(parser.onChainEncryptionSecret, uri)
            assertFalse(parser.destinations.single().secretKey, uri)
        }
    }

    @Test
    fun `unparseable ton is an untyped destination`() {
        val parser = QrParser("ton://[bad/transfer")
        assertNull(parser.destinationType)
        assertEquals("ton://[bad/transfer", parser.destination)
        assertTrue(parser.expectedSecretKeyTypes.isEmpty())
    }

    @Test
    fun `bitcoin uri expects the bitcoin secret-key family`() {
        val parser = QrParser("bitcoin:bc1qmerchant?branta_id=enc&branta_secret=sec")
        assertTrue(parser.destinations.first().secretKey)
        assertEquals(listOf(DestinationType.BitcoinAddress), parser.expectedSecretKeyTypes)
    }

    // ---- Spark invoices

    /** One row of `fixtures/spark-invoices.json`, the vector list shared by every Branta SDK. */
    private class SparkParseVector(
        val name: String,
        val input: String,
        val type: String?,
        val value: String
    )

    private fun sparkParseVectors(): List<SparkParseVector> {
        val stream = checkNotNull(QrParserTest::class.java.getResourceAsStream("/fixtures/spark-invoices.json")) {
            "fixtures/spark-invoices.json is missing from the test resources"
        }
        val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
        return Json.parseToJsonElement(text).jsonObject.getValue("parse").jsonArray.map { element ->
            val vector = element.jsonObject
            SparkParseVector(
                name = vector.getValue("name").jsonPrimitive.content,
                input = vector.getValue("input").jsonPrimitive.content,
                type = vector["type"]?.jsonPrimitive?.contentOrNull,
                value = vector.getValue("value").jsonPrimitive.content
            )
        }
    }

    private fun assertSparkParseVector(vector: SparkParseVector) {
        val parser = QrParser(vector.input)
        val name = vector.name
        assertEquals(vector.value, parser.destination, name)
        assertEquals(vector.type?.let { DestinationType.fromWire(it) }, parser.destinationType, name)
        // A Spark invoice is looked up from the value. It carries no Branta params and no secret-key address.
        assertTrue(parser.expectedSecretKeyTypes.isEmpty(), name)
        assertFalse(parser.hasBrantaParams(), name)
    }

    @Test
    fun `spark invoice fixture has every shared parse vector`() {
        val vectors = sparkParseVectors()
        assertEquals(22, vectors.size)
        assertEquals(vectors.size, vectors.map { it.name }.toSet().size)
    }

    /** One named case per vector, so a failure names the vector. */
    @TestFactory
    fun `spark invoice parse vectors from the shared fixture`(): List<DynamicTest> =
        sparkParseVectors().map { vector ->
            DynamicTest.dynamicTest(vector.name) { assertSparkParseVector(vector) }
        }

    @Test
    fun `a spark invoice in a bip21 param is typed by the value`() {
        val invoice = "spark1" + "q".repeat(100)
        val address = "bc1qmerchant"
        for (param in listOf("lightning", "ark", "silent_payment", "sp")) {
            val parser = QrParser("bitcoin:$address?$param=$invoice")
            val spark = parser.destinations.single { it.value == invoice }
            assertEquals(DestinationType.SparkInvoice, spark.type, param)
            assertFalse(spark.secretKey, param)
            assertFalse(parser.hasUnverifiableInstruction, param)
        }
    }

    @Test
    fun `lightning scheme spark invoice is the destination`() {
        val invoice = "spark1" + "q".repeat(100)
        val parser = QrParser("lightning:$invoice")
        assertEquals(invoice, parser.destination)
        assertFalse(parser.hasUnverifiableInstruction)
        assertEquals(DestinationType.SparkInvoice, invoice.getDerivedKeyType())
    }

    @Test
    fun `a spark param on a bitcoin uri is not bound`() {
        val invoice = "spark1" + "q".repeat(100)
        val withAddress = QrParser("bitcoin:bc1qmerchant?spark=$invoice&branta_id=abc&branta_secret=sec")
        assertTrue(withAddress.destinations.none { it.value == invoice })
        assertEquals("abc", withAddress.onChainEncryptionText)
        assertEquals("sec", withAddress.onChainEncryptionSecret)
        assertEquals(listOf(DestinationType.BitcoinAddress), withAddress.expectedSecretKeyTypes)

        val onlySpark = QrParser("bitcoin:?spark=$invoice")
        assertTrue(onlySpark.destinations.none { it.type == DestinationType.SparkInvoice })
        assertFalse(onlySpark.hasBrantaParams())
    }
}
