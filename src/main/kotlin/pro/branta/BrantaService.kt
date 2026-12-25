package pro.branta

import okhttp3.OkHttpClient
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import pro.branta.enums.VerifyStatus
import pro.branta.exceptions.BrantaPaymentException
import pro.branta.exceptions.IncompleteException
import pro.branta.models.AddPaymentResult
import pro.branta.models.Destination
import pro.branta.models.Payment
import pro.branta.models.VerifyResult
import java.time.Duration
import java.util.UUID

private class TamperedException : Exception()

private fun matchedDestinationsFrom(payments: List<Payment>): List<Destination> =
    payments.flatMap { payment -> payment.destinations.filter { !it.isEncrypted } }

private fun toVerifyResult(payments: List<Payment>, verifyUrl: String): VerifyResult =
    if (payments.isEmpty()) VerifyResult(VerifyStatus.Unknown, verifyUrl)
    else VerifyResult(
        status = VerifyStatus.Match,
        verifyUrl = verifyUrl,
        payments = payments,
        matchedDestinations = matchedDestinationsFrom(payments)
    )

// The submitted copy leaves the caller's Payment unchanged.
private fun copyPayment(payment: Payment): Payment = payment.copy(
    destinations = payment.destinations.map { it.copy() }.toMutableList(),
    parentPlatform = payment.parentPlatform?.copy(),
    brand = payment.brand?.copy()
)

private val bech32Regex = Regex("^(bc|tb|bcrt)1", RegexOption.IGNORE_CASE)

private fun addressesMatch(a: String, b: String, caseSensitive: Boolean = false): Boolean {
    // Solana and Tron addresses are base58 and TON addresses are base64url, so compare them exactly. Skip the bech32 and 0x folds:
    // a base58 address can begin with "bc1".
    if (caseSensitive) return a == b
    fun isBech32(value: String) = bech32Regex.containsMatchIn(value)
    if (isBech32(a) && isBech32(b)) return a.equals(b, ignoreCase = true)
    if (a.startsWith("0x", ignoreCase = true) && b.startsWith("0x", ignoreCase = true)) {
        return a.equals(b, ignoreCase = true)
    }
    return a == b
}

private fun uniformOnChainAddress(parser: QrParser): String? {
    val addresses = parser.destinations
        .filter { it.secretKey && it.value.isNotBlank() }
        .map { it.value }
    if (addresses.isEmpty()) return null
    val first = addresses.first()
    for (address in addresses.drop(1)) {
        if (!addressesMatch(first, address)) throw TamperedException()
    }
    return first
}

