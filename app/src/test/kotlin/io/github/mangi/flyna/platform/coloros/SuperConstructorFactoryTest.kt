package io.github.mangi.flyna.platform.coloros

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32

class SuperConstructorFactoryTest {
    @Test fun generatedDexHasValidHeaderHashesAndDimensions() {
        val dex = SuperConstructorFactory.buildViewGroupFactoryDex(
            "Lcom/oplus/smartsidebar/panelview/edgepanel/allpanel/AllAppPanelView;",
        )
        val buffer = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals("dex\n035\u0000", dex.copyOfRange(0, 8).toString(Charsets.US_ASCII))
        assertEquals(dex.size, buffer.getInt(32))
        assertEquals(0x70, buffer.getInt(36))
        assertEquals(0x12345678, buffer.getInt(40))

        val expectedSha1 = MessageDigest.getInstance("SHA-1").apply {
            update(dex, 32, dex.size - 32)
        }.digest()
        assertArrayEquals(expectedSha1, dex.copyOfRange(12, 32))

        val expectedAdler = Adler32().apply {
            update(dex, 12, dex.size - 12)
        }.value.toInt()
        assertEquals(expectedAdler, buffer.getInt(8))
    }
}
