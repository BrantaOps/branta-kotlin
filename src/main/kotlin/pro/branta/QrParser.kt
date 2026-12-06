package pro.branta

import pro.branta.enums.DestinationType
import java.net.URI

internal data class QrDestination(
    val value: String,
    /** Rail this value belongs to. Set for bitcoin, native ETH, ERC-681, Solana Pay, `tron:`, and `ton://transfer` transfers. */
    val type: DestinationType? = null,
    /** Visible address that participates in the secret-key swap check. */
    val secretKey: Boolean = false
)

internal fun normalizeQrText(qrText: String): String {
    val trimmed = qrText.trim { it.code <= 0x20 }
    return trimmed.replace(Regex("[\\t\\n\\r]"), "")
}

internal fun detectDestinationType(value: String): DestinationType? {
    if (value.isBolt11()) return DestinationType.Bolt11
    if (value.isArk()) return DestinationType.ArkAddress
    if (value.isSilentPayment()) return DestinationType.SilentPayment
    if (value.isSparkInvoice()) return DestinationType.SparkInvoice
    val lower = value.lowercase()
    if (value.startsWith("1") || value.startsWith("3") ||
        lower.startsWith("bc1") || lower.startsWith("tb1") || lower.startsWith("bcrt1")
    ) {
        return DestinationType.BitcoinAddress
    }
    return null
}

internal fun parseQueryString(query: String): Map<String, String> {
    val result = linkedMapOf<String, String>()
    val trimmed = if (query.startsWith("?")) query.substring(1) else query
    if (trimmed.isEmpty()) return result
    for (part in trimmed.split("&")) {
        if (part.isEmpty()) continue
        val idx = part.indexOf('=')
        val rawKey = if (idx == -1) part else part.substring(0, idx)
        val rawValue = if (idx == -1) "" else part.substring(idx + 1)
        if (rawKey.isEmpty()) continue
        try {
            val key = decodeUriComponent(rawKey).lowercase()
            val value = decodeUriComponent(rawValue)
            result.putIfAbsent(key, value)
        } catch (_: IllegalArgumentException) {
            // skip malformed parameter
        }
    }
    return result
}

private fun queryFromText(text: String): String {
    // A "?" after the "#" belongs to the fragment, not the query.
    val hash = text.indexOf('#')
    val beforeFragment = if (hash == -1) text else text.substring(0, hash)
    val q = beforeFragment.indexOf('?')
    if (q == -1) return ""
    return beforeFragment.substring(q)
}

private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

private fun isAsciiHex(c: Char): Boolean = isAsciiDigit(c) || c in 'a'..'f' || c in 'A'..'F'

/** Path of an `ethereum:` URI, without scheme, query, or fragment. One leading slash is dropped. */
private fun erc681Path(text: String): String {
    var path = text.substring(text.indexOf(':') + 1)
    val cut = path.indexOfFirst { it == '?' || it == '#' }
    if (cut != -1) path = path.substring(0, cut)
    return if (path.startsWith("/")) path.substring(1) else path
}

/** `0x` or `0X` followed by 40 hex digits. */
private fun isEvmAddress(value: String): Boolean =
    value.length == 42 && value[0] == '0' && (value[1] == 'x' || value[1] == 'X') &&
        value.substring(2).all(::isAsciiHex)

private data class Erc681Transfer(val type: DestinationType, val address: String)

/**
 * ERC-681 token transfer. Chain id and contract select one destination type.
 * The deposit address is the `address` query param.
 */
private fun parseErc681(text: String): Erc681Transfer? {
    val path = erc681Path(text)
    val at = path.indexOf('@')
    if (at == -1) return null
    val contract = path.substring(0, at)
    // The contract prefix is a lowercase `0x`, then 40 hex digits.
    if (contract.length != 42 || !contract.startsWith("0x") || !contract.substring(2).all(::isAsciiHex)) return null
    val rest = path.substring(at + 1)
    val suffix = "/transfer"
    if (rest.length <= suffix.length || !rest.endsWith(suffix)) return null
    val chain = rest.substring(0, rest.length - suffix.length)
    if (chain.isEmpty() || !chain.all(::isAsciiDigit)) return null
    val digits = chain.trimStart('0')
    // No supported chain id has more than 15 digits.
    if (digits.length > 15) return null
    val chainId = if (digits.isEmpty()) 0L else digits.toLong()
    val type = DestinationType.evmTokenType(chainId, contract) ?: return null
    val address = parseQueryString(queryFromText(text))["address"] ?: return null
    if (!isEvmAddress(address)) return null
    return Erc681Transfer(type, address)
}

