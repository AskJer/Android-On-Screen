/*
 * DroidVNC-NG main service.
 *
 * Author: Christian Beier <info@christianbeier.net>
 *
 * Copyright (C) 2020 Kitchen Armor.
 *
 * You can redistribute and/or modify this program under the terms of the
 * GNU General Public License version 2 as published by the Free Software
 * Foundation.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General
 * Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, write to the Free Software Foundation, Inc.,
 * 59 Temple Place Suite 330, Boston, MA 02111-1307, USA.
 */

package com.androidonscreen.app;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import java.util.Collections;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.annotation.AnyThread;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentSanitizer;
import androidx.preference.PreferenceManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;

import androidx.core.app.NotificationCompat;

import com.androidonscreen.app.audio.AosAudio;
import com.androidonscreen.app.server.AosEventLog;
import com.androidonscreen.app.audio.AosPhoneMute;
import com.androidonscreen.app.capture.mediaprojection.MediaProjectionRequestActivity;
import com.androidonscreen.app.capture.mediaprojection.MediaProjectionService;
import com.androidonscreen.app.input.InputRequestActivity;
import com.androidonscreen.app.server.ClientList;
import com.androidonscreen.app.server.MainServicePersistData;
import com.androidonscreen.app.server.NotificationRequestActivity;
import com.androidonscreen.app.server.WriteStorageRequestActivity;
import com.androidonscreen.app.ui.MainActivity;

