package com.nearchat.data.video

import com.nearchat.data.wifidirect.WifiDirectFallbackTransport
import org.junit.Assert.*
import org.junit.Test

class NetworkAndCodecHelpersTest {

    @Test
    fun splitAvcCsdExtractsSpsIntoCsd0AndPpsIntoCsd1() {
        val fakeSps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E)
        val fakePps = byteArrayOf(0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val combined = fakeSps + fakePps

        val (csd0, csd1) = VideoCallEngine.splitAvcCsd(combined)
        assertArrayEquals(fakeSps, csd0)
        assertNotNull(csd1)
        assertArrayEquals(fakePps, csd1)
    }

    @Test
    fun sameSlash24SubnetMatchesOnlySameLocalSubnet() {
        assertTrue(WifiDirectFallbackTransport.isSameSlash24Subnet("192.168.49.1", "192.168.49.42"))
        assertFalse(WifiDirectFallbackTransport.isSameSlash24Subnet("192.168.49.1", "192.168.1.42"))
        assertFalse(WifiDirectFallbackTransport.isSameSlash24Subnet("10.0.0.1", "192.168.49.1"))
        assertFalse(WifiDirectFallbackTransport.isSameSlash24Subnet(null, "192.168.49.1"))
    }
}
