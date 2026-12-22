package pro.branta

import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.DestinationType
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

internal fun String.isBolt11(): Boolean =
    startsWith("lnbc", ignoreCase = true) ||
        startsWith("lntb", ignoreCase = true) ||
        startsWith("lnbcrt", ignoreCase = true)

internal fun String.isArk(): Boolean =
    startsWith("ark1", ignoreCase = true) || startsWith("tark1", ignoreCase = true)

internal fun String.isSilentPayment(): Boolean =
    startsWith("sp1", ignoreCase = true) || startsWith("tsp1", ignoreCase = true)

// One of the five Spark network prefixes, then only Bech32 characters. Letter case is ignored. Checksum and signature
// are the wallet's job, so they are not checked here.
private val SparkInvoicePattern = Regex("^spark(?:rt|t|s|l)?1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]+$", RegexOption.IGNORE_CASE)

// A Spark address is 68 to 70 characters and has no signature. The shortest signed invoice is well over 150.
private const val SPARK_INVOICE_MIN_LENGTH = 101

/** A signed Spark invoice (sats or a Spark token). A Spark address, which is only an identity key, is not one. */
internal fun String.isSparkInvoice(): Boolean =
    length >= SPARK_INVOICE_MIN_LENGTH && SparkInvoicePattern.matches(this)

/** bolt11, Ark, silent payments, and Spark invoices encrypt with a key derived from the value. */
internal fun String.getDerivedKeyType(): DestinationType? = when {
    isBolt11() -> DestinationType.Bolt11
    isArk() -> DestinationType.ArkAddress
    isSilentPayment() -> DestinationType.SilentPayment
    isSparkInvoice() -> DestinationType.SparkInvoice
    else -> null
}

internal fun String.toNormalizedHash(): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(lowercase().toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}

/** `encodeURIComponent`: percent-encode, but leave `! ' ( ) *` and `~` alone. */
internal fun encodeUriComponent(value: String): String =
    URLEncoder.encode(value, Charsets.UTF_8.name())
        .replace("+", "%20")
        .replace("%21", "!")
        .replace("%27", "'")
        .replace("%28", "(")
        .replace("%29", ")")
        .replace("%7E", "~")

/** `decodeURIComponent`. A `+` stays a plus sign. */
internal fun decodeUriComponent(value: String): String =
    URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())

internal fun Map<String, String>.toUrlFragment(): String {
    if (isEmpty()) return ""
    return "#" + entries.joinToString("&") { (key, value) ->
        "k-${encodeUriComponent(key)}=${encodeUriComponent(value)}"
    }
}

/** The environment a call goes to: the per-call override, then the default, then staging when neither is set. */
internal fun BrantaApiOptions?.effectiveEnvironment(override: BrantaApiOptions?): BrantaEnvironment =
    override?.environment ?: this?.environment ?: BrantaEnvironment.Staging

internal fun BrantaApiOptions?.environmentUrl(override: BrantaApiOptions?): String =
    effectiveEnvironment(override).url

// Keys are issued as <prefix><64 hex>. The prefix names the environment that issued the key. Keys issued before
// prefixes existed have none, and are not checked.
private val ApiKeyPrefixes = listOf(
    "branta_live_" to BrantaEnvironment.Production,
    "branta_staging_" to BrantaEnvironment.Staging,
    "branta_dev_" to BrantaEnvironment.Localhost
)

/** The environment a key was issued for (case-sensitive prefix), or null for a key with no recognized prefix. */
internal fun apiKeyEnvironment(apiKey: String): BrantaEnvironment? =
    ApiKeyPrefixes.firstOrNull { apiKey.startsWith(it.first) }?.second

/** Why [apiKey] cannot be used in the environment a call goes to, or null if it can. Never contains the key. */
internal fun BrantaApiOptions?.wrongEnvironmentMessage(apiKey: String, override: BrantaApiOptions?): String? {
    val keyEnvironment = apiKeyEnvironment(apiKey) ?: return null
    val environment = effectiveEnvironment(override)
    if (keyEnvironment == environment) return null
    return "This API key was issued for ${keyEnvironment.label} but the SDK is set to ${environment.label}. " +
        "Use a ${environment.label} key, or change the environment."
}

internal fun BrantaApiOptions?.apiKey(override: BrantaApiOptions?): String? =
    override?.apiKey ?: this?.apiKey

internal fun BrantaApiOptions?.hmacSecret(override: BrantaApiOptions?): String? =
    override?.hmacSecret ?: this?.hmacSecret
