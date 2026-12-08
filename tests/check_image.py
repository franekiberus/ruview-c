"""Fails unless the merged image holds an ESP32-C3 bootloader and application."""
import sys

data = open(sys.argv[1], "rb").read()
for offset, name in ((0x0, "bootloader"), (0x10000, "app")):
    header = data[offset:offset + 24]
    assert len(header) == 24 and header[0] == 0xE9, f"{name}: no image at {offset:#x}"
    chip = int.from_bytes(header[12:14], "little")
    assert chip == 5, f"{name}: chip id {chip}, expected 5 (ESP32-C3)"
assert data[0x8000:0x8002] == b"\xaa\x50", "partition table missing"
assert len(data) <= 4 * 1024 * 1024, "image larger than 4 MB"
print(f"OK: ESP32-C3 image, {len(data)} bytes")