/**
 * The raw text split once, the same way in every Branta SDK: after the first `:`, cut at the first `#`, then split
 * at the first `?`. Nothing is decoded or normalized, so the shape checks do not depend on a URL library.
 */
private data class RawUri(val path: String, val query: String)

private fun splitRaw(text: String): RawUri {
    val afterScheme = text.substring(text.indexOf(':') + 1)
    val hash = afterScheme.indexOf('#')
    val beforeFragment = if (hash == -1) afterScheme else afterScheme.substring(0, hash)
    val question = beforeFragment.indexOf('?')
    return if (question == -1) RawUri(beforeFragment, "")
    else RawUri(beforeFragment.substring(0, question), beforeFragment.substring(question + 1))
}

/** True when a raw query has `key`, in any letter case, with any value, even empty or malformed. */
private fun hasQueryKey(query: String, key: String): Boolean =
    query.split('&').any { part ->
        val rawKey = part.substringBefore('=')
        // A key that does not decode is compared as written.
        val decoded = try {
            decodeUriComponent(rawKey)
        } catch (_: IllegalArgumentException) {
            rawKey
        }
        decoded.lowercase() == key
    }

private const val NATIVE_ETH_PATH_LENGTH = 44

/** Native ETH path: a lowercase `0x`, 40 hex digits in any case, and exactly `@1`. `0X` is not bound. */
private fun isNativeEthPath(path: String): Boolean =
    path.length == NATIVE_ETH_PATH_LENGTH && path.startsWith("0x") && path.endsWith("@1") &&
        path.substring(2, 42).all(::isAsciiHex)

/**
 * Native ETH, `ethereum:<recipient>@1`. The chain id is part of the type, and there is no contract or function.
 * The shape is checked on the raw text, not on `java.net.URI` parts: the path must be exactly `<0x address>@1`, so a
 * function (`/transfer`), a leading slash, `;` parameters, an ENS name, a percent-encoded character, and any other
 * chain are not bound. An `address` query key is not bound either. The recipient is the path, and a wallet might read
 * that key as the recipient.
 */
private fun parseNativeEth(path: String, query: String): RecipientTransfer? {
    if (hasQueryKey(query, "address")) return null
    return RecipientTransfer(DestinationType.EthEthereum, path.substring(0, 42))
}

/**
 * `ethereum:` is either a native transfer or an ERC-681 token transfer. The two are told apart by the raw path:
 * a path of exactly `<0x address>@1` is native and is decided there, native or not bound, and never reaches the token
 * parser. [tokenParserAllowed] is false when `java.net.URI` rejected the text, which keeps token transfers as before.
 */
private fun parseEthereum(text: String, tokenParserAllowed: Boolean): RecipientTransfer? {
    val raw = splitRaw(text)
    if (isNativeEthPath(raw.path)) return parseNativeEth(raw.path, raw.query)
    if (!tokenParserAllowed) return null
    return parseErc681(text)?.let { RecipientTransfer(it.type, it.address) }
}

/** Text of a `solana:` or `tron:` URI between the scheme and the first `?` or `#`, taken raw. */
private fun rawSchemePath(text: String): String {
    var path = text.substring(text.indexOf(':') + 1)
    val cut = path.indexOfFirst { it == '?' || it == '#' }
    if (cut != -1) path = path.substring(0, cut)
    return path
}

private const val BASE58_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

/** Base58 (no `0`, `O`, `I`, `l`), 32 to 44 characters. */
private fun isSolanaAddress(value: String): Boolean =
    value.length in 32..44 && value.all { it in BASE58_ALPHABET }

/** A `solana:`, `tron:`, or `ton://transfer` transfer: one type and the recipient. */
private data class RecipientTransfer(val type: DestinationType, val address: String)

