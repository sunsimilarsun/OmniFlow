import 'dart:typed_data';

/// Dependency-free SHA-256 for S03 archive integrity checks.
///
/// This is a checksum, NOT an archive signature or proof of trusted provenance.
/// The preflight reader caps each uncompressed entry before calling this method.
String backupSha256(List<int> input) {
  final paddedLength = ((input.length + 9 + 63) ~/ 64) * 64;
  final bytes = Uint8List(paddedLength);
  bytes.setRange(0, input.length, input);
  bytes[input.length] = 0x80;
  final bitLength = input.length * 8;
  for (var i = 0; i < 8; i++) {
    bytes[paddedLength - 1 - i] = (bitLength >> (i * 8)) & 0xff;
  }

  final h = <int>[
    0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
    0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
  ];
  const k = <int>[
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5,
    0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
    0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc,
    0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
    0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3,
    0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
    0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
    0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
  ];
  int rotate(int x, int n) => ((x >>> n) | (x << (32 - n))) & 0xffffffff;
  final words = Uint32List(64);

  for (var offset = 0; offset < bytes.length; offset += 64) {
    for (var i = 0; i < 16; i++) {
      final at = offset + i * 4;
      words[i] = (bytes[at] << 24) | (bytes[at + 1] << 16) |
          (bytes[at + 2] << 8) | bytes[at + 3];
    }
    for (var i = 16; i < 64; i++) {
      final x = words[i - 15], y = words[i - 2];
      final s0 = rotate(x, 7) ^ rotate(x, 18) ^ (x >>> 3);
      final s1 = rotate(y, 17) ^ rotate(y, 19) ^ (y >>> 10);
      words[i] = (words[i - 16] + s0 + words[i - 7] + s1) & 0xffffffff;
    }
    var a = h[0], b = h[1], c = h[2], d = h[3];
    var e = h[4], f = h[5], g = h[6], j = h[7];
    for (var i = 0; i < 64; i++) {
      final s1 = rotate(e, 6) ^ rotate(e, 11) ^ rotate(e, 25);
      final choose = (e & f) ^ ((~e) & g);
      final t1 = (j + s1 + choose + k[i] + words[i]) & 0xffffffff;
      final s0 = rotate(a, 2) ^ rotate(a, 13) ^ rotate(a, 22);
      final majority = (a & b) ^ (a & c) ^ (b & c);
      final t2 = (s0 + majority) & 0xffffffff;
      j = g; g = f; f = e; e = (d + t1) & 0xffffffff;
      d = c; c = b; b = a; a = (t1 + t2) & 0xffffffff;
    }
    h[0] = (h[0] + a) & 0xffffffff;
    h[1] = (h[1] + b) & 0xffffffff;
    h[2] = (h[2] + c) & 0xffffffff;
    h[3] = (h[3] + d) & 0xffffffff;
    h[4] = (h[4] + e) & 0xffffffff;
    h[5] = (h[5] + f) & 0xffffffff;
    h[6] = (h[6] + g) & 0xffffffff;
    h[7] = (h[7] + j) & 0xffffffff;
  }
  final out = StringBuffer();
  for (final word in h) {
    out.write(word.toRadixString(16).padLeft(8, '0'));
  }
  return out.toString();
}
