package pro.branta

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pro.branta.enums.DestinationType

class DestinationTypeTest {
    @Test
    fun `wire format is exact`() {
        assertEquals("bitcoin_address", DestinationType.BitcoinAddress.wire)
        assertEquals("bolt11", DestinationType.Bolt11.wire)
        assertEquals("ark_address", DestinationType.ArkAddress.wire)
        assertEquals("silent_payment", DestinationType.SilentPayment.wire)
        assertEquals("spark_invoice", DestinationType.SparkInvoice.wire)
        assertEquals("usdt_polygon", DestinationType.UsdtPolygon.wire)
        assertEquals("usdc_polygon", DestinationType.UsdcPolygon.wire)
        assertEquals("usdt_ethereum", DestinationType.UsdtEthereum.wire)
        assertEquals("usdc_ethereum", DestinationType.UsdcEthereum.wire)
        assertEquals("usdt_bsc", DestinationType.UsdtBsc.wire)
        assertEquals("usdc_bsc", DestinationType.UsdcBsc.wire)
        assertEquals("usdt_tron", DestinationType.UsdtTron.wire)
        assertEquals("usdt_ton", DestinationType.UsdtTon.wire)
        assertEquals("usdt_solana", DestinationType.UsdtSolana.wire)
        assertEquals("usdc_solana", DestinationType.UsdcSolana.wire)
        assertEquals("usdt_base", DestinationType.UsdtBase.wire)
        assertEquals("usdc_base", DestinationType.UsdcBase.wire)
        assertEquals("usdt_arbitrum", DestinationType.UsdtArbitrum.wire)
        assertEquals("usdc_arbitrum", DestinationType.UsdcArbitrum.wire)
        assertEquals("eth_ethereum", DestinationType.EthEthereum.wire)
        assertEquals(20, DestinationType.entries.size)
        assertNull(DestinationType.fromWire("usdc_ton"))
    }

    @Test
    fun `evm token rails cover five networks with one type each`() {
        val rails = DestinationType.EvmTokenRails
        assertEquals(setOf(1L, 137L, 8453L, 42161L, 56L), rails.map { it.chainId }.toSet())
        assertEquals(10, rails.size)
        assertEquals(10, rails.map { it.type }.toSet().size)
        rails.forEach { assertEquals(it.contract.lowercase(), it.contract) }
    }

    @Test
    fun `evmTokenType selects by chain id and contract`() {
        val baseUsdc = "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913"
        assertEquals(DestinationType.UsdcBase, DestinationType.evmTokenType(8453, baseUsdc))
        assertEquals(DestinationType.UsdcBase, DestinationType.evmTokenType(8453, baseUsdc.lowercase()))
        // Same contract on the wrong chain is not a rail.
        assertNull(DestinationType.evmTokenType(1, baseUsdc))
        // Polygon bridged USDC.e is not the native USDC contract.
        assertNull(DestinationType.evmTokenType(137, "0x2791bca1f2de4661ed88a30c99a7a9449aa84174"))
        // Arbitrum Nova is not Arbitrum One.
        assertNull(DestinationType.evmTokenType(42170, "0xaf88d065e77c8cc2239327c5edb3a432268e5831"))
    }

    private val usdcMint = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    private val usdtMint = "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"

    @Test
    fun `solana token rails have one type per mint`() {
        val rails = DestinationType.SolanaTokenRails
        assertEquals(2, rails.size)
        assertEquals(setOf(DestinationType.UsdcSolana, DestinationType.UsdtSolana), rails.map { it.type }.toSet())
        assertEquals(2, rails.map { it.mint }.toSet().size)
    }

    @Test
    fun `solanaTokenType selects by exact mint`() {
        assertEquals(DestinationType.UsdcSolana, DestinationType.solanaTokenType(usdcMint))
        assertEquals(DestinationType.UsdtSolana, DestinationType.solanaTokenType(usdtMint))
        // Mints are base58, so case matters.
        assertNull(DestinationType.solanaTokenType(usdcMint.lowercase()))
        assertNull(DestinationType.solanaTokenType(usdtMint.uppercase()))
        assertNull(DestinationType.solanaTokenType(""))
        assertNull(DestinationType.solanaTokenType("DcMXDhhFJnoutz8oisA9XKUZRAarDVDqtpGjAcjxcQYL"))
    }

