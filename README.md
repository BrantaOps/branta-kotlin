# Branta Kotlin SDK

Kotlin SDK for [Branta](https://developer.branta.pro). Status handling and parent platforms are in the [developer docs](https://developer.branta.pro).

## Requirements

- JVM 11 / Android API 26 or higher
- Kotlin 2.x

## Install

[![Maven Central](https://img.shields.io/maven-central/v/pro.branta/branta)](https://central.sonatype.com/artifact/pro.branta/branta)

Use the latest version from Maven Central.

```kotlin
dependencies {
    implementation("pro.branta:branta:<version>")
}
```

## Send

`verify` is a suspend function. Scan and paste use the same call.

```kotlin
val service = BrantaService(environment = BrantaEnvironment.Production)

val result = service.verify(input)

when (result.status) {
    VerifyStatus.Match -> {
        // verified: result.payments, result.matchedDestinations, result.verifyUrl
    }
    VerifyStatus.Unknown -> {}
    VerifyStatus.Tampered -> {}
    VerifyStatus.Incomplete -> {}
}
```

What to show for each status: [Send](https://developer.branta.pro/setup/send). What produces each status: [Status rules](https://developer.branta.pro/setup/send/status-rules).

## Receive

```kotlin
val service = BrantaService(
    environment = BrantaEnvironment.Production,
    apiKey = "<api-key>"
)

val payment = PaymentBuilder()
    .setDescription("Invoice #12345")
    .addDestination("bc1q…", DestinationType.BitcoinAddress)
    .setTtl(600) // seconds. Omit to use the server default. 0 posts as 30 seconds.
    .build()

val result = service.addPayment(payment)
// Store result.secret with the invoice. Put branta_id and branta_secret on the QR.
// Link the sender to result.verifyUrl.
```

`addPayment` accepts the types on [Destination types](https://developer.branta.pro/destination-types).

### Brand

A shared-key platform tags each payment with the payee it was made for: a name plus optional logo source URLs.

```kotlin
val payment = PaymentBuilder()
    .addDestination("bc1q…", DestinationType.BitcoinAddress)
    .setBrand("Acme Coffee", logoUrl = "https://…/logo.png", logoLightUrl = "https://…/logo-light.png")
    .build()
```

### HMAC signing

Create a Secret in Guardrail and set it as `hmacSecret`. The service signs each `addPayment`. Keep it server-side. See [HMAC signing](https://developer.branta.pro/setup/receive/hmac-signing).

```kotlin
val service = BrantaService(
    environment = BrantaEnvironment.Production,
    apiKey = "<api-key>",
    hmacSecret = "<secret>"
)
```
