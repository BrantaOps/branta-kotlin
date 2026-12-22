# Branta Kotlin SDK

Kotlin SDK published to Maven Central as `pro.branta:branta`. Consumers (wallets, platforms, parent platforms) call `BrantaService` to look up or post payments to Branta. `README.md` is the install, constructor, and samples guide.

## Behavior contract

What `verify` returns and how native ETH, ERC-681, Solana Pay, `tron:`, and `ton://transfer` URIs and Spark invoices are parsed: [Status rules](https://developer.branta.pro/setup/send/status-rules). Which rails encrypt with what key: [Encryption](https://developer.branta.pro/setup/receive/encryption). Send handling is on [Send](https://developer.branta.pro/setup/send), and the type list on [Destination types](https://developer.branta.pro/destination-types). Do not restate them here. Change the docs first, then the SDK.

Invariants that break silently. Check them before you change `verify` or `addPayment`:

- A raw on-chain address (including `tb1` / `bcrt1` / bare `0x`) is `unknown` and does not GET.
- A swapped address is `tampered`. `unknown`, `tampered`, and `incomplete` are returned, never thrown.
- The token is `matchedDestinations[].type`, never the URI scheme.
- A logo-domain mismatch throws. Every other lookup failure is a status.
- `addPayment` encrypts a copy and leaves the caller's `Payment` unchanged.
- The payment POST sends `X-Branta-SDK: <language>/<version>`. A GET never does. [SDK header](https://developer.branta.pro/tech/api/receive#sdk-header)
- `src/test/resources/fixtures/native-eth-uris.json` is the native ETH URI vector list shared by every Branta SDK. Change a vector in all of them together.
- `src/test/resources/fixtures/spark-invoices.json` is the Spark invoice list shared by every Branta SDK: parse vectors (what is and is not an invoice) and the derived-key vector (secret and ciphertext). Change a vector in all of them together.
- `src/test/resources/fixtures/brand-lookups.json` is the shared-key brand lookup list shared by every Branta SDK: the raw GET body and what `verify` must expose. Change a case in all of them together.
- Keep parity with every 5.x Branta SDK. A public method added or changed here is mirrored in each of them.

## Kotlin specifics

- A logo-domain mismatch throws `BrantaPaymentException`.
- `DestinationType` is only what `addPayment` accepts. There is no `usdc_ton`. It waits on a named TON USDC jetton master.
- `hmacSecret` signs `POST /v2/payments` for platforms with Require HMAC on. It is not deprecated. For parent platforms, a shared `apiKey` plus `setBrand` replaces the deprecated per-client HMAC flow.
- `setBrand(name, logoUrl, logoLightUrl)` is the method and `brand` is the wire field. `setChildPlatform`, `Payment.childPlatform`, and `effectiveBrand` were removed in 5.0. Only `brand` is read and sent. Parsing ignores `child_platform`, and logo-domain checks use only `brand`.
- Hosts: production `https://api.branta.pro`, staging `https://api.staging.branta.pro`, localhost `http://localhost:3000`. Unset environment means staging.
- A prefixed key (`branta_live_` Production, `branta_staging_` Staging, `branta_dev_` Localhost, case-sensitive) that does not match the environment the call goes to (per-call override, then constructor, then staging) makes `addPayment` throw `BrantaPaymentException` with `reason == BrantaPaymentReason.ApiKeyWrongEnvironment` (`wire` is `api_key_wrong_environment`), and `isApiKeyValid` return `false`, before any request. A missing key is still `Unauthorized` first. Unprefixed keys are not checked. The message never contains the key. `verify` uses no key.
- `timeout: java.time.Duration?` on the `BrantaService` constructors. Default 30 seconds; null, zero, or negative means the default (never throws). It applies to the default OkHttp client (call/connect/read/write) and to a supplied `httpClient` only when positive. A lookup that times out is `incomplete`. A post that times out throws an `IOException`. CI gates Sources line coverage at ≥80% via Kover.

## Commands

```bash
./gradlew test
./gradlew test koverVerify
BRANTA_RUN_INTEGRATION=1 BRANTA_API_KEY=… ./gradlew test --tests pro.branta.MultiRailRoundTripTest
```

Live write/lookup tests (`ExampleQrCodesTest`, `LiveStagingCombosTest`, `MultiRailRoundTripTest`) run only when `BRANTA_RUN_INTEGRATION=1` (and `BRANTA_API_KEY` for POST).

Release: bump `version` in `build.gradle.kts`, add a `CHANGELOG.md` entry, run `./gradlew publishToMavenCentral --no-configuration-cache` (GPG signing and Maven Central credentials come from the maintainer's `~/.gradle/gradle.properties`, never the repo), click Publish in the Central Portal, then tag the release commit `vX.Y.Z` and push the tag. Do not publish until asked.

## Layout

Public API lives in `pro.branta`, `pro.branta.enums`, `pro.branta.models`, and `pro.branta.exceptions`: `BrantaService`, `PaymentBuilder`, `BrantaApiOptions`, `BrantaEnvironment`, `DestinationType`, `VerifyStatus`, `VerifyResult`, `AddPaymentResult`, payment models, and `BrantaPaymentException`.

Do **not** make public: `BrantaClient` / `HttpBrantaClient`, `QrParser`, `AesEncryption`, the rail tables (`EvmTokenRails`, `evmTokenType`, `SolanaTokenRails`, `solanaTokenType`, `TronTokenRails`, `tronTokenType`, `TonTokenRails`, `tonTokenType`), `isSolanaType`, `isTronType`, `isTonType`, or `isSecretKeyAddress`. Prefer `internal` for those. `PublicApiTest` locks companion/helper visibility with kotlin-reflect.
