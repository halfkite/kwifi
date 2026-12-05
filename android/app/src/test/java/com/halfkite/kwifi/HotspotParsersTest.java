package com.halfkite.kwifi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.halfkite.kwifi.core.HotspotEngine;
import com.halfkite.kwifi.core.HotspotEngine.NeighborEntry;
import com.halfkite.kwifi.core.Models.HotspotConfig;
import java.util.Map;
import org.junit.Test;

public class HotspotParsersTest {
    @Test
    public void defaultConfigEnablesOfflineHotspot() {
        HotspotConfig cfg = new HotspotConfig();
        assertTrue(cfg.offlineHotspot);
    }
    @Test
    public void parsesProcNetDev() {
        String sample = ""
                + "Inter-|   Receive                                                |  Transmit\n"
                + " face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets\n"
                + "    lo: 12345 10 0 0 0 0 0 0 12345 10 0 0 0 0 0 0\n"
                + " wlan1: 987654 500 0 0 0 0 0 0 4567890 1200 0 0 0 0 0 0\n";
        Map<String, long[]> res = HotspotEngine.parseProcNetDev(sample);
        assertNotNull(res.get("wlan1"));
        assertEquals(987654L, res.get("wlan1")[0]);
        assertEquals(4567890L, res.get("wlan1")[1]);
    }

    @Test
    public void parsesIpNeighAndSkipsFailed() {
        String sample = ""
                + "192.168.43.10 dev wlan1 lladdr FC:43:45:AB:79:48 REACHABLE\n"
                + "192.168.43.11 dev wlan1 lladdr 00:00:00:00:00:00 FAILED\n"
                + "fe80::1 dev wlan1 lladdr 96:73:dc:2f:10:75 STALE\n";
        Map<String, NeighborEntry> res = HotspotEngine.parseIpNeigh(sample);
        assertEquals(1, res.size());
        NeighborEntry e = res.get("fc:43:45:ab:79:48");
        assertNotNull(e);
        assertEquals("192.168.43.10", e.ip);
    }

    @Test
    public void parsesProcNetArpAndDhcpLeases() {
        String arp = ""
                + "IP address       HW type     Flags       HW address            Mask     Device\n"
                + "192.168.43.22    0x1         0x2         a4:83:e7:01:02:03     *        wlan1\n"
                + "192.168.1.1      0x1         0x2         11:22:33:44:55:66     *        wlan0\n";
        Map<String, NeighborEntry> arpMap = HotspotEngine.parseProcNetArp(arp, "wlan1");
        assertEquals(1, arpMap.size());
        assertTrue(arpMap.containsKey("a4:83:e7:01:02:03"));

        String leases = "1700000000 a4:83:e7:01:02:03 192.168.43.22 iPhone-15 01:a4:83:e7:01:02:03\n";
        Map<String, String> leaseMap = HotspotEngine.parseDhcpLeases(leases);
        assertEquals("iPhone-15", leaseMap.get("a4:83:e7:01:02:03"));
    }

    @Test
    public void parsesIptablesCountersAndBlockDrops() {
        String acct = ""
                + "Chain KWIFI_ACCT (1 references)\n"
                + "    pkts      bytes target     prot opt in     out     source               destination\n"
                + "     120   150000 RETURN     all  --  *      *       0.0.0.0/0            192.168.43.22\n"
                + "      45    12000 RETURN     all  --  *      *       192.168.43.22        0.0.0.0/0\n";
        Map<String, long[]> c = HotspotEngine.parseIptablesCounters(acct);
        assertNotNull(c.get("192.168.43.22"));
        assertEquals(150000L, c.get("192.168.43.22")[0]);
        assertEquals(12000L, c.get("192.168.43.22")[1]);

        String blk = ""
                + "Chain KWIFI_BLOCK (1 references)\n"
                + "    pkts      bytes target     prot opt in     out     source               destination\n"
                + "      42     3360 DROP       all  --  *      *       0.0.0.0/0            0.0.0.0/0            MAC FC:43:45:AB:79:48\n";
        Map<String, Long> drops = HotspotEngine.parseBlockDrops(blk);
        assertEquals(Long.valueOf(42L), drops.get("fc:43:45:ab:79:48"));
    }

    @Test
    public void formatsRatesCleanly() {
        assertEquals("0 B/s", HotspotEngine.formatRate(0));
        assertEquals("512 B/s", HotspotEngine.formatRate(512));
        assertEquals("1.5 KB/s", HotspotEngine.formatRate(1536));
        assertEquals("2.0 MB/s", HotspotEngine.formatRate(2L * 1024 * 1024));
    }
}
