package pro.branta

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import pro.branta.enums.DestinationType

class BrantaExtensionsTest {

    @Test
    fun `isBolt11 returns true for lnbc prefix`() = assertTrue("lnbc100n1ptest".isBolt11())

    @Test
    fun `isBolt11 returns true for lntb prefix`() = assertTrue("lntb100n1ptest".isBolt11())

    @Test
    fun `isBolt11 returns true for lnbcrt prefix`() = assertTrue("lnbcrt100n1ptest".isBolt11())

    @Test
    fun `isBolt11 returns true case insensitive`() = assertTrue("LNBC100N1PTEST".isBolt11())

    @Test
    fun `isBolt11 returns false for non-bolt11`() = assertFalse("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa".isBolt11())

    @Test
    fun `isArk returns true for ark1 prefix`() = assertTrue("ark1testaddress".isArk())

    @Test
    fun `isArk returns true case insensitive`() = assertTrue("ARK1TESTADDRESS".isArk())

    @Test
    fun `isArk returns true for tark1 prefix`() {
        assertTrue("tark1testaddress".isArk())
        assertTrue("TARK1TESTADDRESS".isArk())
    }

    @Test
    fun `isArk returns false for non-ark`() = assertFalse("bc1qtest".isArk())

    @Test
    fun `isSilentPayment returns true for sp1 prefix`() = assertTrue("sp1testaddress".isSilentPayment())

    @Test
    fun `isSilentPayment returns true for tsp1 prefix`() = assertTrue("tsp1testaddress".isSilentPayment())

    @Test
    fun `isSilentPayment returns false for non-silent`() = assertFalse("bc1qtest".isSilentPayment())

    @Test
    fun `getDerivedKeyType returns Bolt11 for bolt11 invoice`() =
        assertEquals(DestinationType.Bolt11, "lnbc100n1ptest".getDerivedKeyType())

    @Test
    fun `getDerivedKeyType returns ArkAddress for ark address`() {
        assertEquals(DestinationType.ArkAddress, "ark1testaddress".getDerivedKeyType())
        assertEquals(DestinationType.ArkAddress, "tark1testaddress".getDerivedKeyType())
    }

    @Test
    fun `getDerivedKeyType returns SilentPayment for silent payment`() =
        assertEquals(DestinationType.SilentPayment, "sp1testaddress".getDerivedKeyType())

    @Test
    fun `getDerivedKeyType returns SparkInvoice for a spark invoice`() {
        val invoice = "spark1p" + "q".repeat(150)
        assertEquals(DestinationType.SparkInvoice, invoice.getDerivedKeyType())
        assertEquals(DestinationType.SparkInvoice, invoice.uppercase().getDerivedKeyType())
    }

    @Test
    fun `getDerivedKeyType returns null for a spark address`() =
        assertNull("spark1pgssyuuuhnrrdjswal5c3s3rafw9w3y5dd4cjy3duxlf7hjzkp0rqx6dj6mrhu".getDerivedKeyType())

    @Test
    fun `isSparkInvoice accepts all five network prefixes`() {
        for (prefix in listOf("spark1", "sparkrt1", "sparkt1", "sparks1", "sparkl1")) {
            assertTrue((prefix + "q".repeat(120)).isSparkInvoice(), prefix)
        }
    }

    @Test
    fun `isSparkInvoice needs more than 100 characters`() {
        assertFalse(("spark1" + "q".repeat(94)).isSparkInvoice())
        assertTrue(("spark1" + "q".repeat(95)).isSparkInvoice())
    }

    @Test
    fun `isSparkInvoice rejects characters outside bech32 and unlisted prefixes`() {
        assertFalse(("spark1" + "q".repeat(120) + "b").isSparkInvoice())
        assertFalse(("sparkx1" + "q".repeat(120)).isSparkInvoice())
        assertFalse(("spark" + "q".repeat(120)).isSparkInvoice())
        assertFalse("".isSparkInvoice())
    }

    @Test
    fun `getDerivedKeyType returns null for bitcoin address`() =
        assertNull("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa".getDerivedKeyType())

    @Test
    fun `toNormalizedHash lowercases before hashing`() {
        assertEquals("lnbc100n1ptest".toNormalizedHash(), "LNBC100N1PTEST".toNormalizedHash())
    }

    // Fixed vectors, asserted by every Branta SDK.
    @Test
    fun `toNormalizedHash fixed vector matches every sdk`() {
        assertEquals("9F86D081884C7D659A2FEAA0C55AD015A3BF4F1B2B0B822CD15D6C15B0F00A08", "test".toNormalizedHash())
        assertEquals("9F86D081884C7D659A2FEAA0C55AD015A3BF4F1B2B0B822CD15D6C15B0F00A08", "TEST".toNormalizedHash())
        assertEquals(
            "261D7974DC0541402A222AC17973D3FF412878C1C179FCD4D866094D610B4496",
            "LNBC10U1PTestInvoice".toNormalizedHash(),
        )
    }

    @Test
    fun `toNormalizedHash returns uppercase hex`() {
        val hash = "test".toNormalizedHash()
        assertTrue(hash.matches(Regex("[0-9A-F]+")))
    }

    @Test
    fun `toUrlFragment produces correct fragment string`() {
        val keys = linkedMapOf("id1" to "secret1", "id2" to "secret2")
        assertEquals("#k-id1=secret1&k-id2=secret2", keys.toUrlFragment())
    }

    @Test
    fun `toUrlFragment with single key`() {
        assertEquals("#k-abc=xyz", mapOf("abc" to "xyz").toUrlFragment())
    }
}
