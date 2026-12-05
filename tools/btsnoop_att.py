"""Dump ATT (BLE GATT) traffic from an Android btsnoop_hci.log.

Usage: python -I tools/btsnoop_att.py capture/btsnoop_hci.log [--all]
Prints one line per ATT write/notify with local time, direction, handle (+UUID if discovered) and hex payload.
"""
import struct, sys, datetime

EPOCH_DELTA_US = 0x00DCDDB30F2F8000  # btsnoop timestamps are microseconds since 0000-01-01


def records(path):
    with open(path, 'rb') as f:
        hdr = f.read(16)
        assert hdr[:8] == b'btsnoop\0', 'not a btsnoop file'
        while True:
            rh = f.read(24)
            if len(rh) < 24:
                return
            orig, incl, flags, drops, ts = struct.unpack('>IIIIq', rh)
            yield flags, ts, f.read(incl)


def uuid_str(b):
    if len(b) == 2:
        return '%04X' % struct.unpack('<H', b)
    return '-'.join(x for x in (b[::-1].hex()[i:j] for i, j in ((0, 8), (8, 12), (12, 16), (16, 20), (20, 32)))).upper()


OPS = {0x12: 'WRITE_REQ', 0x52: 'WRITE_CMD', 0x1B: 'NOTIFY', 0x1D: 'INDICATE', 0x0B: 'READ_RSP', 0x0A: 'READ_REQ'}


def main():
    path = sys.argv[1]
    show_all = '--all' in sys.argv
    names = {}        # handle -> uuid
    partial = {}      # acl handle -> (bytes, expected_len, flags, ts)
    for flags, ts, pkt in records(path):
        if not pkt or pkt[0] != 0x02:  # H4 ACL only
            continue
        h, ln = struct.unpack('<HH', pkt[1:5])
        acl, pb = h & 0x0FFF, (h >> 12) & 0x3
        data = pkt[5:5 + ln]
        if pb == 0x1:  # continuation fragment
            if acl not in partial:
                continue
            buf, exp, fl, t0 = partial[acl]
            buf += data
            if len(buf) < exp:
                partial[acl] = (buf, exp, fl, t0)
                continue
            del partial[acl]
            data, flags, ts = buf, fl, t0
        else:
            l2len = struct.unpack('<H', data[:2])[0]
            if len(data) - 4 < l2len:
                partial[acl] = (data, l2len + 4, flags, ts)
                continue
        l2len, cid = struct.unpack('<HH', data[:4])
        if cid != 0x0004:
            continue
        att = data[4:4 + l2len]
        op = att[0]
        if op == 0x09:  # Read By Type Response: characteristic declarations
            n = att[1]
            for i in range(2, len(att), n):
                e = att[i:i + n]
                if len(e) in (7, 21):
                    names[struct.unpack('<H', e[3:5])[0]] = uuid_str(e[5:])
            continue
        if op not in OPS:
            if show_all:
                print('     op=%02X %s' % (op, att.hex()))
            continue
        t = datetime.datetime.fromtimestamp((ts - EPOCH_DELTA_US) / 1e6, datetime.timezone.utc)
        direction = 'RX' if flags & 1 else 'TX'
        handle = struct.unpack('<H', att[1:3])[0] if op != 0x0B else None
        payload = att[3:] if op != 0x0B else att[1:]
        label = '' if handle is None else '0x%04X %s' % (handle, names.get(handle, '')[-8:])
        print('%s %s %-9s %-16s %s' % (t.strftime('%H:%M:%S.%f')[:-3], direction, OPS[op], label, payload.hex(' ')))


if __name__ == '__main__':
    main()
