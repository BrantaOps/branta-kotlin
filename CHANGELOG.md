# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [5.0.0] - 2026-12-22

### Changed
- **Breaking:** `BrantaEnvironment` hosts. Production is `https://api.branta.pro` and staging is `https://api.staging.branta.pro`. They were `https://guardrail.branta.pro` and `https://staging.guardrail.branta.pro`. Localhost is unchanged. An unset environment is still staging.
- **Breaking:** an API key issued for one environment is rejected in another, before any request. A key is `branta_live_…` (Production), `branta_staging_…` (Staging), or `branta_dev_…` (Localhost). If the prefix does not match the environment, `addPayment` throws a `BrantaPaymentException` whose `reason` is `BrantaPaymentReason.ApiKeyWrongEnvironment` (`api_key_wrong_environment`), and `isApiKeyValid` returns `false`. The message never contains the key. A key with no prefix, issued before prefixes existed, is not checked. `verify` sends no key and is unchanged.

### Added
- `BrantaPaymentException.reason`, a `BrantaPaymentReason?` with a `wire` string. It is `null` except for `ApiKeyWrongEnvironment`. `BrantaPaymentException(message)` still compiles.
- `timeout: java.time.Duration?` on the `BrantaService` constructors sets the wall-clock limit for each HTTP call. The default is 30 seconds, and `null`, zero, or negative means the default. It applies to the default HTTP client, and to a supplied `httpClient` when it is positive. A lookup that times out is `incomplete`. A post that times out throws an `IOException`.

### Removed
- **Breaking:** `Payment.childPlatform`, `PaymentBuilder.setChildPlatform`, and the internal `effectiveBrand`, deprecated since `brand` was added in 4.5.0. Use `brand` and `setBrand`. The SDK ignores `child_platform` in a response.

### Fixed
- `verifyUrl` no longer carries a readable destination. Opening the link sends its path to Branta. A bolt11, Ark, silent payment, or Spark invoice now links its encrypted value instead of the readable one, including on `incomplete`. An `ethereum:`, `solana:`, `tron:`, or `ton:` URI that the SDK cannot bind used to put the whole URI in the link, including any `branta_secret` in it. A result with nothing safe to link, such as a raw on-chain address, now has an empty `verifyUrl`, so show no link for it.

### Upgrading from 4.x
- Use a key that matches the environment, or change the environment. Check `reason == BrantaPaymentReason.ApiKeyWrongEnvironment` to tell this apart from other failures.
- Replace `setChildPlatform(name, logoUrl, logoLightUrl)` with `setBrand(name, logoUrl, logoLightUrl)`, and `payment.childPlatform` with `payment.brand`.
- Stop pinning the old `guardrail.branta.pro` hosts. Set `environment` and the SDK picks the host.
- Raise the dependency to `pro.branta:branta:5.0.0`.

## [4.8.0] - 2026-12-07

### Added
- `DestinationType.SparkInvoice` (`spark_invoice`) for Spark invoices, for sats or a Spark token such as USDB. It is a derived-key type like bolt11: `addPayment` encrypts it with the SHA-256 of the lowercased invoice, and `verify` looks it up from the invoice alone. The invoice is not decoded, so the asset and amount are not read.
- `verify` accepts a bare Spark invoice: one of `spark1`, `sparkrt1`, `sparkt1`, `sparks1`, or `sparkl1`, then only Bech32 characters, in any letter case, and more than 100 characters.
  - `unknown`, with no lookup: a Spark address (68 to 70 characters, an identity key with no signature), a `spark:` URI, or any string that is not a bare invoice.
  - `addPayment` throws for a `spark_invoice` destination that is not an invoice.

## [4.7.0] - 2026-12-05

