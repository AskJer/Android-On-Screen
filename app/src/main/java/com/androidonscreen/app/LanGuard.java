/*
 * Android-On-Screen — LAN-only peer policy ("LanGuard").
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Pure-Java helpers (java.net only, no Android framework classes) so the policy
 * can be unit-tested on the JVM and mirrored by the native peer filter in
 * droidvnc-ng.c. The native side receives the computed CIDR table via
 * MainService#nativeVncSetPeerFilter(String[]) and enforces it fail-closed.
 *
 * Policy (M1, see Plan.md):
 *  - The VNC/HTTP server may only be reached from peers on the same LAN as the
 *    device's WiFi connection: the IPv4 subnet(s) of the bound WiFi interface.
 *  - Always additionally allowed: IPv4 loopback (127.0.0.0/8), IPv6 loopback
 *    (::1/128), IPv6 link-local (fe80::/10, inherently on-link) and IPv6
 *    unique-local (fc00::/7, the IPv6 analogue of RFC1918 private space).
 *  - Everything else is denied. Any malformed input fails CLOSED (deny).
 *
 * Inputs are plain strings + prefix lengths (matching android.net.LinkProperties
 * .LinkAddress#getAddress()/getNetworkPrefixLength()) because Android's
 * java.net.InterfaceAddress lacks the netmask accessors JDK tests would need.
 */
package com.androidonscreen.app;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class LanGuard {

    public static final String CIDR_LOOPBACK_V4 = "127.0.0.0/8";
    public static final String CIDR_LOOPBACK_V6 = "::1/128";
    public static final String CIDR_LINKLOCAL_V6 = "fe80::/10";
    public static final String CIDR_UNIQUELOCAL_V6 = "fc00::/7";

    private LanGuard() {}

    /** Fixed, always-allowed CIDR entries (order-stable for logging/tests). */
    public static List<String> fixedCidrs() {
        List<String> out = new ArrayList<>(4);
        out.add(CIDR_LOOPBACK_V4);
        out.add(CIDR_LOOPBACK_V6);
        out.add(CIDR_LINKLOCAL_V6);
        out.add(CIDR_UNIQUELOCAL_V6);
        return Collections.unmodifiableList(out);
    }

    /**
     * Compute the allowed CIDR table for an interface: the device's own
     * subnet(s) as given by parallel lists of IPv4 address strings and their
     * prefix lengths, plus the fixed loopback/link-local/ULA entries.
     *
     * Non-IPv4 addresses, bad prefixes (0-32) and malformed entries are
     * skipped fail-closed — we simply allow less.
     */
    public static List<String> allowedCidrs(List<String> addresses, List<Integer> prefixLengths) {
        List<String> out = new ArrayList<>(8);
        out.addAll(fixedCidrs());
        if (addresses == null || prefixLengths == null) return Collections.unmodifiableList(out);
        int n = Math.min(addresses.size(), prefixLengths.size());
        for (int i = 0; i < n; i++) {
            try {
                String addrStr = addresses.get(i);
                Integer prefix = prefixLengths.get(i);
                if (addrStr == null || prefix == null || prefix < 0 || prefix > 32) continue;
                InetAddress addr = InetAddress.getByName(addrStr.trim());
                if (!(addr instanceof Inet4Address)) continue; // LAN policy is IPv4-subnet based
                byte[] ab = addr.getAddress();
                if (ab.length != 4) continue;
                int bitsToMask = prefix;
                byte[] net = new byte[4];
                for (int b = 0; b < 4 && bitsToMask > 0; b++) {
                    int keep = Math.min(8, bitsToMask);
                    net[b] = (byte) (ab[b] & (0xFF << (8 - keep)));
                    bitsToMask -= keep;
                }
                String cidr = String.format(Locale.US, "%d.%d.%d.%d/%d",
                        net[0] & 0xFF, net[1] & 0xFF, net[2] & 0xFF, net[3] & 0xFF, prefix);
                if (!out.contains(cidr)) out.add(cidr);
            } catch (Exception e) {
                // fail closed: skip this address, never widen the table
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Fail-closed check: is {@code ip} covered by any of {@code cidrs}?
     * Returns false for null/empty/malformed input of either kind, and for
     * address-family mismatches.
     */
    public static boolean isAllowed(String ip, List<String> cidrs) {
        if (ip == null || ip.trim().isEmpty() || cidrs == null || cidrs.isEmpty()) return false;
        try {
            InetAddress peer = InetAddress.getByName(ip.trim());
            for (String cidr : cidrs) {
                if (cidrContains(cidr, peer)) return true;
            }
            return false;
        } catch (Exception e) {
            return false; // fail closed on anything unexpected
        }
    }

    /** True if peer is inside the given "a.b.c.d/p" or "v6/p" CIDR (same family only). */
    public static boolean cidrContains(String cidr, InetAddress peer) {
        if (cidr == null || peer == null) return false;
        try {
            String s = cidr.trim();
            int slash = s.lastIndexOf('/');
            if (slash <= 0) return false;
            String netStr = s.substring(0, slash).trim();
            int prefix = Integer.parseInt(s.substring(slash + 1).trim());
            InetAddress net = InetAddress.getByName(netStr);
            byte[] nb = net.getAddress();
            byte[] pb = peer.getAddress();
            boolean netV4 = net instanceof Inet4Address;
            boolean peerV4 = peer instanceof Inet4Address;
            if (netV4 != peerV4 || nb.length != pb.length) return false; // no cross-family matches
            int maxPrefix = nb.length * 8;
            if (prefix < 0 || prefix > maxPrefix) return false;
            int fullBytes = prefix / 8, remBits = prefix % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (nb[i] != pb[i]) return false;
            }
            if (remBits > 0) {
                int mask = 0xFF << (8 - remBits);
                if ((nb[fullBytes] & mask) != (pb[fullBytes] & mask)) return false;
            }
            return true;
        } catch (Exception e) {
            return false; // fail closed
        }
    }
}