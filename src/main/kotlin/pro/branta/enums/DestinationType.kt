package pro.branta.enums

enum class DestinationType(val wire: String) {
    BitcoinAddress("bitcoin_address"),
    Bolt11("bolt11"),
    ArkAddress("ark_address"),
    SilentPayment("silent_payment"),
    SparkInvoice("spark_invoice"),
    UsdtPolygon("usdt_polygon"),
    UsdcPolygon("usdc_polygon"),
    UsdtEthereum("usdt_ethereum"),
    UsdcEthereum("usdc_ethereum"),
    UsdtBsc("usdt_bsc"),
    UsdcBsc("usdc_bsc"),
    UsdtTron("usdt_tron"),
    UsdtTon("usdt_ton"),
    UsdtSolana("usdt_solana"),
    UsdcSolana("usdc_solana"),
    UsdtBase("usdt_base"),
    UsdcBase("usdc_base"),
    UsdtArbitrum("usdt_arbitrum"),
    UsdcArbitrum("usdc_arbitrum"),
    EthEthereum("eth_ethereum");

    /** An ERC-681 `ethereum:<contract>@<chainId>/transfer` rail. */
    internal data class EvmTokenRail(
        val chainId: Long,
        /** Lowercase, so lookup is case-insensitive. */
        val contract: String,
        val type: DestinationType
    )

    /** A Solana Pay `solana:<recipient>?spl-token=<mint>` rail. */
    internal data class SolanaTokenRail(
        /** Base58, so lookup is case-sensitive. */
        val mint: String,
        val type: DestinationType
    )

    /** A `tron:<recipient>?token=<contract>` rail. */
    internal data class TronTokenRail(
        /** Base58, so lookup is case-sensitive. */
        val contract: String,
        val type: DestinationType
    )

    /** A `ton://transfer/<recipient>?jetton=<master>` rail. */
    internal data class TonTokenRail(
        /** Base64url, so lookup is case-sensitive. */
        val master: String,
        val type: DestinationType
    )

    companion object {
        /** Chain id plus token contract select one destination type. */
        internal val EvmTokenRails: List<EvmTokenRail> = listOf(
            EvmTokenRail(1, "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48", UsdcEthereum),
            EvmTokenRail(1, "0xdac17f958d2ee523a2206206994597c13d831ec7", UsdtEthereum),
            EvmTokenRail(137, "0x3c499c542cef5e3811e1192ce70d8cc03d5c3359", UsdcPolygon),
            EvmTokenRail(137, "0xc2132d05d31c914a87c6611c10748aeb04b58e8f", UsdtPolygon),
            EvmTokenRail(8453, "0x833589fcd6edb6e08f4c7c32d4f71b54bda02913", UsdcBase),
            EvmTokenRail(8453, "0xfde4c96c8593536e31f229ea8f37b2ada2699bb2", UsdtBase),
            EvmTokenRail(42161, "0xaf88d065e77c8cc2239327c5edb3a432268e5831", UsdcArbitrum),
            EvmTokenRail(42161, "0xfd086bc7cd5c481dcc9c85ebe478a1c0b69fcbb9", UsdtArbitrum),
            EvmTokenRail(56, "0x8ac76a51cc950d9822d68b83fe1ad97b32cd580d", UsdcBsc),
            EvmTokenRail(56, "0x55d398326f99059ff775485246999027b3197955", UsdtBsc)
        )

        internal fun evmTokenType(chainId: Long, contract: String): DestinationType? {
            val needle = contract.lowercase()
            return EvmTokenRails.firstOrNull { it.chainId == chainId && it.contract == needle }?.type
        }

        /** The `spl-token` mint selects one destination type. */
        internal val SolanaTokenRails: List<SolanaTokenRail> = listOf(
            SolanaTokenRail("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v", UsdcSolana),
            SolanaTokenRail("Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB", UsdtSolana)
        )

        internal fun solanaTokenType(mint: String): DestinationType? =
            SolanaTokenRails.firstOrNull { it.mint == mint }?.type

        /** Solana addresses are case-sensitive base58. */
        internal fun isSolanaType(type: DestinationType): Boolean =
            SolanaTokenRails.any { it.type == type }

        /** The `token` contract selects one destination type. */
        internal val TronTokenRails: List<TronTokenRail> = listOf(
            TronTokenRail("TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t", UsdtTron)
        )

        internal fun tronTokenType(contract: String): DestinationType? =
            TronTokenRails.firstOrNull { it.contract == contract }?.type

        /** Tron addresses are case-sensitive base58. */
        internal fun isTronType(type: DestinationType): Boolean =
            TronTokenRails.any { it.type == type }

        /** The `jetton` master selects one destination type. */
        internal val TonTokenRails: List<TonTokenRail> = listOf(
            TonTokenRail("EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs", UsdtTon)
        )

        internal fun tonTokenType(master: String): DestinationType? =
            TonTokenRails.firstOrNull { it.master == master }?.type

        /** TON addresses are case-sensitive base64url, and one wallet has several string forms. */
        internal fun isTonType(type: DestinationType): Boolean =
            TonTokenRails.any { it.type == type }

        /** Address rails `addPayment` encrypts with one UUID secret. */
        private val UuidSecretTypes: Set<DestinationType> =
            // EthEthereum is native ETH on mainnet. There is no token contract, so the chain id alone selects the type.
            setOf(BitcoinAddress, EthEthereum) + EvmTokenRails.map { it.type } +
                SolanaTokenRails.map { it.type } + TronTokenRails.map { it.type } +
                TonTokenRails.map { it.type }

        fun fromWire(value: String?): DestinationType? = entries.firstOrNull { it.wire == value }

        /** Address rails encrypted with a random branta_secret (not a derived key). */
        internal fun isSecretKeyAddress(type: DestinationType): Boolean = type in UuidSecretTypes
    }
}