### Added
- `DestinationType.EthEthereum` (`eth_ethereum`) for native ETH on Ethereum mainnet. `addPayment` encrypts it with a random secret like every other secret-key type.
- `verify` accepts native ETH transfer URIs: `ethereum:<0x address>@1?value=<wei>&branta_id=<id>&branta_secret=<secret>`.
  - The URI selects only `eth_ethereum`. The recipient is the path, matched with case ignored, like a token recipient. `value`, `gas`, `gasLimit`, and `gasPrice` are not bound.
  - `unknown`, with no lookup: no chain id, any chain id other than exactly `@1` (including `@01`), a function or any other path segment (`/transfer`, `;key=value`), an ENS name or `pay-` form, a recipient that is not a lowercase `0x` plus 40 hex characters (`0X…` and percent-encoded forms are `unknown`), or an `address` query key in any letter case. A bare `0x…` address is still `unknown`.
- `verify` accepts `ton://transfer` jetton transfer URIs for USDT on TON (`UsdtTon`): `ton://transfer/<recipient>?jetton=<master>&branta_id=<id>&branta_secret=<secret>`.
  - The `jetton` master selects the type. The recipient is the bound value, matched as the exact string. Both are case-sensitive, so another form of the same wallet (`UQ…` for `EQ…`) is `tampered`. `amount`, `text`, `bin`, and `exp` are not bound.
  - `unknown`, with no lookup: no `jetton` (native Toncoin), an unlisted master, a host other than lowercase `transfer`, userinfo or a port before the path (`ton://x@transfer/…`, `ton://transfer:80/…`), a `..` or `.` segment, or a recipient that is not a 48-character base64url address.

## [4.6.0] - 2026-12-02

### Added
- `verify` accepts `tron:` transfer URIs for USDT on Tron (`UsdtTron`): `tron:<recipient>?token=<contract>&branta_id=<id>&branta_secret=<secret>`.
  - The `token` contract selects the type. The recipient is the bound value. Both are case-sensitive. `amount` is not bound.
  - `unknown`, with no lookup: no `token` (native TRX), an unlisted contract, or a recipient that is not a 34-character Tron address.

## [4.5.0] - 2026-12-01

### Added
- `verify` accepts Solana Pay transfer URIs for USDT and USDC on Solana (`UsdtSolana`, `UsdcSolana`): `solana:<recipient>?spl-token=<mint>&amount=<decimal>&branta_id=<id>&branta_secret=<secret>`.
  - The `spl-token` mint selects the type. The recipient is the bound value. Both are case-sensitive. `amount` is not bound.
  - `unknown`, with no lookup: no `spl-token` (native SOL), an unlisted mint, or a transaction-request URL.
- `PaymentBuilder.setBrand(name, logoUrl, logoLightUrl)` and `Payment.brand`. A brand is the payee a shared-key platform tags a payment with: a name plus optional logo source URLs.

### Deprecated
- `PaymentBuilder.setChildPlatform` and `Payment.childPlatform` are deprecated in favor of `setBrand` and `brand`. They still work: `setChildPlatform` delegates to `setBrand`, and a Payment with only `childPlatform` set is sent as `brand`. Responses with either `brand` or `child_platform` populate both properties; `brand` wins when both are present.

### Changed
- `POST /v2/payments` now sends `brand` (`name`, `logo_url`, `logo_light_url`) and never `child_platform`.
- Logo-domain mismatch errors for the brand report `brand.logoUrl` / `brand.logoLightUrl` instead of `childPlatform.*`.
- `POST /v2/payments` now sends an `X-Branta-SDK` header (language and SDK version). GETs are unchanged.
- `hmacSecret` on `BrantaApiOptions` and the matching `BrantaService` constructor are no longer `@Deprecated`. Platforms with Require HMAC on need them to sign `addPayment`. Only the per-client parent-platform flow is deprecated; a shared `apiKey` with `setChildPlatform` replaces it.

### Documentation
- README documents HMAC signing and links the developer docs.

## [4.4.0] - 2026-11-17

### Added
- Destination types `UsdtBase`, `UsdcBase`, `UsdtArbitrum`, and `UsdcArbitrum`. `addPayment` encrypts them with the same UUID secret as the other stablecoin address rails.

