import pathlib
import struct
import sys

iconset = pathlib.Path(sys.argv[1])
output = pathlib.Path(sys.argv[2])
chunks = [
    ("icp4", "icon_16x16.png"),
    ("icp5", "icon_32x32.png"),
    ("icp6", "icon_32x32@2x.png"),
    ("ic07", "icon_128x128.png"),
    ("ic08", "icon_256x256.png"),
    ("ic09", "icon_512x512.png"),
    ("ic10", "icon_512x512@2x.png"),
]
parts = []
for chunk_type, filename in chunks:
    image = (iconset / filename).read_bytes()
    parts.append(chunk_type.encode("ascii") + struct.pack(">I", len(image) + 8) + image)
body = b"".join(parts)
output.write_bytes(b"icns" + struct.pack(">I", len(body) + 8) + body)
