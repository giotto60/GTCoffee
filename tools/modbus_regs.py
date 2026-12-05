"""Pair Modbus read requests with responses from att.txt and print register values.

Usage: python -I tools/modbus_regs.py capture/att.txt START END [ADDR_HEX] [--every N]
  START/END: HH:MM:SS (log time, UTC).  ADDR_HEX: only show reads starting at this register.
"""
import sys

path, start, end = sys.argv[1], sys.argv[2], sys.argv[3]
only = int(sys.argv[4], 16) if len(sys.argv) > 4 and not sys.argv[4].startswith('--') else None
every = int(sys.argv[sys.argv.index('--every') + 1]) if '--every' in sys.argv else 1

pending = None
n = 0
for line in open(path):
    parts = line.split()
    t = parts[0]
    if not (start <= t[:8] <= end) or parts[3] != '0x002A':
        continue
    data = bytes.fromhex(''.join(parts[5:]))
    if parts[1] == 'TX' and data[1] in (1, 3):
        pending = (data[1], int.from_bytes(data[2:4], 'big'), int.from_bytes(data[4:6], 'big'))
    elif parts[1] == 'RX' and pending and data[1] == pending[0]:
        fn, addr, cnt = pending
        pending = None
        if only is not None and addr != only:
            continue
        n += 1
        if n % every:
            continue
        body = data[3:3 + data[2]]
        if fn == 3:
            vals = [int.from_bytes(body[i:i + 2], 'big', signed=True) for i in range(0, len(body), 2)]
            print(t, 'R%04X' % addr, ' '.join('%5d' % v for v in vals))
        else:
            bits = ''.join(format(b, '08b')[::-1] for b in body)[:cnt]
            print(t, 'C%04X' % addr, bits)
