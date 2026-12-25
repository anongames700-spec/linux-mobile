package org.linuxmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.linuxmobile.core.distro.CloudInitIsoBuilder
import org.linuxmobile.core.distro.DistroCatalog
import org.linuxmobile.core.vnc.KeysymMap
import java.io.File

class CloudInitAndKeysymTest {

    @Test
    fun generatesValidIso9660Cidata() {
        val out = File.createTempFile("lm-seed-", ".iso")
        try {
            val meta = CloudInitIsoBuilder.buildMetaDataYaml("test-1", "linux-mobile")
            val user = CloudInitIsoBuilder.buildUserDataYaml(
                "linux-mobile", "linux", "linux", DistroCatalog.UBUNTU_24_04_XFCE
            )
            CloudInitIsoBuilder.generateNoCloudIso(out, meta, user)
            val bytes = out.readBytes()
            assertTrue("ISO should exceed PVD + directory sectors", bytes.size >= 23 * 2048)

            // Verify PVD type (1) and CD001 signature at sector 16
            val pvdOffset = 16 * 2048
            assertEquals(1, bytes[pvdOffset].toInt())
            assertEquals("CD001", String(bytes, pvdOffset + 1, 5, Charsets.US_ASCII))
            val volId = String(bytes, pvdOffset + 40, 32, Charsets.US_ASCII).trim()
            assertEquals("cidata", volId)

            // Verify meta-data and user-data payload presence
            val rawText = String(bytes, Charsets.UTF_8)
            assertTrue(rawText.contains("instance-id: test-1"))
            assertTrue(rawText.contains("xfce4"))
        } finally {
            out.delete()
        }
    }

    @Test
    fun mapsUnicodeToX11Keysyms() {
        assertEquals('a'.code, KeysymMap.unicodeToKeysym('a'.code))
        assertEquals('Z'.code, KeysymMap.unicodeToKeysym('Z'.code))
        assertEquals(0x01000623, KeysymMap.unicodeToKeysym(0x0623)) // Arabic letter Alef with Hamza
    }
}