class BrantaService internal constructor(
    private val defaultOptions: BrantaApiOptions,
    private val client: BrantaClient,
    private val secretGenerator: SecretGenerator
) {
    constructor(
        environment: BrantaEnvironment,
        apiKey: String? = null,
        httpClient: OkHttpClient? = null,
        timeout: Duration? = null
    ) : this(
        BrantaApiOptions(environment = environment, apiKey = apiKey),
        HttpBrantaClient(
            BrantaApiOptions(environment = environment, apiKey = apiKey),
            resolveHttpClient(httpClient, timeout)
        ),
        UuidSecretGenerator()
    )

    constructor(
        environment: BrantaEnvironment,
        apiKey: String? = null,
        hmacSecret: String?,
        httpClient: OkHttpClient? = null,
        timeout: Duration? = null
    ) : this(
        BrantaApiOptions(environment = environment, apiKey = apiKey, hmacSecret = hmacSecret),
        HttpBrantaClient(
            BrantaApiOptions(environment = environment, apiKey = apiKey, hmacSecret = hmacSecret),
            resolveHttpClient(httpClient, timeout)
        ),
        UuidSecretGenerator()
    )

    suspend fun verify(input: String, options: BrantaApiOptions? = null): VerifyResult {
        val parser = QrParser(input)
        try {
            val expectedOnChainAddress = uniformOnChainAddress(parser)
            if (parser.hasUnverifiableInstruction) {
                return VerifyResult(VerifyStatus.Unknown, unresolvedVerifyUrl(parser, options))
            }
            if (parser.hasBrantaParams()) {
                val additionalValues = parser.destinations
                    .filter { it.value.getDerivedKeyType() != null }
                    .map { it.value }
                if (expectedOnChainAddress == null && additionalValues.isEmpty()) {
                    return VerifyResult(VerifyStatus.Unknown, unresolvedVerifyUrl(parser, options))
                }
                val lookedUp = lookupByBrantaId(
                    parser.onChainEncryptionText!!,
                    parser.onChainEncryptionSecret,
                    additionalValues,
                    expectedOnChainAddress,
                    parser.expectedSecretKeyTypes.toSet(),
                    options
                )
                return toVerifyResult(lookedUp.first, lookedUp.second)
            }
            val destination = parser.destination
                ?: return VerifyResult(VerifyStatus.Unknown, unresolvedVerifyUrl(parser, options))
            if (destination.getDerivedKeyType() == null) {
                return VerifyResult(VerifyStatus.Unknown, unresolvedVerifyUrl(parser, options))
            }
            val lookedUp = lookupByDerivedKey(destination, options)
            return toVerifyResult(lookedUp.first, lookedUp.second)
        } catch (_: TamperedException) {
            return VerifyResult(VerifyStatus.Tampered, unresolvedVerifyUrl(parser, options))
        } catch (_: IncompleteException) {
            return VerifyResult(VerifyStatus.Incomplete, unresolvedVerifyUrl(parser, options))
        }
    }

    private suspend fun lookupByBrantaId(
        lookupValue: String,
        encryptionKey: String?,
        additionalHashValues: List<String>,
        expectedOnChainAddress: String?,
        expectedOnChainTypes: Set<DestinationType>,
        options: BrantaApiOptions?
    ): Pair<List<Payment>, String> {
        val payments = client.getPayments(lookupValue, options)
        val keys = linkedMapOf<String, String>()
        val bound = mutableListOf<Payment>()
        for (payment in payments) {
            val onChainBound = decryptDestinations(
                payment,
                encryptionKey,
                keys,
                expectedOnChainAddress,
                expectedOnChainTypes
            )
            var hashesBound = true
            for (value in additionalHashValues) {
                if (!decryptDerivedKeyDestinations(payment, value, keys)) hashesBound = false
            }
            val hasPayableInstruction = expectedOnChainAddress != null || additionalHashValues.isNotEmpty()
            if (hasPayableInstruction && onChainBound && hashesBound) bound.add(payment)
        }
        return bound to buildVerifyUrl(options, lookupValue, keys)
    }

    private fun decryptDerivedKeyDestinations(
        payment: Payment,
        plainValue: String,
        keys: MutableMap<String, String>
    ): Boolean {
        val derivedType = plainValue.getDerivedKeyType() ?: return false
        val key = plainValue.toNormalizedHash()
        var bound = false
        for (destination in payment.destinations) {
            if (!destination.isEncrypted || destination.type != derivedType) continue
            val decrypted = try {
                AesEncryption.decrypt(destination.value, key)
            } catch (_: Exception) {
                continue
            }
            if (!decrypted.equals(plainValue, ignoreCase = true)) throw TamperedException()
            destination.value = decrypted
            destination.isEncrypted = false
            destination.id?.let { keys.putIfAbsent(it, key) }
            tryDecryptMetadata(payment, destination, key)
            bound = true
        }
        return bound
    }

    private suspend fun lookupByDerivedKey(
        destinationValue: String,
        options: BrantaApiOptions?
    ): Pair<List<Payment>, String> {
        val normalizedDestination = destinationValue.lowercase()
        val lookupValue = derivedLookupValue(normalizedDestination)
        val payments = client.getPayments(lookupValue, options)
        val keys = linkedMapOf<String, String>()
        val bound = mutableListOf<Payment>()
        for (payment in payments) {
            if (decryptDerivedKeyDestinations(payment, normalizedDestination, keys)) bound.add(payment)
        }
        return bound to buildVerifyUrl(options, lookupValue, keys)
    }

    private fun derivedLookupValue(normalizedDestination: String): String =
        AesEncryption.encrypt(normalizedDestination, normalizedDestination.toNormalizedHash(), deterministicNonce = true)

    /**
     * The link for a result that did not come back from a lookup. It carries `branta_id` or an encrypted value, never a
     * readable destination, because opening the link sends its path to Branta. Empty when there is neither.
     * Not `suspend`, so the catch cannot swallow a coroutine cancellation.
     */
    private fun unresolvedVerifyUrl(parser: QrParser, options: BrantaApiOptions?): String {
        val brantaId = parser.onChainEncryptionText
        if (!brantaId.isNullOrEmpty()) return buildVerifyUrl(options, brantaId)

        val destination = parser.destination
        if (destination == null || destination.getDerivedKeyType() == null) return ""
        return try {
            buildVerifyUrl(options, derivedLookupValue(destination.lowercase()))
        } catch (_: Exception) {
            // A missing link is better than a readable one, and the status still stands.
            ""
        }
    }

    private fun decryptDestinations(
        payment: Payment,
        encryptionKey: String?,
        keys: MutableMap<String, String>,
        expectedOnChainAddress: String?,
        expectedOnChainTypes: Set<DestinationType>
    ): Boolean {
        var onChainBound = expectedOnChainAddress == null
        var decryptedExpectedRail = false
        for (destination in payment.destinations) {
            if (!destination.isEncrypted) continue
            val type = destination.type ?: continue
            if (!DestinationType.isSecretKeyAddress(type)) continue
            // A type this scan does not bind (e.g. bitcoin when scanning an ERC-681 transfer) — leave encrypted.
            if (expectedOnChainTypes.isNotEmpty() && type !in expectedOnChainTypes) continue
            if (encryptionKey == null) continue
            val decrypted = try {
                AesEncryption.decrypt(destination.value, encryptionKey)
            } catch (_: Exception) {
                continue
            }
            decryptedExpectedRail = true
            // Match-if-any among destinations of the scanned type: one with a different address stays encrypted.
            if (expectedOnChainAddress != null &&
                !addressesMatch(
                    decrypted,
                    expectedOnChainAddress,
                    caseSensitive = DestinationType.isSolanaType(type) || DestinationType.isTronType(type) ||
                        DestinationType.isTonType(type)
                )
            ) {
                continue
            }
            if (expectedOnChainAddress != null) onChainBound = true
            destination.value = decrypted
            destination.isEncrypted = false
            destination.id?.let { keys.putIfAbsent(it, encryptionKey) }
            tryDecryptMetadata(payment, destination, encryptionKey)
        }
        // Tampered only when a destination of the scanned type decrypted and none matched the scanned address.
        if (expectedOnChainAddress != null && !onChainBound && decryptedExpectedRail) {
            throw TamperedException()
        }
        return onChainBound
    }

    private fun tryDecryptMetadata(payment: Payment, destination: Destination, keyUsed: String) {
        val encryptedDek = destination.encryptedDek ?: return
        if (payment.metadata == null || payment.isMetadataDecrypted) return
        try {
            val dek = AesEncryption.decrypt(encryptedDek, keyUsed)
            payment.metadata = AesEncryption.decrypt(payment.metadata!!, dek)
            payment.isMetadataDecrypted = true
            liftDescriptionFromMetadata(payment)
        } catch (_: Exception) {
            // DEK decryption failed — leave metadata as-is.
        }
    }

    suspend fun addPayment(payment: Payment, options: BrantaApiOptions? = null): AddPaymentResult {
        val submitted = copyPayment(payment)
        foldDescriptionIntoMetadata(submitted)

        var dek: String? = null
        if (submitted.metadata != null && submitted.destinations.isNotEmpty()) {
            dek = secretGenerator.generate()
            submitted.metadata = AesEncryption.encrypt(submitted.metadata!!, dek, deterministicNonce = false)
        }

        val secret = secretGenerator.generate()
        val encryptedToKey = linkedMapOf<String, String>()
        for (destination in submitted.destinations) {
            if (destination.id == null) destination.id = UUID.randomUUID().toString()
            val detected = destination.type ?: detectDestinationType(destination.value)
            if (destination.type == null && detected != null) destination.type = detected
            if (detected != null && DestinationType.isSecretKeyAddress(detected)) {
                destination.value = AesEncryption.encrypt(
                    destination.value,
                    secret,
                    deterministicNonce = secretGenerator.deterministicNonce
                )
                encryptedToKey[destination.value] = secret
                if (dek != null) destination.encryptedDek = AesEncryption.encrypt(dek, secret, deterministicNonce = false)
            } else {
                val derivedType = destination.value.getDerivedKeyType()
                    ?: throw BrantaPaymentException("destination type '${destination.type?.wire}' cannot be encrypted")
                val normalizedValue = destination.value.lowercase()
                val key = normalizedValue.toNormalizedHash()
                destination.value = AesEncryption.encrypt(normalizedValue, key, deterministicNonce = true)
                encryptedToKey[destination.value] = key
                if (dek != null) destination.encryptedDek = AesEncryption.encrypt(dek, key, deterministicNonce = false)
            }
        }

        val responsePayment = client.postPayment(submitted, options)
            ?: throw BrantaPaymentException("No payment returned from server.")
        val keys = linkedMapOf<String, String>()
        for (destination in responsePayment.destinations) {
            val id = destination.id ?: continue
            encryptedToKey[destination.value]?.let { keys[id] = it }
        }
        val primaryValue = submitted.destinations.firstOrNull()?.value ?: ""
        return AddPaymentResult(responsePayment, secret, buildVerifyUrl(options, primaryValue, keys))
    }

    suspend fun isApiKeyValid(options: BrantaApiOptions? = null): Boolean = client.isApiKeyValid(options)

    private fun buildVerifyUrl(
        options: BrantaApiOptions?,
        paymentLookup: String,
        keys: Map<String, String> = emptyMap()
    ): String {
        val baseUrl = defaultOptions.environmentUrl(options)
        var url = "$baseUrl/v2/verify/${encodeUriComponent(paymentLookup)}"
        if (keys.isNotEmpty()) url += keys.toUrlFragment()
        return url
    }
}