### Changed
- `verify` takes EVM USDT and USDC as ERC-681 `ethereum:<token-contract>@<chain-id>/transfer?address=<deposit>&uint256=<amount>`, plus `branta_id` and `branta_secret`. The chain id and token contract select one destination type. `uint256` is not part of the match.

### Fixed
- A `?` after a `#` is no longer read as a query, for `bitcoin:` and ERC-681 URIs alike. `bitcoin:…#frag?branta_id=…&branta_secret=…` used to read `branta_id` and `branta_secret` out of the fragment.

### Removed
- **Breaking:** `verify` no longer accepts `pol:`, `eth:`, `bsc:`, `tron:`, `ton:`, or `sol:`. These return `unknown` without a lookup. Switch EVM stablecoin QR codes to the ERC-681 form above.

### Notes
- `addPayment` still encrypts `UsdtTron`, `UsdtTon`, `UsdtSolana`, and `UsdcSolana`. They have no verify URI.

## [4.3.0] - 2026-11-12

### Added
- Multi-rail stablecoin destination types `UsdtEthereum`, `UsdcEthereum`, `UsdtBsc`, `UsdcBsc`, `UsdtTron`, `UsdtTon`, `UsdtSolana`, `UsdcSolana`. `addPayment` encrypts them with a random secret. `verify` parses `eth:`, `bsc:`, `tron:`, `ton:`, and `sol:` URIs with `branta_id` / `branta_secret`, match-if-any within the scheme's family. A bare address is `unknown`. Token is on `matchedDestinations[].type`, not the URI scheme.

### Changed
- **Breaking for 4.2.0 callers:** family lists / `SecretKeyUriFamilies` / `isSecretKeyAddress` are `internal`.
- Malformed GET JSON / bad payment rows map to `incomplete` (not a thrown decode error). Non-array 200 bodies decode as an empty list.
- Default OkHttp client uses a 30s call/connect/read/write timeout so hung networks become `incomplete` on verify.
- `hmacSecret` on `BrantaApiOptions` / the matching `BrantaService` constructor is deprecated; prefer a shared `apiKey` with `PaymentBuilder.setChildPlatform`.

### Removed
- **Breaking for 4.2.0 callers:** `DestinationType.isPolygonEvm` (superseded by `SecretKeyUriFamilies` / `isSecretKeyAddress`).

### Notes
- `usdc_ton` is deferred until a platform names a concrete TON USDC jetton.

## [4.2.0] - 2026-11-10

### Added
- `DestinationType.UsdtPolygon` for Polygon USDT. `addPayment` encrypts the recipient with a random secret (same pattern as bitcoin). `verify` parses `pol:` URIs with `branta_id` / `branta_secret`; other query params (`value`, `currency`, `user`) are ignored for binding. A bare `0x` address is `unknown`. EVM address compare is case-insensitive.
- `DestinationType.UsdcPolygon` for Polygon USDC. Same secret-key encrypt / `pol:` verify path as `usdt_polygon`. Token is the destination type on the payment; `pol:` remains the Polygon EVM scheme for both.
- `DestinationType.PolygonEvm`, `isPolygonEvm`, and `isSecretKeyAddress`.
- `VerifyResult.matchedDestinations` on `match` — decrypted rails that bound the scan (token for `pol:` is on `type`).

### Changed
- `verify` of a `pol:` URI binds any Polygon EVM family member whose decrypted address matches (match-if-any).
- `pol:` parsing does not stamp a token `DestinationType` on the QR address. The scheme maps to the Polygon EVM family for verify; the token still comes from the matched payment destination.
- `verify` swap-checks only the secret-key rail family that matches the QR scheme, so a payment with both bitcoin and `usdt_polygon` no longer returns `tampered` for a valid single-rail QR.

## [4.0.0] - 2026-11-02