/**
 * Solana Pay transfer. `spl-token` selects one destination type, and a missing or unlisted mint is not bound.
 * The recipient is the base58 path, case-sensitive and raw. A URL there is a transaction request, which is not bound.
 */
private fun parseSolanaPay(text: String): RecipientTransfer? {
    val path = rawSchemePath(text)
    if (!isSolanaAddress(path)) return null
    val mint = parseQueryString(queryFromText(text))["spl-token"] ?: return null
    val type = DestinationType.solanaTokenType(mint) ?: return null
    return RecipientTransfer(type, path)
}

/** `T` then 33 base58 characters. */
private fun isTronAddress(value: String): Boolean =
    value.length == 34 && value[0] == 'T' && value.all { it in BASE58_ALPHABET }

/**
 * Tron transfer. `token` selects one destination type, and a missing or unlisted contract is not bound.
 * The recipient is the base58 path, case-sensitive and raw. A missing `token` is a native TRX request, which is not bound.
 */
private fun parseTron(text: String): RecipientTransfer? {
    // The path is the recipient and nothing else. `tron:/<addr>` is not the documented shape.
    val path = rawSchemePath(text)
    if (!isTronAddress(path)) return null
    val contract = parseQueryString(queryFromText(text))["token"] ?: return null
    val type = DestinationType.tronTokenType(contract) ?: return null
    return RecipientTransfer(type, path)
}

private const val TON_TRANSFER_PREFIX = "//transfer/"
private const val TON_ADDRESS_LENGTH = 48

/** ASCII letters, digits, `-` and `_`. */
private fun isBase64UrlChar(c: Char): Boolean =
    c in 'A'..'Z' || c in 'a'..'z' || isAsciiDigit(c) || c == '-' || c == '_'

/**
 * TON jetton transfer, `ton://transfer/<recipient>?jetton=<master>`. `jetton` selects one destination type,
 * and a missing or unlisted master is not bound. A missing `jetton` is a native Toncoin transfer, which is not bound.
 * The recipient is a 48-character base64url path, case-sensitive and raw.
 */
private fun parseTon(text: String): RecipientTransfer? {
    // `transfer` is the host and the recipient is the whole path. Any other shape is not the documented one.
    val path = splitRaw(text).path
    if (!path.startsWith(TON_TRANSFER_PREFIX)) return null
    val recipient = path.substring(TON_TRANSFER_PREFIX.length)
    if (recipient.length != TON_ADDRESS_LENGTH || !recipient.all(::isBase64UrlChar)) return null
    val master = parseQueryString(queryFromText(text))["jetton"] ?: return null
    val type = DestinationType.tonTokenType(master) ?: return null
    return RecipientTransfer(type, recipient)
}

private fun destinationFromText(text: String): String? =
    Regex("(?<=:)[^?]*").find(text)?.value

internal class QrParser(qrText: String) {
    val destinations: MutableList<QrDestination> = mutableListOf()
    var onChainEncryptionText: String? = null
    var onChainEncryptionSecret: String? = null
    /**
     * Destination types this scan may decrypt.
     * Native ETH, `ethereum:<address>@1`, sets `EthEthereum`.
     * ERC-681 sets one type from the chain id and token contract.
     * Solana Pay sets one type from the `spl-token` mint.
     * `tron:` sets one type from the `token` contract.
     * `ton://transfer` sets one type from the `jetton` master.
     * Bitcoin sets `BitcoinAddress`.
     */
    var expectedSecretKeyTypes: List<DestinationType> = emptyList()
    var hasUnverifiableInstruction: Boolean = false

    val destination: String? get() = destinations.firstOrNull()?.value
    val destinationType: DestinationType? get() = destinations.firstOrNull()?.type

