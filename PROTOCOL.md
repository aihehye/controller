# Controller wire protocol v1

The host binds IPv4 UDP on `0.0.0.0:29870` for input and control and on `0.0.0.0:29871` for discovery. Send each message in one datagram of exactly the specified size. Multi-byte integers are little-endian.

## Discovery

Every 500 ms the host sends this UTF-8 JSON to `255.255.255.255:29871`. It substitutes the Windows `COMPUTERNAME` as a JSON string.

```json
{"magic":"PAD0","name":"<COMPUTERNAME>","port":29870,"v":1}
```

Send exactly `PAD?` (four ASCII bytes) to port `29871` for an immediate unicast reply with the same beacon. Use the reply's source IP and advertised port to send input.

## Input and control

| Direction | Tag | Size | Payload |
| --- | --- | --- | --- |
| Phone → host | `P1` | 16 bytes | Full state, laid out below |
| Phone → host | `PG` | 10 bytes | Offset 2 contains the phone's monotonic timestamp in nanoseconds, `u64` |
| Host → phone | `PO` | 10 bytes | Immediate ping reply with the same eight timestamp bytes |
| Host → phone | `RB` | 4 bytes | Offset 2 is large motor, offset 3 is small motor, both `u8` |
| Phone → host | `BY` | 2 bytes | Release the active client and neutralize the controller immediately |

Use one client socket for input, ping replies, and rumble. The first valid `P1` or `PG` claims the controller by source IP and port. A valid `P1` from the same IP on a new port immediately takes over and resets sequence tracking. Only the active endpoint can release the controller with `BY`. Any endpoint can measure RTT with `PG`.

### State packet

| Byte range (end exclusive) | Field | Encoding |
| --- | --- | --- |
| `0..2` | Magic | ASCII `P1` (`50 31` hex) |
| `2..4` | Sequence | `u16`, increment and wrap through zero |
| `4..6` | Buttons | `u16`, XInput bit positions below |
| `6..7` | LT | `u8`, 0–255 |
| `7..8` | RT | `u8`, 0–255 |
| `8..10` | LX | `i16`, positive right |
| `10..12` | LY | `i16`, positive up |
| `12..14` | RX | `i16`, positive right |
| `14..16` | RY | `i16`, positive up |

Button bits are 0 UP, 1 DOWN, 2 LEFT, 3 RIGHT, 4 START, 5 BACK, 6 L3, 7 R3, 8 LB, 9 RB, 10 GUIDE, 12 A, 13 B, 14 X, 15 Y. Leave bit 11 clear. Stick range is −32768 to 32767 with zero at center.

Accept the first state or a state after more than 1,000 ms since the last accepted one. Otherwise accept only when `(seq.wrapping_sub(last_seq) as i16) > 0`.

After 1,500 ms without a valid `P1` or `PG` from the active endpoint, the host sets all buttons, sticks, and triggers to zero and releases the endpoint. Send periodic input or pings to keep the session active.

## USB tethering

Enable Android USB tethering and connect to the Windows IPv4 address on the USB network adapter. The same UDP protocol runs over that link. The PowerShell helper checks ADB device status and shows the setup steps. ADB forward and reverse support TCP and local sockets, so the helper uses the tethered network interface for UDP.
