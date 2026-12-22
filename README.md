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

### API key and environment

A key starts with the environment that issued it: `branta_live_` (Production), `branta_staging_` (Staging), `branta_dev_` (Localhost). If it does not match `environment`, `addPayment` throws before sending anything, and `isApiKeyValid` returns `false`.

```kotlin
try {
    service.addPayment(payment)
} catch (e: BrantaPaymentException) {
    if (e.reason == BrantaPaymentReason.ApiKeyWrongEnvironment) {
        // "This API key was issued for Production but the SDK is set to Staging. ..."
    }
}
```

A key with no prefix is not checked. An unset `environment` is staging.

### Timeout

Each HTTP call times out after 30 seconds. Set another limit with `timeout`:

```kotlin
val service = BrantaService(
    environment = BrantaEnvironment.Production,
    timeout = Duration.ofSeconds(10)
)
```

Null, zero, or negative means 30 seconds. A lookup that times out is `incomplete`. A post that times out throws an `IOException`. It also applies to an `httpClient` you pass in, when it is positive. In that case the SDK copies your client and sets its call, connect, read, and write timeouts all to this one value, replacing any finer settings you made. Leave `timeout` unset to keep your own.

### Upgrading from 4.x

- Use a key that matches the environment.
- Replace `setChildPlatform` with `setBrand`, and `payment.childPlatform` with `payment.brand`.
- Hosts are now `api.branta.pro` and `api.staging.branta.pro`. Set `environment` and do not hard-code a host.

### HMAC signing

Create a Secret in Guardrail and set it as `hmacSecret`. The service signs each `addPayment`. Keep it server-side. See [HMAC signing](https://developer.branta.pro/setup/receive/hmac-signing).

```kotlin
val service = BrantaService(
    environment = BrantaEnvironment.Production,
    apiKey = "<api-key>",
    hmacSecret = "<secret>"
)
```
