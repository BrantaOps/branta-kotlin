package pro.branta

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import pro.branta.enums.BrantaEnvironment
import pro.branta.enums.VerifyStatus
import kotlin.test.assertNotNull

/**
 * Verify of a shared-key brand lookup. The cases in `fixtures/brand-lookups.json` are shared by every
 * Branta SDK: the raw lookup body for a brand and what the wallet must be able to read after verify.
 * A null expectation means the field is absent.
 */
@Suppress("DEPRECATION")
class BrandLookupTest {
    private fun serviceReturning(body: JsonElement): BrantaService {
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toString().toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        // Staging, so the logo urls in the fixture are the same origin as the API.
        return BrantaService(environment = BrantaEnvironment.Staging, httpClient = httpClient)
    }

    private fun text(element: JsonElement?): String? =
        if (element == null || element is JsonNull) null else element.jsonPrimitive.contentOrNull

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `brand lookup exposes the brand and the parent`(name: String) = runTest {
        val brandCase = loadCases().first { it.getValue("name").jsonPrimitive.content == name }
        val expected = brandCase.getValue("expected").jsonObject

        val result = serviceReturning(brandCase.getValue("response"))
            .verify(brandCase.getValue("uri").jsonPrimitive.content)

        assertEquals(VerifyStatus.Match, result.status)
        val payment = result.payments.single()

        // The brand arrives as the main card, in the same fields as any platform.
        assertEquals(text(expected["platform"]), payment.platform)
        assertEquals(text(expected["platformLogoUrl"]), payment.platformLogoUrl)
        assertEquals(text(expected["platformLogoLightUrl"]), payment.platformLogoLightUrl)

        val parent = expected["parentPlatform"]
        if (parent == null || parent is JsonNull) {
            assertNull(payment.parentPlatform)
        } else {
            val parentObject = parent.jsonObject
            val actual = assertNotNull(payment.parentPlatform)
            assertEquals(text(parentObject["name"]), actual.name)
            assertEquals(text(parentObject["logoUrl"]), actual.logoUrl)
            assertEquals(text(parentObject["logoLightUrl"]), actual.logoLightUrl)
        }

        // A lookup carries the brand as the platform, never as a separate brand.
        assertNull(payment.brand)
        assertNull(payment.childPlatform)
        assertEquals("bc1qgw3dzmhnyvcswc9r0v0z0ajtp8ulm4nuyeahwr", result.matchedDestinations.single().value)
    }

    companion object {
        private fun loadCases(): List<JsonObject> {
            val stream = checkNotNull(BrandLookupTest::class.java.getResourceAsStream("/fixtures/brand-lookups.json")) {
                "fixtures/brand-lookups.json is missing from the test resources"
            }
            val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
            return Json.parseToJsonElement(text).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        }

        @JvmStatic
        fun cases(): List<String> = loadCases().map { it.getValue("name").jsonPrimitive.content }
    }
}
