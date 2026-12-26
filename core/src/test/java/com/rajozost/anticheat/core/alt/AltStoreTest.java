package com.rajozost.anticheat.core.alt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.InetAddress;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AltStoreTest {

    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes();
    private static final byte[] HOME = {(byte) 192, (byte) 168, 1, 20};
    private static final byte[] NEIGHBOUR = {(byte) 192, (byte) 168, 1, 77};
    private static final byte[] ELSEWHERE = {10, 0, 0, 1};

    /** A sensitivity-87 % player on 1.8.9 vanilla with Danish settings. */
    private static AltRecord player(String name, byte[] address, float step, AddressHasher h) {
        AltRecord r = new AltRecord(UUID.nameUUIDFromBytes(name.getBytes()));
        r.name = name;
        r.lastMillis = 1000L;
        r.addAddress(h.ip(address), h.subnet(address));
        r.brand = "vanilla";
        r.protocol = 47;
        r.locale = "da_dk";
        r.viewDistance = 8;
        r.chat = 1;
        r.skin = 0x7F;
        r.step = step;
        r.pingMillis = 23;
        return r;
    }

    @Test
    void hashesHideTheAddressButMatchItAndItsNetwork() {
        AddressHasher h = new AddressHasher(KEY);
        assertEquals(h.ip(HOME), h.ip(HOME.clone()));
        assertNotEquals(h.ip(HOME), h.ip(NEIGHBOUR));
        assertEquals(h.subnet(HOME), h.subnet(NEIGHBOUR));
        assertNotEquals(h.subnet(HOME), h.subnet(ELSEWHERE));
        assertNotEquals(h.ip(HOME), new AddressHasher("another-key-of-sixteen+".getBytes()).ip(HOME));
        assertEquals(0L, h.ip(null));
    }

    /** The second half of an IPv6 address is the computer's own invention, a new one every day. */
    @Test
    void anIpv6HomeKeepsItsHash() {
        AddressHasher h = new AddressHasher(KEY);
        byte[] today = ipv6(0x2a02, 0xaa1, 0x4c0, 0x17, 0x51d3, 0x99, 0xfe31, 0x7);
        byte[] tomorrow = ipv6(0x2a02, 0xaa1, 0x4c0, 0x17, 0xc0de, 0x4, 0x1, 0xbeef);
        byte[] neighbour = ipv6(0x2a02, 0xaa1, 0x4c0, 0x18, 0x51d3, 0x99, 0xfe31, 0x7);
        assertEquals(h.ip(today), h.ip(tomorrow));
        assertNotEquals(h.ip(today), h.ip(neighbour));
        assertEquals(h.subnet(today), h.subnet(neighbour));
        assertNotEquals(h.ip(today), h.subnet(today));
        long c = AltMatcher.compare(player("Alt", tomorrow, 0.2F, h), player("Cheater", today, 0.2F, h));
        assertTrue((AltMatcher.mask(c) & AltMatcher.IP) != 0);
    }

    private static byte[] ipv6(int... words) {
        byte[] a = new byte[16];
        for (int i = 0; i < 8; i++) {
            a[2 * i] = (byte) (words[i] >> 8);
            a[2 * i + 1] = (byte) words[i];
        }
        return a;
    }

    /** What a proxy or a tunnel gives every player alike links nobody. */
    @Test
    void addressesThatTellNothing() throws Exception {
        for (String a : new String[]{"127.0.0.1", "10.4.0.2", "172.16.0.5", "172.31.255.1", "192.168.1.20", "169.254.3.3",
                "100.64.0.9", "100.127.8.8", "0.0.0.0", "::", "::1", "fe80::1", "fec0::1", "fd12:3456::9", "fc00::1"}) {
            assertFalse(AddressHasher.tells(InetAddress.getByName(a).getAddress()), a);
        }
        for (String a : new String[]{"8.8.8.8", "100.63.0.1", "100.128.0.1", "172.15.0.1", "172.32.0.1", "192.167.1.1",
                "169.253.1.1", "2a02:aa1:4c0:17::1", "2001:db8::1"}) {
            assertTrue(AddressHasher.tells(InetAddress.getByName(a).getAddress()), a);
        }
        assertFalse(AddressHasher.tells(null));
        assertFalse(AddressHasher.tells(new byte[3]));
    }

    @Test
    void sameHomeAndMouseIsAStrongMatch() {
        AddressHasher h = new AddressHasher(KEY);
        AltRecord banned = player("Cheater", HOME, 0.1123F, h);
        AltRecord alt = player("FreshAlt", HOME, 0.1124F, h);
        long c = AltMatcher.compare(alt, banned);
        int mask = AltMatcher.mask(c);
        assertTrue((mask & AltMatcher.IP) != 0);
        assertTrue((mask & AltMatcher.SENSITIVITY) != 0);
        assertTrue(AltMatcher.score(c) >= 85, "score " + AltMatcher.score(c));
        assertTrue(AltMatcher.reasons(mask, alt).contains("same IP"));
    }

    @Test
    void neighbourWithAnotherMouseAndLanguageIsNoMatch() {
        AddressHasher h = new AddressHasher(KEY);
        AltRecord banned = player("Cheater", HOME, 0.1123F, h);
        AltRecord other = player("Neighbour", NEIGHBOUR, 0.30F, h);
        other.locale = "en_us";
        other.pingMillis = 60;
        assertTrue(AltMatcher.score(AltMatcher.compare(other, banned)) < 30);
    }

    /** The options screen does not undo a shared address: still the 60 points of an alert, and staff see the difference. */
    @Test
    void anotherSensitivityAndLanguageDoNotHideTheSameAddress() {
        AddressHasher h = new AddressHasher(KEY);
        AltRecord banned = player("Cheater", HOME, 0.1123F, h);
        AltRecord alt = player("FreshAlt", HOME, 0.30F, h);
        alt.locale = "en_us";
        alt.skin = 3;
        alt.viewDistance = 12;
        alt.pingMillis = 90;
        long c = AltMatcher.compare(alt, banned);
        assertEquals(AltMatcher.W_IP, AltMatcher.score(c));
        assertEquals("same IP, client vanilla, other sensitivity, other language",
                AltMatcher.reasons(AltMatcher.mask(c), alt));
    }

    @Test
    void sensitivityOfStepMatchesTheOptionsScreen() {
        assertEquals(100.0D, AltRecord.sensitivityPercent(0.15D), 1e-9);
        assertEquals(0.0D, AltRecord.sensitivityPercent(0.15D * 0.008D * 8.0D), 1e-9);
        assertTrue(Double.isNaN(AltRecord.sensitivityPercent(0.0D)));
    }

    @Test
    void storeFindsBannedMatchesAndSurvivesARestart(@TempDir File dir) throws Exception {
        AddressHasher h = new AddressHasher(KEY);
        File file = new File(dir, "alts.dat");
        AltStore store = new AltStore(file);
        store.upsert(player("Cheater", HOME, 0.1123F, h));
        store.upsert(player("Bystander", ELSEWHERE, 0.30F, h));
        UUID cheater = UUID.nameUUIDFromBytes("Cheater".getBytes());
        assertTrue(store.markBanned(cheater, "Cheater", "ReachA", 2000L));
        assertFalse(store.markBanned(cheater, "Cheater", "ReachA", 2001L));
        store.save();

        AltStore again = new AltStore(file);
        assertEquals(2, again.load());
        assertEquals(1, again.bannedCount());
        AltRecord alt = again.upsert(player("FreshAlt", HOME, 0.1123F, h));
        List<AltStore.Match> hits = again.matches(alt, true, false, 60, 5);
        assertEquals(1, hits.size());
        assertEquals("Cheater", hits.get(0).other.name);
        assertEquals("ReachA", hits.get(0).other.banReason);
        // From the banned side: the unbanned accounts like it.
        List<AltStore.Match> alts = again.matches(again.find("cheater"), false, true, 60, 5);
        assertEquals(1, alts.size());
        assertEquals("FreshAlt", alts.get(0).other.name);
        assertNotNull(again.find(cheater.toString()));
    }

    @Test
    void ipBansAndPurgeAndAddressHistory() {
        AddressHasher h = new AddressHasher(KEY);
        AltStore store = new AltStore(new File("unused"));
        AltRecord r = store.upsert(player("Roamer", HOME, 0.2F, h));
        AltRecord moved = player("Roamer", ELSEWHERE, 0.2F, h);
        moved.lastMillis = 5000L;
        store.upsert(moved);
        assertEquals(h.ip(ELSEWHERE), r.ips[0]);
        assertEquals(h.ip(HOME), r.ips[1]);
        store.setBannedIps(Collections.singleton(h.ip(HOME)));
        assertTrue(store.ipBanned(r));
        assertEquals(0, store.purge(4000L, 0L));
        assertEquals(1, store.purge(6000L, 0L));
        assertEquals(0, store.size());
    }

    @Test
    void aSharedAddressLinksNobody() {
        AddressHasher h = new AddressHasher(KEY);
        AltStore store = new AltStore(new File("unused"));
        UUID cheater = UUID.nameUUIDFromBytes("Cheater".getBytes());
        store.upsert(player("Cheater", HOME, 0.11F, h));
        store.markBanned(cheater, "Cheater", "ReachA", 1L);
        AltRecord alt = store.upsert(player("Alt", HOME, 0.31F, h));
        alt.locale = "en_us";
        assertEquals(1, store.matches(alt, true, false, 30, 5).size());
        // A proxy without IP forwarding: everybody shares one address.
        for (int i = 0; i < AltStore.MAX_IP_ACCOUNTS; i++) {
            store.upsert(player("Visitor" + i, HOME, 0.5F, h));
        }
        assertTrue(store.crowded(h.ip(HOME)));
        assertEquals(0, store.matches(alt, true, false, 30, 5).size());
    }

    /** One player who makes a new account after every ban does not turn the address into a shared one. */
    @Test
    void aPileOfBannedAccountsStillLinksTheNext(@TempDir File dir) throws Exception {
        AddressHasher h = new AddressHasher(KEY);
        File file = new File(dir, "alts.dat");
        AltStore store = new AltStore(file);
        for (int i = 0; i < 2 * AltStore.MAX_IP_ACCOUNTS; i++) {
            AltRecord next = store.upsert(player("Alt" + i, HOME, 0.11F, h));
            assertEquals(Math.min(i, 5), store.matches(next, true, false, 60, 5).size(), "account " + i);
            store.markBanned(next.id, next.name, "ReachA", 1L);
        }
        store.save();
        AltStore again = new AltStore(file);
        again.load();
        assertFalse(again.crowded(h.ip(HOME)), "after a restart too");
        // Lifted bans make it a crowd again.
        for (UUID id : again.bannedIds()) {
            assertFalse(again.crowded(h.ip(HOME)) && 2 * again.bannedCount() >= again.size());
            again.unban(id);
        }
        assertTrue(again.crowded(h.ip(HOME)));
        assertEquals(2 * AltStore.MAX_IP_ACCOUNTS, again.purge(Long.MAX_VALUE, Long.MAX_VALUE));
        assertFalse(again.crowded(h.ip(HOME)));
    }

    /** Forge without mods is the same list for everyone who has it: two strangers of one provider are no match for it. */
    @Test
    void aModListManyHaveLinksNoStrangers() {
        AddressHasher h = new AddressHasher(KEY);
        AltStore store = new AltStore(new File("unused"));
        AltRecord cheater = player("Cheater", HOME, 0.11F, h);
        AltRecord stranger = player("Stranger", NEIGHBOUR, 0F, h);
        for (AltRecord r : new AltRecord[]{cheater, stranger}) {
            r.brand = "fml,forge";
            r.modsHash = 1234;
        }
        store.upsert(cheater);
        store.markBanned(cheater.id, "Cheater", "ReachA", 1L);
        AltRecord s = store.upsert(stranger);
        assertEquals(1, store.matches(s, true, false, 60, 5).size(), "a list only these two have");
        for (int i = 0; i < 300; i++) {
            AltRecord r = player("Player" + i, new byte[]{20, (byte) i, 7, 7}, 0.5F, h);
            r.modsHash = i % 10 == 0 ? 1234 : 0;
            store.upsert(r);
        }
        assertEquals(0, store.matches(s, true, false, 60, 5).size(), "one in ten has it");
        assertEquals(1, store.matches(s, true, false, 25, 5).size(), "the rest of the traits stay");
        s.step = 0.11F;
        assertTrue(store.matches(s, true, false, 60, 5).get(0).score >= 60, "with the same mouse it counts in full");
    }
}