### Changed
- Breaking: `verify` replaces `getPaymentsByQrCode` and `getPayments`. It returns `match`, `unknown`, `tampered`, or `incomplete`. A swapped address is `tampered`. A 404, a bare address, and a bolt11 / Ark / silent-payment lookup that does not decrypt are `unknown`. 5xx, 429, and no network are `incomplete`.
- Breaking: removed `PrivacyMode`. Every destination is encrypted. `BrantaClientOptions` and `BrantaServerBaseUrl` are now `BrantaApiOptions` and `BrantaEnvironment`.
- Breaking: `Destination.id` is the public name for the wire field `zk_id`. `addPayment` encrypts a copy and leaves the caller's `Payment` unchanged. Description is stored in encrypted metadata. An unset TTL is omitted. `DestinationType` is `bitcoin_address`, `bolt11`, `ark_address`, and `silent_payment`.
- The public library no longer includes the HTTP client, QR parser, AES helpers, or `QrParseException`. Sources moved out of the `pro.branta.v2` package. HTTP paths stay `/v2/`.

## [3.2.4] - 2026-10-29

### Fixed
- `getPaymentsByQrCode` now requires every payable instruction in a QR code to match a destination decrypted from the Branta record. Previously a swapped address paired with a rewritten `branta_secret`, an added `lightning`/`ark`/`sp` leg, or a conflicting `bc=`/`tb=` address could still come back as verified. On-chain addresses in the path, `bc=` and `tb=` must now agree (otherwise `BrantaPaymentExceptionReason.Tampered`), and payments are only returned when the on-chain address and every hash-ZK leg decrypt. `bolt12`, `lno=`, `pay=`, and LNURL instructions cannot be verified and return no payments without a lookup (ported from `branta-js` #78)

## [3.2.3] - 2026-10-28

### Added
- Recognize signet and regtest Ark addresses (`tark1`) as `ark_address`, alongside mainnet `ark1`. Strict-mode hash-ZK lookup and registration treat them the same way as `ark1`.

### Fixed
- `btcPayServerPluginVersion` now serializes as `btc_pay_server_plugin_version`, the field name the API accepts. The previous name `btcpay_server_plugin_version` was ignored.

## [3.2.2] - 2026-09-30

### Fixed
- `getPaymentsByQrCode` now verifies that the plaintext Bitcoin address parsed from a scanned QR code matches the address decrypted via `branta_id`/`branta_secret`, throwing `BrantaPaymentException` with `reason = BrantaPaymentExceptionReason.Tampered` on mismatch. Closes a gap where an attacker could swap the visible address in a `bitcoin:` URI while leaving a legitimate, verified `branta_id`/`branta_secret` pair untouched (ported from `branta-js` 3.2.1)
- Fixed a same-origin validation gap: if the first payment in a `getPayments` response had no `platformLogoUrl`, validation silently stopped checking every later payment's logo URLs entirely. Logo-URL checks now run independently per payment, and now also cover `platformLogoLightUrl`, `parentPlatform.logoUrl`/`logoLightUrl`, and `childPlatform.logoUrl`/`logoLightUrl` (previously only `platformLogoUrl` was checked)

## [3.2.0] - 2026-07-11

### Added
- Initial release of the Branta Kotlin SDK for Android
- `BrantaService` with `getPaymentsByQrCode`, `getPayments`, `addPayment`, and `isApiKeyValid`
- `PaymentBuilder` fluent builder with ZK support, metadata encryption, and child platform tagging
- `QrParser` handles `bitcoin:`, `lightning:` URIs and plain-text values with full BIP-21 query string decoding
- AES-256-GCM encryption with deterministic nonce support for hash-ZK types (Bolt11, ArkAddress, SilentPayment)
- Encrypted metadata DEK envelope support
- `PrivacyMode.Strict` and `PrivacyMode.Loose` enforcement
- HMAC-SHA256 request signing for parent platform flows
- `ChildPlatform` support via `PaymentBuilder.setChildPlatform()`
- `ParentPlatform` on `Payment` response model
- Silent payment (`sp1`/`tsp1`) detection and ZK support
- Maven Central publishing via `com.vanniktech.maven.publish`
- Full unit test coverage with JUnit 5 + MockK
- Integration tests against staging and production environments