import java.io.File;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public class MainService extends Service {

    private static final String TAG = "MainService";
    public static final int NOTIFICATION_ID = 11;
    public final static String ACTION_START = "com.androidonscreen.app.ACTION_START";
    public final static String ACTION_STOP = "com.androidonscreen.app.ACTION_STOP";
    public static final String ACTION_CONNECT_REVERSE = "com.androidonscreen.app.ACTION_CONNECT_REVERSE";
    public static final String ACTION_CONNECT_REPEATER = "com.androidonscreen.app.ACTION_CONNECT_REPEATER";
    public static final String EXTRA_REQUEST_ID = "com.androidonscreen.app.EXTRA_REQUEST_ID";
    public static final String EXTRA_REQUEST_SUCCESS = "com.androidonscreen.app.EXTRA_REQUEST_SUCCESS";
    public static final String EXTRA_INTERFACE = "com.androidonscreen.app.EXTRA_INTERFACE";
    public static final String EXTRA_HOST = "com.androidonscreen.app.EXTRA_HOST";
    public static final String EXTRA_PORT = "com.androidonscreen.app.EXTRA_PORT";
    public static final String EXTRA_REPEATER_ID = "com.androidonscreen.app.EXTRA_REPEATER_ID";
    public static final String EXTRA_RECONNECT_TRIES = "com.androidonscreen.app.EXTRA_RECONNECT_TRIES";
    public static final String EXTRA_ACCESS_KEY = "com.androidonscreen.app.EXTRA_ACCESS_KEY";
    public static final String EXTRA_PASSWORD = "com.androidonscreen.app.EXTRA_PASSWORD";
    public static final String EXTRA_VIEW_ONLY = "com.androidonscreen.app.EXTRA_VIEW_ONLY";
    public static final String EXTRA_SHOW_POINTERS = "com.androidonscreen.app.EXTRA_SHOW_POINTERS";
    public static final String EXTRA_SCALING = "com.androidonscreen.app.EXTRA_SCALING";
    /**
     * Only used on Android 12 and earlier.
     */
    public static final String EXTRA_FILE_TRANSFER = "com.androidonscreen.app.EXTRA_FILE_TRANSFER";
    /**
     * Only used on Android 11 and later.
     */
    public static final String EXTRA_FALLBACK_SCREEN_CAPTURE = "com.androidonscreen.app.EXTRA_FALLBACK_SCREEN_CAPTURE";
    public static final String ACTION_GET_CLIENTS = "com.androidonscreen.app.ACTION_GET_CLIENTS";
    public static final String EXTRA_RECEIVER = "com.androidonscreen.app.EXTRA_RECEIVER";
    public static final String EXTRA_CLIENTS = "com.androidonscreen.app.EXTRA_CLIENTS";
    /** M2: JSON array of recent connection events (newest first), piggy-backed on ACTION_GET_CLIENTS answers. */
    public static final String EXTRA_EVENTS = "com.androidonscreen.app.EXTRA_EVENTS";
    public static final String ACTION_DISCONNECT = "com.androidonscreen.app.ACTION_DISCONNECT";
    public static final String EXTRA_CLIENT_CONNECTION_ID = "com.androidonscreen.app.EXTRA_CLIENT_CONNECTION_ID";
    public static final String EXTRA_CLIENT_REQUEST_ID = "com.androidonscreen.app.EXTRA_CLIENT_REQUEST_ID";

    public final static String ACTION_HANDLE_MEDIA_PROJECTION_REQUEST_RESULT = "action_handle_media_projection_request_result";
    public final static String EXTRA_MEDIA_PROJECTION_REQUEST_RESULT_DATA = "result_data_media_projection_request";
    public final static String EXTRA_MEDIA_PROJECTION_REQUEST_RESULT_CODE = "result_code_media_projection_request";
    public final static String EXTRA_MEDIA_PROJECTION_REQUEST_UPGRADING_FROM_NO_OR_FALLBACK_SCREEN_CAPTURE = "upgrading_from_no_or_fallback_screen_capture";

    public final static String ACTION_HANDLE_INPUT_RESULT = "action_handle_a11y_result";
    public final static String EXTRA_INPUT_RESULT = "result_a11y";

    public final static String ACTION_HANDLE_WRITE_STORAGE_RESULT = "action_handle_write_storage_result";
    public final static String EXTRA_WRITE_STORAGE_RESULT = "result_write_storage";

    public final static String ACTION_HANDLE_NOTIFICATION_RESULT = "action_handle_notification_result";

    public final static String ACTION_HANDLE_MEDIA_PROJECTION_RESULT = "action_handle_media_projection_result";
    public final static String EXTRA_MEDIA_PROJECTION_STATE = "state_media_projection";

    private int mResultCode;
    private Intent mResultData;
    private PowerManager.WakeLock mWakeLock;
    private Notification mNotification;

    private final List<Long> mConnectedClients = new ArrayList<>() ;
    private final ReentrantReadWriteLock mConnectedClientsLock = new ReentrantReadWriteLock();

    private static class OutboundClientReconnectData {
        Intent intent;
        long client;
        int reconnectTriesLeft;
        int backoff;
        static final int BACKOFF_INIT = 2;
        static final int BACKOFF_LIMIT = 64;
    }
    /// This maps the Intent's request id to an OutboundClientReconnectData entry
    private final ConcurrentHashMap<String, OutboundClientReconnectData> mOutboundClientsToReconnect = new ConcurrentHashMap<>();
    private final Handler mOutboundClientReconnectHandler = new Handler(Looper.getMainLooper());
    private final ConnectivityManager.NetworkCallback mDefaultNetworkAvailableCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network network) {
            // fires when wifi lost and mobile data selected as well, but that won't hurt...
            Log.d(TAG, "DefaultNetworkCallback: now available: " + network);
            /*
                A new default network came up: try to reconnect disconnected outbound clients immediately
             */
            mOutboundClientsToReconnect
                    .entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().client == 0) // is disconnected
                    .forEach(entry -> {
                        // if the client is set to reconnect, it definitely has tries left on disconnect
                        // (otherwise it wouldn't be in the list), so fire up reconnect action
                        Log.d(TAG, "DefaultNetworkCallback: resetting backoff and reconnecting outbound connection w/ request id " + entry.getKey());

                        // remove other callbacks as we don't want 2 runnables for this request on the handler queue at the same time!
                        mOutboundClientReconnectHandler.removeCallbacksAndMessages(entry.getKey());
                        // reset backoff for this connection
                        entry.getValue().backoff = OutboundClientReconnectData.BACKOFF_INIT;
                        entry.getValue().reconnectTriesLeft = entry.getValue().intent.getIntExtra(EXTRA_RECONNECT_TRIES, 0);
                        // NB that onAvailable() runs on internal ConnectivityService thread, so still use mOutboundClientReconnectHandler here
                        mOutboundClientReconnectHandler.postAtTime(
                                () -> ContextCompat.startForegroundService(MainService.this, entry.getValue().intent),
                                entry.getKey(),
                                SystemClock.uptimeMillis() + entry.getValue().backoff * 1000L
                        );
                    });
        }
    };

    // A watcher for link-property changes on any network, so we can detect when the bound
    // interface's IP changes underneath us and re-bind the listening sockets to the new IPs.
    // SO_BINDTODEVICE would be nicer, but this is only supported on Kernel >= 5.7.
    private final ConnectivityManager.NetworkCallback mAnyNetworkLinkPropertiesChangedCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onLinkPropertiesChanged(@NonNull Network network, @NonNull LinkProperties lp) {
            if (!vncIsActive()) return;

            // M1: we ALWAYS bind to the active WiFi interface (LAN-only policy), so watch
            // the WiFi interface for IP changes regardless of what the settings say.
            String ifname = getWifiInterfaceName();
            if (ifname == null || ifname.isEmpty()) return;          // WiFi gone; nothing to rebind to
            if (!ifname.equals(lp.getInterfaceName())) return;       // not our bound interface

            //   null         -> this family is disabled, ignore it
            //   empty string -> family enabled but its socket is no longer listening (OS dropped it
            //                   when the interface went down)
            //   an IP string -> family enabled and actually listening
            String boundV4 = vncGetBoundIPv4();
            String boundV6 = vncGetBoundIPv6();

            boolean v4StillPresent = false, v6StillPresent = false;
            List<String> currentV4s = new ArrayList<>(), currentV6s = new ArrayList<>();
            for (LinkAddress la : lp.getLinkAddresses()) {
                InetAddress a = la.getAddress();
                String s = a.getHostAddress();
                if (a instanceof Inet4Address) {
                    currentV4s.add(s);
                    if (s != null && s.equals(boundV4)) v4StillPresent = true;
                } else if (a instanceof Inet6Address) {
                    currentV6s.add(s);
                    if (s != null && s.equals(boundV6)) v6StillPresent = true;
                }
            }

            boolean v4Stale = boundV4 != null && !v4StillPresent;
            boolean v6Stale = boundV6 != null && !v6StillPresent;
            if (!v4Stale && !v6Stale) return;                        // our bound IP(s) still there, nothing to do

            if (v4Stale) Log.i(TAG, "Interface " + ifname + " IPv4 bind '" + boundV4 + "' stale; new IPv4: " + currentV4s);
            if (v6Stale) Log.i(TAG, "Interface " + ifname + " IPv6 bind '" + boundV6 + "' stale; new IPv6: " + currentV6s);

            int port = getPort();
            if (!vncRebindInterface(ifname, port)) {
                Log.e(TAG, "Rebind to interface " + ifname + " failed");
            } else {
                Log.i(TAG, "Rebind to interface " + ifname + " on port " + port + " succeeded");
            }
        }
    };

    private boolean mIsStopping;
    // service is stopping on OUR initiative, NOT by stopService()
    private boolean mIsStoppingByUs;

    /**
     * True from the moment an ACTION_START permission chain begins until the chain
     * reaches a terminal stage (server-start attempt, ACTION_STOP, bad access key).
     * Guards against redundant ACTION_START deliveries tearing down a live chain —
     * observed on Android 10 test hardware where a double start destroyed the
     * service while the second permission chain re-ran over it.
     */
    private volatile boolean mChainInProgress;

    private Defaults mDefaults;

    private static MainService instance;

    /**
     * M5-backlog (mDNS): the device's .local hostname, learned from the NSD
     * registration callback (NsdServiceInfo.getHostName()). Android's built-in
     * mDNS responder answers queries for "<hostname>.local" on the LAN, so
     * browsers can use http://<hostname>.local:<webport>/ instead of the IP.
     * Null until the service has been registered once.
     */
    private static volatile String sMdnsHostname;

    /** M5-backlog (mDNS): the serviceInfo we constructed for registration — the
     *  framework hands the listener a copy with fields stripped, so we keep our
     *  own for the self-resolve fallback query. */
    private NsdServiceInfo mRegisteredServiceInfo;

    private final NsdManager.RegistrationListener mNSDRegistrationListener = new NsdManager.RegistrationListener() {
        @Override
        public void onRegistrationFailed(NsdServiceInfo nsdServiceInfo, int i) {
            Log.e(TAG, "NSD register failed for " + nsdServiceInfo + " with code " + i);
        }

        @Override
        public void onUnregistrationFailed(NsdServiceInfo nsdServiceInfo, int i) {
            Log.e(TAG, "NSD unregister failed for " + nsdServiceInfo + " with code " + i);
        }

        @Override
        public void onServiceRegistered(NsdServiceInfo nsdServiceInfo) {
            Log.d(TAG, "NSD register for " + nsdServiceInfo);
            // M5-backlog (mDNS): remember the .local hostname for the connect card
            String host = extractNsdHostname(nsdServiceInfo);
            sMdnsHostname = host;
            Log.i("AOS-mDNS", "service registered, mDNS hostname: " + host);
            if (host == null || host.isEmpty()) {
                // Registration callbacks often leave the hostname unset on some Android
                // versions. Fall back to resolving our own service: the SRV record's
                // target carries the mDNS responder hostname (e.g. "Android_I02KKSET").
                // tryResolveHostname() chains to tryReverseLookupHostname() (PTR of our
                // bound IP) on failure/empty results, so calling it here too fired two
                // concurrent PTR queries per start — deduped.
                tryResolveHostname();
            } else {
                Log.i("AOS-mDNS", "http://" + host + ".local resolves on the LAN");
            }
        }

        @Override
        public void onServiceUnregistered(NsdServiceInfo nsdServiceInfo) {
            Log.d(TAG, "NSD unregister for " + nsdServiceInfo);
        }
    };

    /**
     * M5-backlog (mDNS): pull the hostname out of an NsdServiceInfo. The public
     * NsdServiceInfo.getHostName() only exists from API 34 (Android 14), so we
     * reflect on it; older devices fall back to the (usually unset) hostname on
     * the resolved InetAddress and ultimately to the self-resolve path.
     */
    @Nullable
    private static String extractNsdHostname(NsdServiceInfo info) {
        String host = null;
        try {
            java.lang.reflect.Method m = info.getClass().getMethod("getHostName");
            Object r = m.invoke(info);
            if (r instanceof String) {
                host = (String) r;
            }
        } catch (Throwable ignored) {
            // API < 34 or reflection blocked — fall through
        }
        if (host == null || host.isEmpty()) {
            try {
                java.net.InetAddress addr = info.getHost();
                if (addr != null && addr.getHostAddress() != null) {
                    // getHostName() may return the IP or null; only keep real names
                    String n = addr.getHostName();
                    if (n != null && !n.equals(addr.getHostAddress())) {
                        host = n;
                    }
                }
            } catch (Exception e) {
                Log.w("AOS-mDNS", "hostname fallback threw: " + e);
            }
        }
        if (host != null) {
            while (host.endsWith(".")) {
                host = host.substring(0, host.length() - 1);
            }
            if (host.toLowerCase().endsWith(".local")) {
                host = host.substring(0, host.length() - 6);
            }
            if (host.isEmpty()) {
                host = null;
            }
        }
        return host;
    }

    /**
     * M5-backlog (mDNS): resolve our own NSD registration to learn the mDNS
     * responder hostname (SRV target). Best effort; the connect card simply
     * stays without the .local line if this fails.
     */
    private void tryResolveHostname() {
        if (mRegisteredServiceInfo == null) {
            Log.w("AOS-mDNS", "self-resolve skipped: no registered service info; trying PTR reverse lookup");
            tryReverseLookupHostname();
            return;
        }
        try {
            final NsdManager nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
            NsdServiceInfo query = new NsdServiceInfo();
            query.setServiceName(mRegisteredServiceInfo.getServiceName());
            query.setServiceType(mRegisteredServiceInfo.getServiceType());
            nsdManager.resolveService(query, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo failedInfo, int errorCode) {
                    Log.w("AOS-mDNS", "self-resolve failed with code " + errorCode);
                    tryReverseLookupHostname();
                }

                @Override
                public void onServiceResolved(NsdServiceInfo resolved) {
                    String h = extractNsdHostname(resolved);
                    Log.i("AOS-mDNS", "self-resolve SRV target hostname: " + h);
                    if (h == null || h.isEmpty()) {
                        tryReverseLookupHostname();
                        return;
                    }
                    sMdnsHostname = h;
                    if (h != null && !h.isEmpty()) {
                        Log.i("AOS-mDNS", "http://" + h + ".local resolves on the LAN");
                    }
                }
            });
        } catch (Exception e) {
            Log.w("AOS-mDNS", "self-resolve threw: " + e);
            tryReverseLookupHostname();
        }
    }

    /**
     * M5-backlog (mDNS): last-resort hostname discovery — query the LAN mDNS
     * responder (224.0.0.251:5353) directly for the PTR record of our own bound
     * IPv4 address. The platform resolver does NOT consult the multicast
     * responder for reverse lookups (verified on Android 15: it just echoes the
     * IP back), so we speak a minimal DNS query ourselves. Runs off the main
     * thread; best effort only.
     */
    private void tryReverseLookupHostname() {
        try {
            final String boundIp = vncGetBoundIPv4();
            if (boundIp == null || boundIp.isEmpty() || boundIp.equals("0.0.0.0")) {
                Log.w("AOS-mDNS", "mDNS PTR lookup skipped: no bound IPv4");
                return;
            }
            new Thread(() -> {
                try {
                    String h = queryMdnsPtr(boundIp);
                    Log.i("AOS-mDNS", "mDNS PTR lookup of " + boundIp + " -> " + h);
                    if (h != null && !h.isEmpty() && sMdnsHostname == null) {
                        sMdnsHostname = h;
                        Log.i("AOS-mDNS", "mDNS PTR hostname: " + h + " -> http://" + h + ".local resolves on the LAN");
                    }
                } catch (Exception e) {
                    Log.w("AOS-mDNS", "mDNS PTR lookup threw: " + e);
                }
            }, "aos-mdns-ptr").start();
        } catch (Exception e) {
            Log.w("AOS-mDNS", "mDNS PTR lookup setup threw: " + e);
        }
    }

    /**
     * Minimal mDNS PTR query: ask 224.0.0.251:5353 for the reverse-DNS name of
     * {@code ip} and return the first answer with the .local suffix stripped,
     * or null. Pure Java, no dependencies; ~2.5 s timeout.
     */
    @Nullable
    private static String queryMdnsPtr(String ip) {
        // reverse the octets: 192.168.0.164 -> 164.0.168.192.in-addr.arpa
        String[] oct = ip.split("\\.");
        if (oct.length != 4) return null;
        StringBuilder qname = new StringBuilder();
        for (int i = 3; i >= 0; i--) {
            qname.append(oct[i]).append('.');
        }
        qname.append("in-addr.arpa");

        // --- build the DNS query ---
        java.io.ByteArrayOutputStream q = new java.io.ByteArrayOutputStream();
        java.util.Random rnd = new java.util.Random();
        int id = rnd.nextInt(0xFFFF);
        writeShort(q, id);
        writeShort(q, 0x0100);          // standard query, recursion desired
        writeShort(q, 1);               // QDCOUNT
        writeShort(q, 0);
        writeShort(q, 0);
        writeShort(q, 0);               // ARCOUNT
        for (String label : qname.toString().split("\\.")) {
            q.write(label.length());
            for (byte b : label.getBytes(java.nio.charset.StandardCharsets.US_ASCII)) q.write(b);
        }
        q.write(0);                     // root label
        writeShort(q, 12);              // TYPE PTR
        writeShort(q, 1);               // CLASS IN

        byte[] queryBytes = q.toByteArray();

        java.net.MulticastSocket sock = null;
        try {
            sock = new java.net.MulticastSocket();
            // RFC 6762: many mDNS responders (including Android's) only answer queries
            // sourced from UDP port 5353. The platform mDNS daemon also holds 5353, so
            // SO_REUSEADDR must be set BEFORE binding. Verified by host-side probe:
            // queries from ephemeral ports get no reply at all on Android.
            sock.setReuseAddress(true);
            try {
                sock.bind(new java.net.InetSocketAddress("/0.0.0.0", 5353));
                Log.i("AOS-mDNS", "mDNS PTR socket bound to port 5353");
            } catch (Exception bindErr) {
                Log.w("AOS-mDNS", "mDNS PTR socket bind(5353) failed, using ephemeral port: " + bindErr);
            }
            sock.setSoTimeout(3000);
            sock.setTimeToLive(2);
            // join the mDNS multicast group on the interface that owns the bound IP
            sock.joinGroup(new java.net.InetSocketAddress(java.net.InetAddress.getByName("224.0.0.251"), 5353),
                    java.net.NetworkInterface.getByInetAddress(java.net.InetAddress.getByName(ip)));
            sock.send(new java.net.DatagramPacket(queryBytes, queryBytes.length,
                    java.net.InetAddress.getByName("224.0.0.251"), 5353));

            // Loop: Android's responder regenerates the transaction ID, and we may receive
            // unrelated traffic (avahi/noise, our own queries). Accept any PTR answer whose
            // name ends in .local, sourced from port 5353, until the socket times out.
            byte[] buf = new byte[1500];
            long deadline = System.currentTimeMillis() + 6000;
            while (System.currentTimeMillis() < deadline) {
                java.net.DatagramPacket resp = new java.net.DatagramPacket(buf, buf.length);
                try {
                    sock.receive(resp);
                } catch (java.net.SocketTimeoutException ste) {
                    Log.d("AOS-mDNS", "mDNS PTR receive timed out after " + (6000 - (deadline - System.currentTimeMillis())) + "ms");
                    return null;
                }
                if (resp.getPort() != 5353) continue;   // not an mDNS responder answer
                String name = parseMdnsPtrAnswer(resp.getData(), resp.getLength(), id);
                if (name != null) {
                    Log.i("AOS-mDNS", "mDNS PTR answer parsed: " + name);
                    return name;
                }
            }
            return null;
        } catch (Exception e) {
            Log.w("AOS-mDNS", "mDNS PTR socket: " + e);
            return null;
        } finally {
            if (sock != null) {
                try {
                    sock.leaveGroup(new java.net.InetSocketAddress(java.net.InetAddress.getByName("224.0.0.251"), 5353),
                            java.net.NetworkInterface.getByInetAddress(java.net.InetAddress.getByName(ip)));
                } catch (Exception ignore) { }
                sock.close();
            }
        }
    }

    private static void writeShort(java.io.ByteArrayOutputStream out, int v) {
        out.write((v >> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    /**
     * Parse a DNS response, returning the first PTR answer's name (.local stripped).
     * The transaction-ID check is intentionally NOT applied: Android's mDNS responder
     * regenerates the ID (verified by host-side probe), so we match on source port 5353
     * (caller) plus a PTR record ending in .local instead.
     */
    @Nullable
    private static String parseMdnsPtrAnswer(byte[] msg, int len, int ignoredId) {
        try {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(msg, 0, len);
            b.position(b.position() + 8);            // id + flags, qd, an, ns, ar
            int qdcount = ((msg[4] & 0xFF) << 8) | (msg[5] & 0xFF);
            int ancount = ((msg[6] & 0xFF) << 8) | (msg[7] & 0xFF);
            // skip question section
            for (int i = 0; i < qdcount; i++) {
                skipDnsName(b);
                b.position(b.position() + 4);        // qtype + qclass
            }
            for (int i = 0; i < ancount; i++) {
                skipDnsName(b);
                int type = (b.get() & 0xFF) << 8;
                type |= b.get() & 0xFF;
                b.position(b.position() + 6);        // class + ttl
                int rdlen = ((b.get() & 0xFF) << 8) | (b.get() & 0xFF);
                int rdStart = b.position();
                if (type == 12) {                    // PTR
                    String name = readDnsName(b);
                    if (name.toLowerCase().endsWith(".local")) {
                        name = name.substring(0, name.length() - 6);
                    }
                    if (!name.isEmpty()) return name;
                }
                b.position(rdStart + rdlen);
            }
            return null;
        } catch (Exception e) {
            Log.w("AOS-mDNS", "mDNS answer parse: " + e);
            return null;
        }
    }

    /** Advance past a (possibly compressed) DNS name. */
    private static void skipDnsName(java.nio.ByteBuffer b) {
        while (true) {
            int l = b.get() & 0xFF;
            if (l == 0) return;
            if ((l & 0xC0) != 0) {
                b.position(b.position() + 1);        // second byte of pointer
                return;
            }
            b.position(b.position() + l);
        }
    }

    /** Read a (possibly compressed) DNS name. */
    private static String readDnsName(java.nio.ByteBuffer b) {
        StringBuilder sb = new StringBuilder();
        int saved = b.position();
        boolean jumped = false;
        while (true) {
            int l = b.get() & 0xFF;
            if (l == 0) break;
            if ((l & 0xC0) != 0) {
                int ptr = ((l & 0x3F) << 8) | (b.get() & 0xFF);
                if (!jumped) saved = b.position();
                jumped = true;
                b.position(ptr);
                continue;
            }
            for (int i = 0; i < l; i++) sb.append((char) (b.get() & 0xFF));
            sb.append('.');
        }
        if (!jumped) saved = b.position();
        b.position(saved);
        if (sb.length() > 0) sb.setLength(sb.length() - 1);   // drop trailing dot
        return sb.toString();
    }

    static {
        // order is important here
        System.loadLibrary("droidvnc-ng");
    }

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private native boolean nativeVncStartServer(int width, int height, String listenInterface, int port, String desktopName, String password, String httpRootDir);
    private native boolean vncStopServer();
    private native boolean vncIsActive();
    private native String vncGetBoundIPv4();
    private native String vncGetBoundIPv6();
    private native boolean nativeVncRebindInterface(String interfaceName, int port);
    /* M1: push the LAN-only peer-filter CIDR table (see LanGuard) to the native filter.
       Must be called BEFORE nativeVncStartServer()/nativeVncRebindInterface(); until a
       valid table is set the native side denies every peer (fail-closed). */
    private native void nativeVncSetPeerFilter(String[] cidrs);

    // ================================================================================
    // M1 security core — chokepoints. NOTHING may call the native server start/rebind
    // except through these wrappers, which enforce:
    //   1. hard password gate (empty password => refuse to start),
    //   2. WiFi-only binding (the device's active WiFi interface, always),
    //   3. LAN-only peer filter (LanGuard CIDR table pushed to native, fail-closed).
    // ================================================================================
    private static final String TAG_AUTH_GATE = "AOS-AuthGate";
    private static final String TAG_LAN = "AOS-LanGuard";
    private static final String TAG_EVENT = "AOS-EventLog";

    /**
     * M2: called from the native LAN peer-filter hook (aosPeerFilterHook in droidvnc-ng.c)
     * on every DENY, so off-LAN / malformed connection attempts show up in the on-device
     * event log. Runs on a libvncserver listener thread — AosEventLog is thread-safe.
     */
    @Keep
    @SuppressWarnings("unused")
    public static void onAosPeerBlocked(String context, String peer, String reason) {
        String msg = (peer != null ? peer : "unknown") + " refused (" + context + ": " + reason + ")";
        AosEventLog.add(AosEventLog.Type.BLOCK, msg);
        Log.w(TAG_LAN, "blocked peer reported to event log: " + msg);
    }

    /** @return the active WiFi network, or null if none is up. */
    private Network getWifiNetwork() {
        ConnectivityManager cm = (ConnectivityManager) getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return n;
            }
        }
        return null;
    }

    /** @return interface name of the active WiFi network (e.g. "wlan0"), or null. */
    private String getWifiInterfaceName() {
        Network wifi = getWifiNetwork();
        if (wifi == null) return null;
        ConnectivityManager cm = (ConnectivityManager) getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm != null ? cm.getLinkProperties(wifi) : null;
        return lp != null ? lp.getInterfaceName() : null;
    }

    /**
     * LAN table most recently computed/pushed (native VNC filter AND the audio WS
     * server). null until the first successful build — consumers fail closed on it.
     */
    private volatile List<String> mLastLanCidrs;

    /**
     * Compute the LAN-only peer-filter CIDR table for the WiFi interface. The table
     * = device's WiFi IPv4 subnet(s) + fixed entries (loopback, link-local, ULA).
     * Returns null if no WiFi network/link properties are available (fail-closed).
     */
    @Nullable
    private List<String> buildLanCidrs() {
        Network wifi = getWifiNetwork();
        if (wifi == null) {
            Log.e(TAG_LAN, "buildLanCidrs: no active WiFi network, cannot build LAN table");
            return null;
        }
        ConnectivityManager cm = (ConnectivityManager) getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm != null ? cm.getLinkProperties(wifi) : null;
        if (lp == null) {
            Log.e(TAG_LAN, "buildLanCidrs: no LinkProperties for WiFi network, cannot build LAN table");
            return null;
        }
        List<String> addrs = new ArrayList<>();
        List<Integer> prefixes = new ArrayList<>();
        for (LinkAddress la : lp.getLinkAddresses()) {
            InetAddress a = la.getAddress();
            if (a instanceof Inet4Address) {
                addrs.add(a.getHostAddress());
                prefixes.add(la.getPrefixLength());
            }
        }
        List<String> cidrs = LanGuard.allowedCidrs(addrs, prefixes);
        Log.i(TAG_LAN, "buildLanCidrs: iface=" + lp.getInterfaceName() + " v4=" + addrs + " prefixes=" + prefixes + " -> table=" + cidrs);
        return cidrs;
    }

    /**
     * Compute the LAN table, remember it (for the audio WS server) and push it
     * to the native filter. Returns false if no table could be built (caller must
     * then refuse to start/rebind).
     */
    private boolean pushPeerFilter() {
        List<String> cidrs = buildLanCidrs();
        if (cidrs == null) return false;
        mLastLanCidrs = cidrs;
        nativeVncSetPeerFilter(cidrs.toArray(new String[0]));
        return true;
    }

    /** @return the active WiFi interface's first IPv4 address as a string, or null. */
    @Nullable
    private String getWifiV4Address() {
        Network wifi = getWifiNetwork();
        if (wifi == null) return null;
        ConnectivityManager cm = (ConnectivityManager) getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm != null ? cm.getLinkProperties(wifi) : null;
        if (lp == null) return null;
        for (LinkAddress la : lp.getLinkAddresses()) {
            if (la.getAddress() instanceof Inet4Address) return la.getAddress().getHostAddress();
        }
        return null;
    }

    /** M1 chokepoint: all VNC server starts go through here (see header comment). */
    private boolean vncStartServer(int width, int height, String listenInterface, int port, String desktopName, String password, String httpRootDir) {
        // Any server-start attempt means the permission chain has reached its
        // terminal stage — release the redundant-ACTION_START guard.
        mChainInProgress = false;
        // 1. hard password gate
        if (password == null || password.isEmpty()) {
            Log.e(TAG_AUTH_GATE, "REFUSING to start server: no password set. The app requires a password for LAN connections.");
            return false;
        }
        // 2. WiFi-only binding: always bind to the active WiFi interface, whatever the caller/prefs asked for
        String wifiIface = getWifiInterfaceName();
        if (wifiIface == null || wifiIface.isEmpty()) {
            Log.e(TAG_AUTH_GATE, "REFUSING to start server: no active WiFi network (LAN-only policy, WiFi-only binding).");
            return false;
        }
        if (listenInterface == null || !listenInterface.equals(wifiIface)) {
            Log.i(TAG_LAN, "start: ignoring requested interface '" + listenInterface + "', binding WiFi interface '" + wifiIface + "' (LAN-only policy)");
        }
        // 3. LAN-only peer filter table, before the listeners open
        if (!pushPeerFilter()) {
            Log.e(TAG_AUTH_GATE, "REFUSING to start server: could not build LAN peer-filter table.");
            return false;
        }
        Log.i(TAG_AUTH_GATE, "start: password set (len " + password.length() + "), WiFi iface '" + wifiIface + "', port " + port + " — starting server");
        boolean ok = nativeVncStartServer(width, height, wifiIface, port, desktopName, password, httpRootDir);
        // M5A: bring up the audio WebSocket channel (VNC port + 1) alongside the VNC server.
        // It binds to the WiFi IPv4 (never a wildcard) and enforces the same LAN table
        // (pushed above). Never fatal: audio degrades to {"supported":false} on old
        // Android / failed bind.
        if (ok) {
            try {
                AosAudio.getInstance().startIfEnabled(this, port, getWifiV4Address(), mLastLanCidrs, password);
            } catch (Exception e) {
                Log.e("AOS-Audio", "startIfEnabled threw (audio disabled, VNC unaffected): " + e, e);
            }
        }
        return ok;
    }

    /** M1 chokepoint: rebinds (subnet change) re-push the peer filter first. */
    private boolean vncRebindInterface(String interfaceName, int port) {
        if (!pushPeerFilter()) {
            Log.e(TAG_LAN, "rebind '" + interfaceName + "': refusing, could not rebuild LAN peer-filter table");
            return false;
        }
        boolean ok = nativeVncRebindInterface(interfaceName, port);
        if (ok) {
            // M5A: the audio WS server is bound to the old IPv4 — re-point it at the
            // new one with the fresh LAN table. Never fatal: audio stays down on failure.
            try {
                AosAudio.getInstance().onInterfaceRebind(getWifiV4Address(), mLastLanCidrs);
            } catch (Exception e) {
                Log.e("AOS-Audio", "audio rebind threw (VNC unaffected): " + e, e);
            }
        }
        return ok;
    }
    private native long vncConnectReverse(String host, int port);
    private native long vncConnectRepeater(String host, int port, String repeaterIdentifier);
    public static native boolean vncNewFramebuffer(int width, int height);
    public static native boolean vncUpdateFramebuffer(ByteBuffer buf, int rowStride);
    public static native int vncGetFramebufferWidth();
    public static native int vncGetFramebufferHeight();
    public static native void vncSendCutText(String text);
    private native String vncGetRemoteHost(long client);
    private native int vncGetDestinationPort(long client);
    private native String vncGetRepeaterId(long client);
    private native boolean vncDisconnect(long client);

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        Log.d(TAG, "onCreate");

        // M5B crash-safety: if a previous session was killed while the phone
        // was silenced for a remote browser, restore the saved media volume now.
        AosPhoneMute.recover(this);

        instance = this;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            /*
                Create notification channel
             */
            NotificationChannel serviceChannel = new NotificationChannel(
                    getPackageName(),
                    "Foreground Service Channel",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(serviceChannel);

            /*
                startForeground() w/ notification
             */
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, getNotification(null, null, R.drawable.ic_notification_normal, true, null), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIFICATION_ID, getNotification(null, null, R.drawable.ic_notification_normal, true, null));
            }
        }

        /*
            Get a wake lock
         */
        //noinspection deprecation
        mWakeLock = ((PowerManager) instance.getSystemService(Context.POWER_SERVICE)).newWakeLock((PowerManager.SCREEN_DIM_WAKE_LOCK| PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE), TAG + ":clientsConnected");

        /*
            Register a listener for default network-up events
         */
        ((ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE)).registerDefaultNetworkCallback(mDefaultNetworkAvailableCallback);

        /*
            Register a watcher for link-property changes on any network, so we can detect when the
            bound interface's IP changes underneath us.
         */
        ((ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE)).registerNetworkCallback(new NetworkRequest.Builder().build(), mAnyNetworkLinkPropertiesChangedCallback);

        /*
            Load defaults
         */
        mDefaults = new Defaults(this);

        /*
            Copy embedded HTML VNC client to directory accessible by embedded HTTP server.
         */
        Utils.runOnIoThread(() -> {
            String clientPath = getFilesDir().getAbsolutePath() + File.separator + "novnc";
            String clientPathTmp = getFilesDir().getAbsolutePath() + File.separator + "novnc_new";
            // use a temporary output path...
            Utils.deleteRecursively(clientPathTmp);
            Utils.copyAssetsToDir(this, "novnc", clientPathTmp);
            // ...and final rename to minimise the time window the final dir has incomplete data
            Utils.deleteRecursively(clientPath);
            Utils.rename(clientPathTmp, clientPath);
        });
    }



    @Override
    public void onDestroy() {
        Log.d(TAG, "onDestroy");

        mIsStopping = true;
        mChainInProgress = false;

        if(!mIsStoppingByUs && vncIsActive()) {
            // stopService() from OS or other component
            Log.d(TAG, "onDestroy: sending ACTION_STOP");
            sendBroadcastToOthersAndUs(new Intent(ACTION_STOP));
        }

        try {
            ((NsdManager) getSystemService(Context.NSD_SERVICE)).unregisterService(mNSDRegistrationListener);
        } catch (Exception ignored) {
            // was not registered
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // API levels < 26 don't have the mandatory foreground notification and need manual notification dismissal
            getSystemService(NotificationManager.class).cancelAll();
        }

        // unregister network change listener
        try {
            ((ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(mDefaultNetworkAvailableCallback);
        } catch (Exception ignored) {
            // was not registered
        }

        // unregister bound-interface address watcher
        try {
            ((ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(mAnyNetworkLinkPropertiesChangedCallback);
        } catch (Exception ignored) {
            // was not registered
        }

        // remove all pending client reconnects
        mOutboundClientReconnectHandler.removeCallbacksAndMessages(null);

        try {
            AosAudio.getInstance().stop();
        } catch (Exception e) {
            Log.e("AOS-Audio", "onDestroy: audio stop threw: " + e);
        }
        stopScreenCapture();
        vncStopServer();
        instance = null;
    }



    @Override
    public int onStartCommand(Intent intent, int flags, int startId)
    {
        /*
            Background-restricted apps get no foreground service status, but every start delivery here
            (re-)arms the "must call startForeground()" obligation, which crashes the app on stop
            or after ~30s. So: refuse to run, answer the caller, stop cleanly.
         */
        if (Build.VERSION.SDK_INT >= 28
                && ((ActivityManager) getSystemService(Context.ACTIVITY_SERVICE)).isBackgroundRestricted()) {
            Log.e(TAG, "onStartCommand: app is battery-restricted, bailing out");
            // Discharges the obligation armed by the delivering startForegroundService() call,
            // even though the promotion is refused; without this, the stop below would crash.
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, getNotification(null, null, R.drawable.ic_notification_warn, true, null), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIFICATION_ID, getNotification(null, null, R.drawable.ic_notification_warn, true, null));
            }
            if (intent != null) {
                Intent answer = new Intent(intent.getAction());
                answer.putExtra(EXTRA_REQUEST_ID, intent.getStringExtra(EXTRA_REQUEST_ID));
                answer.putExtra(EXTRA_REQUEST_SUCCESS, false);
                sendBroadcastToOthersAndUs(answer);
            }
            // stopSelf() so that onDestroy() sends the ACTION_STOP broadcast, letting the UI and
            // other components know the server went down when it was up before
            stopSelf();
            return START_NOT_STICKY;
        }

        if (intent == null) {
            Intent startIntent = MainServicePersistData.loadStartIntent(this);
            if(startIntent != null) {
                Log.d(TAG, "onStartCommand: restart after crash, restoring from persisted values");
                // Unattended start needs InputService on Android 11 and newer, both for the activity starts from MainService
                // (could be reworked) but most importantly for fallback screen capture
                if (Build.VERSION.SDK_INT >= 30) {
                    MainService.addFallbackScreenCaptureIfNotAppOp(this, startIntent);

                    // Wait for InputService to come up
                    InputService.runWhenConnected(() -> {
                        Log.i(TAG, "onStartCommand: restart after crash, on Android 11+ and InputService set up, restarting MainService");
                        startForegroundService(startIntent);
                    });
                } else {
                    // Start immediately. On API level 29, this re-shows the MediaProjection dialog :-/
                    // API level <= 28 has the checkbox on the dialog to make it not reappear.
                    ContextCompat.startForegroundService(MainService.this, startIntent);
                }
            } else {
                Log.e(TAG, "onStartCommand: restart after crash but no persisted values, bailing out");
            }
            return START_NOT_STICKY;
        }

        String accessKey = intent.getStringExtra(EXTRA_ACCESS_KEY);
        if (accessKey == null
                || accessKey.isEmpty()
                || !accessKey.equals(PreferenceManager.getDefaultSharedPreferences(this).getString(Constants.PREFS_KEY_SETTINGS_ACCESS_KEY, mDefaults.getAccessKey()))) {
            Log.e(TAG, "Access key missing or incorrect");
            mChainInProgress = false;
            if(!vncIsActive()) {
                stopSelfByUs();
                return START_NOT_STICKY;
            } else {
                return START_STICKY;
            }
        }

        if(ACTION_HANDLE_MEDIA_PROJECTION_RESULT.equals(intent.getAction()) && MainServicePersistData.loadStartIntent(this) != null) {
            Log.d(TAG, "onStartCommand: handle media projection result");
            // Step 5 (optional, possibly repeating in one lifecycle): coming here when MediaProjection is started or stopped
            if (!intent.getBooleanExtra(EXTRA_MEDIA_PROJECTION_STATE, false)) {
                // MediaProjection off.
                // Coming here when a previously running MediaProjection was stopped by the user or system,
                // in this case we need to unset the original request's result code and result data
                // so that a restart of screen capture goes into fallback mode.
                mResultCode = 0;
                mResultData = null;
                stopScreenCapture();
                startScreenCapture();
                updateNotification(false); // user should notice
            } else {
                // MediaProjection on.
                updateNotification(true);
            }
            // if we got here, we want to restart if we were killed
            return START_STICKY;
        }

        if(ACTION_HANDLE_MEDIA_PROJECTION_REQUEST_RESULT.equals(intent.getAction()) && MainServicePersistData.loadStartIntent(this) != null) {
            Log.d(TAG, "onStartCommand: handle media projection request result");
            // Step 4 (optional): coming back from MediaProjection permission check, now starting capturing machinery
            mResultCode = intent.getIntExtra(EXTRA_MEDIA_PROJECTION_REQUEST_RESULT_CODE, 0);
            mResultData = intent.getParcelableExtra(EXTRA_MEDIA_PROJECTION_REQUEST_RESULT_DATA);

            if (intent.getBooleanExtra(EXTRA_MEDIA_PROJECTION_REQUEST_UPGRADING_FROM_NO_OR_FALLBACK_SCREEN_CAPTURE, false)) {
                // just restart screen capture
                stopScreenCapture();
                startScreenCapture();
            } else {
                DisplayMetrics displayMetrics = Utils.getDisplayMetrics(this, Display.DEFAULT_DISPLAY);
                Intent startIntent = Objects.requireNonNull(MainServicePersistData.loadStartIntent(this));
                String listenInterface = startIntent.getStringExtra(EXTRA_INTERFACE) != null ? startIntent.getStringExtra(EXTRA_INTERFACE) : PreferenceManager.getDefaultSharedPreferences(this).getString(Constants.PREFS_KEY_SETTINGS_INTERFACE, mDefaults.getInterfaceName());
                int port = startIntent.getIntExtra(EXTRA_PORT, PreferenceManager.getDefaultSharedPreferences(this).getInt(Constants.PREFS_KEY_SETTINGS_PORT, mDefaults.getPort()));
                String password = startIntent.getStringExtra(EXTRA_PASSWORD) != null ? startIntent.getStringExtra(EXTRA_PASSWORD) : PreferenceManager.getDefaultSharedPreferences(this).getString(Constants.PREFS_KEY_SETTINGS_PASSWORD, mDefaults.getPassword());
                // get device name
                String name = Utils.getDeviceName(this);

                boolean status = vncStartServer(displayMetrics.widthPixels,
                        displayMetrics.heightPixels,
                        listenInterface,
                        port,
                        name,
                        password,
                        getFilesDir().getAbsolutePath() + File.separator + "novnc");
                Intent answer = new Intent(ACTION_START);
                answer.putExtra(EXTRA_REQUEST_ID, startIntent.getStringExtra(EXTRA_REQUEST_ID));
                answer.putExtra(EXTRA_REQUEST_SUCCESS, status);
                sendBroadcastToOthersAndUs(answer);

                if (status) {
                    MainServicePersistData.saveLastActiveState(this, true);
                    startScreenCapture();
                    registerNSD(name, port);
                    updateNotification(true);
                    // if we got here, we want to restart if we were killed
                    return START_STICKY;
                } else {
                    MainServicePersistData.clear(this);
                    stopSelfByUs();
                    return START_NOT_STICKY;
                }
            }
        }

        if((ACTION_HANDLE_WRITE_STORAGE_RESULT.equals(intent.getAction()) || ACTION_HANDLE_NOTIFICATION_RESULT.equals(intent.getAction()))
                && MainServicePersistData.loadStartIntent(this) != null) {
            if(ACTION_HANDLE_WRITE_STORAGE_RESULT.equals(intent.getAction())) {
                Log.d(TAG, "onStartCommand: handle write storage result");
                // Step 3 on Android < 13: coming back from write storage permission check, start capturing
                // or ask for capturing permission first (then going in step 4)
            }
            if(ACTION_HANDLE_NOTIFICATION_RESULT.equals(intent.getAction())) {
                Log.d(TAG, "onStartCommand: handle notification result");
                // Step 3 on Android >= 13: coming back from notification permission check, start capturing
                // or ask for capturing permission first (then going in step 4)
            }

            Intent startIntent = Objects.requireNonNull(MainServicePersistData.loadStartIntent(this));

            if (mResultCode != 0 && mResultData != null
                    || (Build.VERSION.SDK_INT >= 30 && startIntent.getBooleanExtra(EXTRA_FALLBACK_SCREEN_CAPTURE, false))) {
                DisplayMetrics displayMetrics = Utils.getDisplayMetrics(this, Display.DEFAULT_DISPLAY);
                String listenInterface = startIntent.getStringExtra(EXTRA_INTERFACE) != null ? startIntent.getStringExtra(EXTRA_INTERFACE) : PreferenceManager.getDefaultSharedPreferences(this).getString(Constants.PREFS_KEY_SETTINGS_INTERFACE, mDefaults.getInterfaceName());
                int port = startIntent.getIntExtra(EXTRA_PORT, PreferenceManager.getDefaultSharedPreferences(this).getInt(Constants.PREFS_KEY_SETTINGS_PORT, mDefaults.getPort()));
                String password = startIntent.getStringExtra(EXTRA_PASSWORD) != null ? startIntent.getStringExtra(EXTRA_PASSWORD) : PreferenceManager.getDefaultSharedPreferences(this).getString(Constants.PREFS_KEY_SETTINGS_PASSWORD, mDefaults.getPassword());
                String name = Utils.getDeviceName(this);
                boolean status = vncStartServer(displayMetrics.widthPixels,
                        displayMetrics.heightPixels,
                        listenInterface,
                        port,
                        name,
                        password,
                        getFilesDir().getAbsolutePath() + File.separator + "novnc");

                Intent answer = new Intent(ACTION_START);
                answer.putExtra(EXTRA_REQUEST_ID, startIntent.getStringExtra(EXTRA_REQUEST_ID));
                answer.putExtra(EXTRA_REQUEST_SUCCESS, status);
                sendBroadcastToOthersAndUs(answer);

                if(status) {
                    MainServicePersistData.saveLastActiveState(this, true);
                    startScreenCapture();
                    registerNSD(name, port);
                    updateNotification(true);
                    // if we got here, we want to restart if we were killed
                    return START_STICKY;
                } else {
                    MainServicePersistData.clear(this);
                    stopSelfByUs();
                    return START_NOT_STICKY;
                }
            } else {
                Log.i(TAG, "Requesting confirmation");
                // This initiates a prompt dialog for the user to confirm screen projection.
                Intent mediaProjectionRequestIntent = new Intent(this, MediaProjectionRequestActivity.class);
                mediaProjectionRequestIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(mediaProjectionRequestIntent);
                return START_STICKY;
            }
        }

        if(ACTION_HANDLE_INPUT_RESULT.equals(intent.getAction()) && MainServicePersistData.loadStartIntent(this) != null) {
            Log.d(TAG, "onStartCommand: handle input result");
            // Step 2: coming back from input permission check, now setup InputService and ask for write storage permission or notification permission
            InputService.isInputEnabled = intent.getBooleanExtra(EXTRA_INPUT_RESULT, false);
            if(Build.VERSION.SDK_INT < 33) {
                // if file transfer not wanted, skip request without bothering the user
                WriteStorageRequestActivity.requestIfNeededAndPostResult(this, !Objects.requireNonNull(MainServicePersistData.loadStartIntent(this)).getBooleanExtra(EXTRA_FILE_TRANSFER, PreferenceManager.getDefaultSharedPreferences(this).getBoolean(Constants.PREFS_KEY_SETTINGS_FILE_TRANSFER, mDefaults.getFileTransfer())));
            } else {
                NotificationRequestActivity.requestIfNeededAndPostResult(this);
            }
            return START_STICKY;
        }

        if(ACTION_START.equals(intent.getAction())) {
            Log.d(TAG, "onStartCommand: start");

            if (mChainInProgress) {
                Log.w(TAG, "onStartCommand: redundant ACTION_START while permission chain in progress — ignoring");
                return START_STICKY;
            }

            if(vncIsActive()) {
                Intent answer = new Intent(ACTION_START);
                answer.putExtra(EXTRA_REQUEST_ID, intent.getStringExtra(EXTRA_REQUEST_ID));
                answer.putExtra(EXTRA_REQUEST_SUCCESS, false);
                sendBroadcastToOthersAndUs(answer);
                return START_STICKY;
            }

            // Step 0: persist given arguments to be able to recover from possible crash later
            MainServicePersistData.clear(this);
            MainServicePersistData.saveStartIntent(this, intent);
            final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            SharedPreferences.Editor ed = prefs.edit();
            ed.putBoolean(Constants.PREFS_KEY_INPUT_LAST_ENABLED, !intent.getBooleanExtra(EXTRA_VIEW_ONLY, prefs.getBoolean(Constants.PREFS_KEY_SETTINGS_VIEW_ONLY, mDefaults.getViewOnly())));
            ed.putFloat(Constants.PREFS_KEY_SERVER_LAST_SCALING, intent.getFloatExtra(EXTRA_SCALING, prefs.getFloat(Constants.PREFS_KEY_SETTINGS_SCALING, mDefaults.getScaling())));
            ed.apply();
            // also set new value for InputService
            InputService.scaling = PreferenceManager.getDefaultSharedPreferences(this).getFloat(Constants.PREFS_KEY_SERVER_LAST_SCALING, new Defaults(this).getScaling());

            // Step 1: check input/start-on-boot permission
            mChainInProgress = true;
            InputRequestActivity.requestIfNeededAndPostResult(this,
                    !intent.getBooleanExtra(EXTRA_VIEW_ONLY, mDefaults.getViewOnly()),
                    Build.VERSION.SDK_INT >= 30 && PreferenceManager.getDefaultSharedPreferences(this).getBoolean(Constants.PREFS_KEY_SETTINGS_START_ON_BOOT,  new Defaults(this).getStartOnBoot()),
                    false);
            return START_STICKY;
        }

        if(ACTION_STOP.equals(intent.getAction())) {
            Log.d(TAG, "onStartCommand: stop");
            mChainInProgress = false;
            MainServicePersistData.clear(this);
            stopSelfByUs();
            Intent answer = new Intent(ACTION_STOP);
            answer.putExtra(EXTRA_REQUEST_ID, intent.getStringExtra(EXTRA_REQUEST_ID));
            answer.putExtra(EXTRA_REQUEST_SUCCESS, vncIsActive());
            sendBroadcastToOthersAndUs(answer);
            return START_NOT_STICKY;
        }

        if(ACTION_CONNECT_REVERSE.equals(intent.getAction())) {
            // M1: WAN-oriented outbound mode disabled — reverse connections leave the
            // LAN-only threat model. Refuse at the chokepoint even if the UI is bypassed.
            Log.w(TAG_AUTH_GATE, "onStartCommand: REFUSING connect reverse (WAN-oriented feature disabled by LAN-only policy)");
            return START_NOT_STICKY;
        }
        if(false) { // was: ACTION_CONNECT_REVERSE handling — disabled by M1, kept for reference
            Log.d(TAG, "onStartCommand: connect reverse, id " + intent.getStringExtra(EXTRA_REQUEST_ID));
            if(vncIsActive()) {
                // run on worker thread
                new Thread(() -> {
                    long client = 0;
                    try {
                        client = instance.vncConnectReverse(intent.getStringExtra(EXTRA_HOST), intent.getIntExtra(EXTRA_PORT, mDefaults.getPortReverse()));
                    } catch (NullPointerException ignored) {
                    }
                    Intent answer = new Intent(ACTION_CONNECT_REVERSE);
                    answer.putExtra(EXTRA_REQUEST_ID, intent.getStringExtra(EXTRA_REQUEST_ID));
                    answer.putExtra(EXTRA_REQUEST_SUCCESS, client != 0);
                    sendBroadcastToOthersAndUs(answer);
                    // check if set to reconnect and handle accordingly
                    handleClientReconnect(intent, client, "reverse");
                }).start();
                return START_STICKY;
            } else {
                stopSelfByUs();
                return START_NOT_STICKY;
            }
        }

        if(ACTION_CONNECT_REPEATER.equals(intent.getAction())) {
            // M1: WAN-oriented outbound mode disabled — repeater connections leave the
            // LAN-only threat model. Refuse at the chokepoint even if the UI is bypassed.
            Log.w(TAG_AUTH_GATE, "onStartCommand: REFUSING connect repeater (WAN-oriented feature disabled by LAN-only policy)");
            return START_NOT_STICKY;
        }
        if(false) { // was: ACTION_CONNECT_REPEATER handling — disabled by M1, kept for reference
            Log.d(TAG, "onStartCommand: connect repeater, id " + intent.getStringExtra(EXTRA_REQUEST_ID));

            if(vncIsActive()) {
                // run on worker thread
                new Thread(() -> {
                    long client = 0;
                    try {
                        client = instance.vncConnectRepeater(
                                intent.getStringExtra(EXTRA_HOST),
                                intent.getIntExtra(EXTRA_PORT, mDefaults.getPortRepeater()),
                                intent.getStringExtra(EXTRA_REPEATER_ID));
                    } catch (NullPointerException ignored) {
                    }
                    Intent answer = new Intent(ACTION_CONNECT_REPEATER);
                    answer.putExtra(EXTRA_REQUEST_ID, intent.getStringExtra(EXTRA_REQUEST_ID));
                    answer.putExtra(EXTRA_REQUEST_SUCCESS, client != 0);
                    sendBroadcastToOthersAndUs(answer);
                    // check if set to reconnect and handle accordingly
                    handleClientReconnect(intent, client, "repeater");
                }).start();
                return START_STICKY;
            } else {
                stopSelfByUs();
                return START_NOT_STICKY;
            }
        }

        if(ACTION_GET_CLIENTS.equals(intent.getAction()) && intent.getStringExtra(EXTRA_RECEIVER) != null) {
            Log.d(TAG, "onStartCommand: get clients, id " + intent.getStringExtra(EXTRA_REQUEST_ID) + " receiver " + intent.getStringExtra(EXTRA_RECEIVER));

            if(vncIsActive()) {
                ClientList clientList = ClientList.empty();

                Utils.withLock(instance.mConnectedClientsLock.readLock(), () -> mConnectedClients.forEach(client -> clientList.insertOrUpdate(new ClientList.Client(
                        client,
                        vncGetRemoteHost(client),
                        vncGetDestinationPort(client) < 0 ? null : vncGetDestinationPort(client),
                        vncGetRepeaterId(client),
                        null
                ))));

                mOutboundClientsToReconnect.forEach((key, value) -> clientList.insertOrUpdate(new ClientList.Client(
                        value.client,
                        value.intent.getStringExtra(MainService.EXTRA_HOST),
                        value.intent.getIntExtra(MainService.EXTRA_PORT, value.intent.getStringExtra(MainService.EXTRA_REPEATER_ID) != null ? mDefaults.getPortRepeater() : mDefaults.getPortReverse()),
                        value.intent.getStringExtra(MainService.EXTRA_REPEATER_ID),
                        value.intent.getStringExtra(MainService.EXTRA_REQUEST_ID)
                )));

                // Send explicit Intent
                Intent answer = new Intent(intent.getAction());
                answer.putExtra(EXTRA_CLIENTS, clientList.toJson());
                // M2: piggy-back the on-device connection event log (newest first, capped for transport)
                answer.putExtra(EXTRA_EVENTS, AosEventLog.toJsonForTransport());
                answer.setPackage(intent.getStringExtra(EXTRA_RECEIVER));
                sendBroadcast(answer);
                return START_STICKY;
            } else {
                stopSelfByUs();
                return START_NOT_STICKY;
            }
        }

        if(ACTION_DISCONNECT.equals(intent.getAction())) {
            Log.d(TAG, "onStartCommand: disconnect client, id " + intent.getStringExtra(EXTRA_REQUEST_ID));

            if(vncIsActive()) {
                long clientConnectionId = intent.getLongExtra(EXTRA_CLIENT_CONNECTION_ID, 0);
                String clientRequestId = intent.getStringExtra(EXTRA_CLIENT_REQUEST_ID);
                boolean status = false;

                // if both are given, only connection id is handled
                if (clientConnectionId != 0) {
                    // find client for connection id
                    Optional<Long> client = Utils.withLock(instance.mConnectedClientsLock.readLock(), () -> mConnectedClients.stream().filter(clientPtr -> ClientList.isConnectionIdMatchingClient(clientConnectionId, clientPtr)).findFirst());
                    if(client.isPresent()) {
                        status = vncDisconnect(client.get());
                    }
                } else if (clientRequestId != null && !clientRequestId.isEmpty()) {
                    // we get the full entry in order to get the exact key reference (needed for cancellation at the Handler, as this does a "==" comparison, not .equals())
                    Optional<Map.Entry<String, OutboundClientReconnectData>> entry = mOutboundClientsToReconnect.entrySet().stream().filter(someEntry -> someEntry.getKey().equals(clientRequestId)).findFirst();
                    if (entry.isPresent()) {
                        // found!
                        status = true;
                        // first, remove from reconnect list
                        mOutboundClientsToReconnect.remove(clientRequestId);
                        // then, remove reconnect Runnable from Handler
                        mOutboundClientReconnectHandler.removeCallbacksAndMessages(entry.get().getKey());
                        // finally, disconnect if connected
                        vncDisconnect(entry.get().getValue().client);
                    }
                } else {
                    Log.e(TAG, "onStartCommand: disconnect client, id " + intent.getStringExtra(EXTRA_REQUEST_ID) + ": missing extras");
                }

                Intent answer = new Intent(ACTION_DISCONNECT);
                answer.putExtra(EXTRA_REQUEST_ID, intent.getStringExtra(EXTRA_REQUEST_ID));
                answer.putExtra(EXTRA_REQUEST_SUCCESS, status);
                sendBroadcastToOthersAndUs(answer);
            } else {
                stopSelfByUs();
                return START_NOT_STICKY;
            }
        }

        // no known action was given, stop the _service_ again if the _server_ is not active
        if(!vncIsActive()) {
            stopSelfByUs();
        }

        return START_NOT_STICKY;
    }

    @SuppressLint("WakelockTimeout")
    @SuppressWarnings("unused")
    @WorkerThread
    @Keep
    static void onClientConnected(long client) {
        Log.d(TAG, "onClientConnected: client " + client);

        // M2: record who connected (remote host when the native side can tell us)
        try {
            String host = instance != null ? instance.vncGetRemoteHost(client) : null;
            AosEventLog.add(AosEventLog.Type.CONNECT, host != null ? host : "client " + client);
            Log.d(TAG_EVENT, "event: CONNECT " + host);
        } catch (Throwable t) {
            Log.e(TAG_EVENT, "onClientConnected: event log failed: " + t);
        }

        try {
            instance.mWakeLock.acquire();
            Utils.withLock(instance.mConnectedClientsLock.writeLock(), () -> instance.mConnectedClients.add(client));
            instance.updateNotification(false);
            // showing pointers depends on view-only being false
            Intent startIntent = Objects.requireNonNull(MainServicePersistData.loadStartIntent(instance));
            boolean showPointer = !startIntent.getBooleanExtra(EXTRA_VIEW_ONLY, PreferenceManager.getDefaultSharedPreferences(instance).getBoolean(Constants.PREFS_KEY_SETTINGS_VIEW_ONLY, new Defaults(instance).getViewOnly()))
                    && startIntent.getBooleanExtra(EXTRA_SHOW_POINTERS, PreferenceManager.getDefaultSharedPreferences(instance).getBoolean(Constants.PREFS_KEY_SETTINGS_SHOW_POINTERS, new Defaults(instance).getShowPointers()));
            InputService.addClient(client, showPointer);
            if(!MediaProjectionService.isMediaProjectionEnabled() && InputService.isTakingScreenShots()) {
                Log.d(TAG, "onClientConnected: in fallback screen capture mode, asking for upgrade");
                Intent mediaProjectionRequestIntent = new Intent(instance, MediaProjectionRequestActivity.class);
                mediaProjectionRequestIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mediaProjectionRequestIntent.putExtra(MediaProjectionRequestActivity.EXTRA_UPGRADING_FROM_NO_OR_FALLBACK_SCREEN_CAPTURE, true);
                instance.startActivity(mediaProjectionRequestIntent);
            }
        } catch (Exception e) {
            // instance probably null
            Log.e(TAG, "onClientConnected: error: " + e);
        }
    }

    @SuppressWarnings("unused")
    @WorkerThread
    @Keep
    static void onClientDisconnected(long client) {
        Log.d(TAG, "onClientDisconnected: client " + client);

        // M2: record the disconnect while we can still ask the native side for the host
        try {
            String host = instance != null ? instance.vncGetRemoteHost(client) : null;
            AosEventLog.add(AosEventLog.Type.DISCONNECT, host != null ? host : "client " + client);
            Log.d(TAG_EVENT, "event: DISCONNECT " + host);
        } catch (Throwable t) {
            Log.e(TAG_EVENT, "onClientDisconnected: event log failed: " + t);
        }

        try {
            InputService.removeClient(client);

            instance.mWakeLock.release();
            Utils.withLock(instance.mConnectedClientsLock.writeLock(), () -> instance.mConnectedClients.remove(client));
            if(!instance.mIsStopping) {
                // don't show notifications when clients are disconnected on orderly server shutdown
                instance.updateNotification(false);
            }

            // check if the gone client was part of a reconnect entry
            instance.mOutboundClientsToReconnect
                    .entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().client == client )
                    .forEach(entry -> {
                        // unset entry's client as it's now disconnected
                        entry.getValue().client = 0;
                        // if the connections is set to reconnect, it definitely has tries left on disconnect
                        // (otherwise it wouldn't be in the list), so fire up reconnect action
                        Log.d(TAG, "onClientDisconnected: outbound connection " + entry.getKey() + " set to reconnect, reconnecting with delay of " + entry.getValue().backoff + " seconds");
                        instance.mOutboundClientReconnectHandler.postAtTime(() -> {
                                    try {
                                        ContextCompat.startForegroundService(instance, entry.getValue().intent);
                                    } catch (NullPointerException ignored) {
                                        // onClientDisconnected() is triggered by vncStopServer() from onDestroy(),
                                        // but the actual call might happen well after instance is set to null in onDestroy()
                                    }
                                },
                                entry.getKey(),
                                SystemClock.uptimeMillis() + entry.getValue().backoff * 1000L);
                    });
        } catch (Exception e) {
            // instance probably null
            Log.e(TAG, "onClientDisconnected: error: " + e);
        }
    }

    private void handleClientReconnect(Intent reconnectIntent, long client, String logTag) {

        final Intent intent = new IntentSanitizer.Builder()
                .allowComponent(new ComponentName(this, getClass()))
                .allowAction(ACTION_CONNECT_REPEATER)
                .allowAction(ACTION_CONNECT_REVERSE)
                .allowExtra(EXTRA_REQUEST_ID, String.class)
                .allowExtra(EXTRA_RECONNECT_TRIES, Integer.class)
                .allowExtra(EXTRA_ACCESS_KEY, String.class)
                .allowExtra(EXTRA_HOST, String.class)
                .allowExtra(EXTRA_PORT, Integer.class)
                .allowExtra(EXTRA_REPEATER_ID, String.class)
                .build()
                .sanitizeByFiltering(reconnectIntent);

        String requestId = intent.getStringExtra(EXTRA_REQUEST_ID);
        if (intent.getIntExtra(EXTRA_RECONNECT_TRIES, 0) > 0 && requestId != null) {
            if(client != 0) {
                Log.d(TAG, "handleClientReconnect: "
                        + logTag
                        + ": request id "
                        + intent.getStringExtra(EXTRA_REQUEST_ID)
                        + " successfully (re)connected");
                // connection successful, save Intent and client for later and set backoff and tries-left to init values
                OutboundClientReconnectData data = new OutboundClientReconnectData();
                data.intent = intent;
                data.client = client;
                data.backoff = OutboundClientReconnectData.BACKOFF_INIT;
                data.reconnectTriesLeft = intent.getIntExtra(EXTRA_RECONNECT_TRIES, 0);
                mOutboundClientsToReconnect.put(requestId, data);
            } else {
                // connection fail, check if entry in reconnect list
                OutboundClientReconnectData reconnectData = mOutboundClientsToReconnect.get(requestId);
                // also, get exact key reference (needed for cancellation at the Handler, as this does a "==" comparison, not .equals())
                String key = mOutboundClientsToReconnect
                        .entrySet()
                        .stream()
                        .filter(entry -> Objects.equals(entry.getValue(), reconnectData))
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElse(null);

                if(reconnectData != null && key != null) {
                    // if we come here, there was already 1 reconnect from the client disconnect handler.
                    // thus unset client, decrease reconnect tries, increase backoff
                    reconnectData.client = 0;
                    reconnectData.reconnectTriesLeft--;
                    reconnectData.backoff = Math.min(reconnectData.backoff * 2, OutboundClientReconnectData.BACKOFF_LIMIT);
                    // then check if reconnect tries left
                    if (reconnectData.reconnectTriesLeft > 0) {
                        // yes, fire up another reconnect action
                        Log.d(TAG, "handleClientReconnect: "
                                + logTag
                                + ": request id "
                                + intent.getStringExtra(EXTRA_REQUEST_ID)
                                + " reconnect failed, has "
                                + reconnectData.reconnectTriesLeft
                                + " reconnect tries left, reconnecting with delay of "
                                + reconnectData.backoff
                                + " seconds");
                        mOutboundClientReconnectHandler.postAtTime(() -> ContextCompat.startForegroundService(MainService.this, intent),
                                key, // important to use exact key reference here, see above!
                                SystemClock.uptimeMillis() + reconnectData.backoff * 1000L);
                    } else {
                        // no, delete entry
                        Log.d(TAG, "handleClientReconnect: "
                                + logTag
                                + ": request id "
                                + intent.getStringExtra(EXTRA_REQUEST_ID)
                                + "reconnect failed, exceeded reconnect tries, removing from reconnect list");
                        mOutboundClientsToReconnect.remove(requestId);
                    }
                }
            }
        }
    }

    private void startScreenCapture() {
        if (mResultCode != 0 && mResultData != null) {
            Log.d(TAG, "startScreenCapture: using MediaProjection backend");
            Intent intent = new Intent(this, MediaProjectionService.class);
            intent.putExtra(MainService.EXTRA_MEDIA_PROJECTION_REQUEST_RESULT_CODE, mResultCode);
            intent.putExtra(MainService.EXTRA_MEDIA_PROJECTION_REQUEST_RESULT_DATA, mResultData);

            ContextCompat.startForegroundService(MainService.this, intent);
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Log.d(TAG, "startScreenCapture: trying takeScreenShot backend");
                InputService.takeScreenShots(true, Display.DEFAULT_DISPLAY);
            } else {
                Log.w(TAG, "startScreenCapture: no backend available");
            }
        }
    }

    private void stopScreenCapture() {
        // stop all backends unconditionally
        stopService(new Intent(this, MediaProjectionService.class));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            InputService.takeScreenShots(false, Display.DEFAULT_DISPLAY);
        }
    }

    /**
     * Wrapper around stopSelf() that indicates that the stop was on our initiative.
     */
    private void stopSelfByUs() {
        mIsStoppingByUs = true;
        stopSelf();
    }

    private void sendBroadcastToOthersAndUs(Intent intent) {
        // Send implicit Intent to others (and us on API level < 34).
        sendBroadcast(intent);
        // Send explicit Intent to us, i.e. MainActivity which has a not-exported broadcast receiver
        // and needs an explicit Intent from Android 14 on as per https://developer.android.com/about/versions/14/behavior-changes-14#runtime-receivers-exported
        // This will not be delivered to others as per https://developer.android.com/develop/background-work/background-tasks/broadcasts#security-and-best-practices
        if(Build.VERSION.SDK_INT >= 34) {
            intent.setPackage(getPackageName());
            sendBroadcast(intent);
        }
    }

    /**
     * M5-backlog (mDNS): the device's .local hostname (no ".local" suffix), or null
     * if it is not known yet (NSD registration not completed) or unusable.
     */
    @Nullable
    public static String getMdnsHostname() {
        String h = sMdnsHostname;
        // underscores are rare but real in Android mDNS hostnames (e.g. "Android_I02KKSET")
        if (h == null || h.isEmpty() || !h.matches("[A-Za-z0-9_-]+")) {
            return null;
        }
        return h;
    }

    public static boolean isServerActive() {
        try {
            return instance.vncIsActive();
        } catch (Exception ignored) {
            return false;
        }
    }

    public static int getClientCount() {
        try {
            return Utils.withLock(instance.mConnectedClientsLock.readLock(), () -> instance.mConnectedClients.size());
        } catch (Exception ignored) {
            return 0;
        }
    }

    /**
     * Get IPv4 addresses the server is reachable under.
     * @return A list of strings, each containing one IPv4 address.
     */
    public static ArrayList<String> getIPv4s() {
        String boundIPv4;
        try {
            boundIPv4 = instance.vncGetBoundIPv4();
        } catch (NullPointerException ignored) {
            boundIPv4 = null;
        }

        if (boundIPv4 == null) {
            // Server not started or IPv4 disabled
            return new ArrayList<>();
        } else if (boundIPv4.equals("0.0.0.0")) {
            // Bound to all interfaces - enumerate all system IPv4s
            Set<String> hosts = new LinkedHashSet<>();

            // if running on Chrome OS, this prop is set and contains the device's IPv4 address,
            // see https://chromeos.dev/en/games/optimizing-games-networking
            String prop = Utils.getProp("arc.net.ipv4.host_address");
            if(!prop.isEmpty()) {
                hosts.add(prop);
            }

            // not running on Chrome OS
            try {
                // thanks go to https://stackoverflow.com/a/20103869/361413
                Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
                NetworkInterface ni;
                while (nis.hasMoreElements()) {
                    ni = nis.nextElement();
                    if (ni.isUp()) {
                        for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                            //filter for ipv4
                            if (ia.getAddress().getAddress().length == 4) {
                                //4 for ipv4, 16 for ipv6
                                hosts.add(ia.getAddress().toString().replaceAll("/", ""));
                            }
                        }
                    }
                }
            } catch (SocketException e) {
                //unused
            }

            return new ArrayList<>(hosts);
        } else {
            // Bound to specific IPv4 address
            return new ArrayList<>(Collections.singletonList(boundIPv4));
        }
    }

    public static int getPort() {
        try {
            return Objects.requireNonNull(MainServicePersistData.loadStartIntent(instance)).getIntExtra(EXTRA_PORT, PreferenceManager.getDefaultSharedPreferences(instance).getInt(Constants.PREFS_KEY_SETTINGS_PORT, instance.mDefaults.getPort()));
        } catch (Exception e) {
            return -2;
        }
    }

    private void registerNSD(String name, int port) {
        // unregister old one
        try {
            ((NsdManager) getSystemService(Context.NSD_SERVICE)).unregisterService(mNSDRegistrationListener);
        } catch (Exception ignored) {
            // was not registered
        }

        if(port < 0) {
            // no service offered
            return;
        }

        if(name == null || name.isEmpty()) {
            name = "Android";
        }

        // register new one
        NsdServiceInfo serviceInfo = new NsdServiceInfo();
        serviceInfo.setServiceName(name);
        serviceInfo.setServiceType("_rfb._tcp.");
        serviceInfo.setPort(port);

        mRegisteredServiceInfo = serviceInfo;
        ((NsdManager)getSystemService(Context.NSD_SERVICE)).registerService(
                serviceInfo,
                NsdManager.PROTOCOL_DNS_SD,
                mNSDRegistrationListener
        );
    }

    private Notification getNotification(String title, String text, int iconResource, boolean isSilent, NotificationCompat.Action action){
        Intent notificationIntent = new Intent(this, MainActivity.class);

        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0,
                notificationIntent, PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, getPackageName())
                .setSmallIcon(iconResource)
                .setContentTitle(title)
                .setContentText(text)
                .setSilent(isSilent)
                .setOngoing(true)
                .addAction(action)
                .setContentIntent(pendingIntent);
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }

        mNotification = builder.build();
        return mNotification;
    }

    @AnyThread // as per https://stackoverflow.com/a/15803726/361413
    private void updateNotification(boolean isSilent) {
        // defaults
        int iconResource = R.drawable.ic_notification_normal;
        NotificationCompat.Action action = null;
        String title = null;

        // fallback screen capture mode, change defaults
        if (!MediaProjectionService.isMediaProjectionEnabled() && InputService.isTakingScreenShots()) {
            iconResource = R.drawable.ic_notification_warn;

            Intent mediaProjectionRequestIntent = new Intent(this, MediaProjectionRequestActivity.class);
            mediaProjectionRequestIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mediaProjectionRequestIntent.putExtra(MediaProjectionRequestActivity.EXTRA_UPGRADING_FROM_NO_OR_FALLBACK_SCREEN_CAPTURE, true);
            mediaProjectionRequestIntent.putExtra(MediaProjectionRequestActivity.EXTRA_OMIT_FALLBACK_SCREEN_CAPTURE_DIALOG, true);
            PendingIntent mediaProjectionRequestPendingIntent = PendingIntent.getActivity(this, 0, mediaProjectionRequestIntent, PendingIntent.FLAG_IMMUTABLE);
            action = new NotificationCompat.Action.Builder(android.R.drawable.arrow_up_float, getString(R.string.main_service_notification_action_fallback_screen_capture), mediaProjectionRequestPendingIntent).build();

            title = getString(R.string.main_service_notification_title_fallback_screen_capture);
        }

        // no screen capture, change defaults
        if (!MediaProjectionService.isMediaProjectionEnabled() && !InputService.isTakingScreenShots()) {
            iconResource = R.drawable.ic_notification_warn;

            Intent mediaProjectionRequestIntent = new Intent(this, MediaProjectionRequestActivity.class);
            mediaProjectionRequestIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mediaProjectionRequestIntent.putExtra(MediaProjectionRequestActivity.EXTRA_UPGRADING_FROM_NO_OR_FALLBACK_SCREEN_CAPTURE, true);
            mediaProjectionRequestIntent.putExtra(MediaProjectionRequestActivity.EXTRA_OMIT_FALLBACK_SCREEN_CAPTURE_DIALOG, true);
            PendingIntent mediaProjectionRequestPendingIntent = PendingIntent.getActivity(this, 0, mediaProjectionRequestIntent, PendingIntent.FLAG_IMMUTABLE);
            action = new NotificationCompat.Action.Builder(android.R.drawable.ic_menu_camera, getString(R.string.main_service_notification_action_no_screen_capture), mediaProjectionRequestPendingIntent).build();

            title = getString(R.string.main_service_notification_title_no_screen_capture);
        }

        // notification text
        int port = PreferenceManager.getDefaultSharedPreferences(this).getInt(Constants.PREFS_KEY_SETTINGS_PORT, mDefaults.getPort());
        Intent startIntent = MainServicePersistData.loadStartIntent(this);
        if (startIntent != null) {
            port = startIntent.getIntExtra(EXTRA_PORT, port);
        }
        int clientCount = Utils.withLock(instance.mConnectedClientsLock.readLock(), () -> instance.mConnectedClients.size());
        String text = getResources().getQuantityString(
                port < 0 ? R.plurals.main_service_notification_text_not_listening : R.plurals.main_service_notification_text_listening,
                clientCount,
                clientCount);

        // notify!
        ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID, getNotification(title, text, iconResource, isSilent, action));
    }

    public static Notification getCurrentNotification() {
        try {
            return instance.mNotification;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Helper that adds {@link #EXTRA_FALLBACK_SCREEN_CAPTURE} to the given intent if
     * PROJECT_MEDIA app op is not set.
     * @param context The callers context
     * @param intent The intent to add to
     */
    public static void addFallbackScreenCaptureIfNotAppOp(Context context, Intent intent) {
        boolean useFallback = true;
        try {
            // check whether user set PROJECT_MEDIA app op to allow in order to get around the
            // MediaProjection permission dialog
            AppOpsManager appOpsManager = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            int mediaProjectionAppOpsMode = appOpsManager.checkOpNoThrow(
                    "android:project_media",
                    android.os.Process.myUid(),
                    context.getPackageName()
            );
            // if allowed, don't use fallback
            Log.i(TAG, "addFallbackScreenCaptureIfNotAppOp: PROJECT_MEDIA app op is " + mediaProjectionAppOpsMode);
            useFallback = mediaProjectionAppOpsMode != AppOpsManager.MODE_ALLOWED;
        } catch (IllegalArgumentException ignored) {
            // can happen on older Android versions where the app op is not defined
        }
        intent.putExtra(MainService.EXTRA_FALLBACK_SCREEN_CAPTURE, useFallback);
    }

}
