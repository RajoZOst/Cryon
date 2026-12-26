package com.rajozost.anticheat.core.alt;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * Keyed 64-bit hashes (HMAC-SHA256) of an address and of its network (/24 for IPv4, /48 for IPv6), so accounts can be
 * linked by address without storing one: without the server's key a hash cannot be turned back into an address, not
 * even by trying all 2^32 IPv4 addresses. Of an IPv6 address only the first half counts, the network of the home (/64):
 * a computer makes up the other half itself, a new one every day. One thread only (a {@link Mac} is not thread-safe).
 */
public final class AddressHasher {

    private static final byte TAG_IP = 1;
    private static final byte TAG_NET = 2;

    private final Mac mac;

    public AddressHasher(byte[] key) {
        if (key == null || key.length < 16) {
            throw new IllegalArgumentException("key needs at least 16 bytes");
        }
        try {
            mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The address's hash (never 0), or 0 for null or an address of the wrong length. */
    public long ip(byte[] address) {
        return valid(address) ? hash(TAG_IP, address, address.length == 4 ? 4 : 8) : 0L;
    }

    /** The hash of the address's network: its first 3 (IPv4) or 6 (IPv6) bytes; 0 like {@link #ip}. */
    public long subnet(byte[] address) {
        return valid(address) ? hash(TAG_NET, address, address.length == 4 ? 3 : 6) : 0L;
    }

    /**
     * Whether an address tells where a player is. Not that of the machine itself, a link or a private network (a proxy
     * on the same machine or LAN), nor one of a provider's own network (100.64.0.0/10) or an IPv6 site (fc00::/7),
     * which tunnels between a proxy and its server use: every player would have the same.
     */
    public static boolean tells(byte[] a) {
        if (!valid(a)) {
            return false;
        }
        int b0 = a[0] & 0xFF;
        int b1 = a[1] & 0xFF;
        if (a.length == 4) {
            return b0 != 0 && b0 != 10 && b0 != 127 && !(b0 == 100 && (b1 & 0xC0) == 64) && !(b0 == 169 && b1 == 254)
                    && !(b0 == 172 && (b1 & 0xF0) == 16) && !(b0 == 192 && b1 == 168);
        }
        if ((b0 & 0xFE) == 0xFC || b0 == 0xFE && (b1 & 0x80) != 0) {
            return false;
        }
        for (int i = 0; i < 8; i++) {
            if (a[i] != 0) {
                return true;
            }
        }
        return false; // ::, ::1 and what is left of the old embedded IPv4 addresses
    }

    private static boolean valid(byte[] a) {
        return a != null && (a.length == 4 || a.length == 16);
    }

    private long hash(byte tag, byte[] address, int length) {
        mac.update(tag);
        mac.update((byte) address.length);
        mac.update(address, 0, length);
        byte[] d = mac.doFinal();
        long h = 0L;
        for (int i = 0; i < 8; i++) {
            h = (h << 8) | (d[i] & 0xFF);
        }
        Arrays.fill(d, (byte) 0);
        return h == 0L ? 1L : h;
    }
}
