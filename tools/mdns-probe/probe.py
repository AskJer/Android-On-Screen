#!/usr/bin/env python3
"""
mdns-probe — send a raw mDNS PTR query for a given IP to 224.0.0.251:5353
and report what (if anything) answers.

Why: the Android app's in-app PTR query and host `dig` both timed out, but
avahi-resolve-address succeeds — we want to know whether the responder only
answers queries sourced from UDP port 5353 (as RFC 6762 suggests), which
would explain the timeouts and dictate the fix in the app.

Usage: python3 probe.py <IP> [--srcport 5353|ephemeral]
"""
import socket
import struct
import random
import sys

def build_ptr_query(ip: str, qid: int) -> bytes:
    octets = ip.split(".")
    assert len(octets) == 4
    qname = b""
    for o in reversed(octets):
        qname += bytes([len(o)]) + o.encode()
    qname += b"\x00"  # in-addr.arpa implied by our reversed query? No — see below.
    # Proper: <reversed>.in-addr.arpa
    qname = b""
    for o in reversed(octets):
        qname += bytes([len(o)]) + o.encode()
    for label in b"in-addr.arpa".split(b"."):
        qname += bytes([len(label)]) + label
    qname += b"\x00"
    return struct.pack(">HHHHHH", qid, 0x0100, 1, 0, 0, 0) + qname + struct.pack(">HH", 12, 1)

def main():
    ip = sys.argv[1]
    srcport = 0
    if "--srcport" in sys.argv:
        srcport = int(sys.argv[sys.argv.index("--srcport") + 1])
    qid = random.randint(0, 0xFFFF)
    q = build_ptr_query(ip, qid)

    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.settimeout(4)
    s.bind(("0.0.0.0", srcport))
    mreq = struct.pack("4s4s", socket.inet_aton("224.0.0.251"),
                       socket.inet_aton("192.168.0.196"))  # local interface (enp5s0)
    s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
    s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
    s.sendto(q, ("224.0.0.251", 5353))
    print(f"sent PTR query for {ip} from src port {s.getsockname()[1]}")
    try:
        while True:
            data, addr = s.recvfrom(2048)
            rid = struct.unpack(">H", data[:2])[0]
            ancount = struct.unpack(">H", data[6:8])[0]
            print(f"got {len(data)} bytes from {addr} id={'match' if rid==qid else 'OTHER'} ancount={ancount}")
            print("raw hex:", data.hex())
            if ancount > 0:
                parse_ptr(data)
        # keep listening briefly for more
    except socket.timeout:
        print("done")

def parse_ptr(data):
    """crude: find first PTR rdata name"""
    try:
        # skip header + question
        i = 12
        # question qname
        while data[i] != 0:
            i += 1 + data[i]
        i += 1 + 4
        ancount = struct.unpack(">H", data[6:8])[0]
        for _ in range(ancount):
            # name (possibly compressed)
            if data[i] & 0xC0:
                i += 2
            else:
                while data[i] != 0:
                    i += 1 + data[i]
                i += 1
            rtype, rclass, ttl, rdlen = struct.unpack(">HHIH", data[i:i+10])
            i += 10
            if rtype == 12:
                # read name
                j = i
                name = b""
                while data[j] != 0:
                    if data[j] & 0xC0:
                        j += 2
                        break
                    name += data[j+1:j+1+data[j]] + b"."
                    j += 1 + data[j]
                print("  PTR ->", name.decode())
            i += rdlen
    except Exception as e:
        print("  parse error:", e)

if __name__ == "__main__":
    main()