    init {
        val text = normalizeQrText(qrText)
        val uri = runCatching { URI(text) }.getOrNull()
        // `java.net.URI` is strict, so it rejects text a lenient URL parser accepts (a malformed percent escape or a space
        // in an unrelated query value). The native ETH shape check reads the raw text, so a native URI must still reach
        // it. Only an `ethereum:` scheme is recovered this way, and the token parser stays behind the `URI` gate.
        val scheme = uri?.scheme?.lowercase()
            ?: if (text.startsWith("ethereum:", ignoreCase = true)) "ethereum" else null
        if (scheme == null) {
            destinations.add(QrDestination(text, detectDestinationType(text)))
        } else if (scheme == "ethereum") {
            val transfer = parseEthereum(text, tokenParserAllowed = uri != null)
            if (transfer == null) {
                destinations.add(QrDestination(text, null))
            } else {
                destinations.add(QrDestination(transfer.address, transfer.type, secretKey = true))
                expectedSecretKeyTypes = listOf(transfer.type)
                val queryParams = parseQueryString(queryFromText(text))
                onChainEncryptionText = queryParams["branta_id"]
                onChainEncryptionSecret = queryParams["branta_secret"]
            }
        } else if (scheme == "solana" || scheme == "tron" || scheme == "ton") {
            val transfer = when (scheme) {
                "solana" -> parseSolanaPay(text)
                "tron" -> parseTron(text)
                else -> parseTon(text)
            }
            if (transfer == null) {
                destinations.add(QrDestination(text, null))
            } else {
                destinations.add(QrDestination(transfer.address, transfer.type, secretKey = true))
                expectedSecretKeyTypes = listOf(transfer.type)
                val queryParams = parseQueryString(queryFromText(text))
                onChainEncryptionText = queryParams["branta_id"]
                onChainEncryptionSecret = queryParams["branta_secret"]
            }
        } else if (scheme == "bitcoin" || scheme == "lightning") {
            val dest = destinationFromText(text)
            if (dest != null) {
                val destType = destinationTypeOf(text)
                destinations.add(
                    QrDestination(
                        dest,
                        destType,
                        secretKey = destType == DestinationType.BitcoinAddress
                    )
                )
                if (dest.isNotEmpty() &&
                    destType != DestinationType.BitcoinAddress &&
                    dest.getDerivedKeyType() == null
                ) {
                    hasUnverifiableInstruction = true
                }
            }

            val queryParams = parseQueryString(queryFromText(text))
            onChainEncryptionText = queryParams["branta_id"]
            onChainEncryptionSecret = queryParams["branta_secret"]

            fun addBindable(value: String?, type: DestinationType?, onChain: Boolean) {
                if (value == null) return
                if (value.isNotEmpty() && !onChain && value.getDerivedKeyType() == null) {
                    hasUnverifiableInstruction = true
                    return
                }
                destinations.add(QrDestination(value, type, secretKey = onChain))
            }

            addBindable(queryParams["lightning"], detectDestinationType(queryParams["lightning"] ?: ""), false)
            addBindable(queryParams["ark"], detectDestinationType(queryParams["ark"] ?: ""), false)
            addBindable(queryParams["silent_payment"], detectDestinationType(queryParams["silent_payment"] ?: ""), false)
            addBindable(queryParams["bc"], DestinationType.BitcoinAddress, true)
            addBindable(queryParams["tb"], DestinationType.BitcoinAddress, true)
            addBindable(queryParams["sp"], detectDestinationType(queryParams["sp"] ?: ""), false)
            if (queryParams.containsKey("bolt12")) hasUnverifiableInstruction = true
            if (queryParams.containsKey("lno")) hasUnverifiableInstruction = true
            if (queryParams.containsKey("pay")) hasUnverifiableInstruction = true

            if (destinations.any { it.secretKey }) {
                expectedSecretKeyTypes = listOf(DestinationType.BitcoinAddress)
            }
        } else {
            destinations.add(QrDestination(text, null))
        }
    }

    fun hasBrantaParams(): Boolean =
        onChainEncryptionText != null && onChainEncryptionSecret != null

    private fun destinationTypeOf(text: String): DestinationType? {
        if (text.startsWith("bitcoin:", ignoreCase = true)) return DestinationType.BitcoinAddress
        if (text.startsWith("lightning:", ignoreCase = true)) {
            val dest = destinationFromText(text)
            if (dest != null && dest.isBolt11()) return DestinationType.Bolt11
        }
        return null
    }
}