    @Test
    fun `tronTokenType selects by exact contract`() {
        assertEquals(1, DestinationType.TronTokenRails.size)
        val contract = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
        assertEquals(DestinationType.UsdtTron, DestinationType.tronTokenType(contract))
        // Contracts are base58, so case matters.
        assertNull(DestinationType.tronTokenType(contract.lowercase()))
        assertNull(DestinationType.tronTokenType(contract.uppercase()))
        assertNull(DestinationType.tronTokenType(""))
        assertNull(DestinationType.tronTokenType("T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb"))
    }

    @Test
    fun `isTronType covers only the tron rail`() {
        assertTrue(DestinationType.isTronType(DestinationType.UsdtTron))
        listOf(
            DestinationType.BitcoinAddress, DestinationType.UsdtSolana, DestinationType.UsdcSolana,
            DestinationType.UsdtTon, DestinationType.UsdtPolygon, DestinationType.UsdcEthereum
        ).forEach { assertFalse(DestinationType.isTronType(it), it.wire) }
    }

    @Test
    fun `tonTokenType selects by exact jetton master`() {
        assertEquals(1, DestinationType.TonTokenRails.size)
        val master = "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs"
        assertEquals(DestinationType.UsdtTon, DestinationType.tonTokenType(master))
        // Masters are base64url, so case matters.
        assertNull(DestinationType.tonTokenType(master.lowercase()))
        assertNull(DestinationType.tonTokenType(master.uppercase()))
        assertNull(DestinationType.tonTokenType(""))
        assertNull(DestinationType.tonTokenType("EQDtFpEwcFAEcRe5mLVh2N6C0y-_tur3BYOM93pEZPw390by"))
    }

    @Test
    fun `isTonType covers only the ton rail`() {
        assertTrue(DestinationType.isTonType(DestinationType.UsdtTon))
        listOf(
            DestinationType.BitcoinAddress, DestinationType.UsdtSolana, DestinationType.UsdcSolana,
            DestinationType.UsdtTron, DestinationType.UsdtPolygon, DestinationType.UsdcEthereum
        ).forEach { assertFalse(DestinationType.isTonType(it), it.wire) }
    }

    @Test
    fun `isSolanaType covers only the solana rails`() {
        assertTrue(DestinationType.isSolanaType(DestinationType.UsdcSolana))
        assertTrue(DestinationType.isSolanaType(DestinationType.UsdtSolana))
        listOf(
            DestinationType.BitcoinAddress, DestinationType.UsdtTron, DestinationType.UsdtTon,
            DestinationType.UsdtPolygon, DestinationType.UsdcEthereum
        ).forEach { assertFalse(DestinationType.isSolanaType(it), it.wire) }
    }

    @Test
    fun `eth_ethereum is native and not a token rail`() {
        assertEquals(DestinationType.EthEthereum, DestinationType.fromWire("eth_ethereum"))
        assertTrue(DestinationType.isSecretKeyAddress(DestinationType.EthEthereum))
        assertTrue(DestinationType.EvmTokenRails.none { it.type == DestinationType.EthEthereum })
        assertFalse(DestinationType.isSolanaType(DestinationType.EthEthereum))
        assertFalse(DestinationType.isTronType(DestinationType.EthEthereum))
        assertFalse(DestinationType.isTonType(DestinationType.EthEthereum))
    }

    @Test
    fun `secret key helper covers bitcoin, native eth, evm, solana, tron and ton rails`() {
        assertTrue(DestinationType.isSecretKeyAddress(DestinationType.BitcoinAddress))
        assertTrue(DestinationType.isSecretKeyAddress(DestinationType.EthEthereum))
        DestinationType.EvmTokenRails.forEach {
            assertTrue(DestinationType.isSecretKeyAddress(it.type), it.type.wire)
        }
        DestinationType.SolanaTokenRails.forEach {
            assertTrue(DestinationType.isSecretKeyAddress(it.type), it.type.wire)
        }
        DestinationType.TronTokenRails.forEach {
            assertTrue(DestinationType.isSecretKeyAddress(it.type), it.type.wire)
        }
        DestinationType.TonTokenRails.forEach {
            assertTrue(DestinationType.isSecretKeyAddress(it.type), it.type.wire)
        }
        assertFalse(DestinationType.isSecretKeyAddress(DestinationType.ArkAddress))
        assertFalse(DestinationType.isSecretKeyAddress(DestinationType.SilentPayment))
        assertFalse(DestinationType.isSecretKeyAddress(DestinationType.Bolt11))
        assertFalse(DestinationType.isSecretKeyAddress(DestinationType.SparkInvoice))
        assertEquals(DestinationType.UsdtTron, DestinationType.fromWire("usdt_tron"))
        assertEquals(DestinationType.UsdcArbitrum, DestinationType.fromWire("usdc_arbitrum"))
    }
}
