package pro.branta.exceptions

/** Why a [BrantaPaymentException] was thrown, for the cases a caller can act on. */
enum class BrantaPaymentReason(val wire: String) {
    /** The API key was issued for a different environment than the one the SDK is set to. Nothing was sent. */
    ApiKeyWrongEnvironment("api_key_wrong_environment")
}

class BrantaPaymentException(
    message: String,
    /** Set for the cases in [BrantaPaymentReason], otherwise null. */
    val reason: BrantaPaymentReason? = null
) : Exception(message)
