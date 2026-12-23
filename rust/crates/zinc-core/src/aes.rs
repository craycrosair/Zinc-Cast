//! AES-128-CBC decryption for HLS segments whose playlist names a plain key (`METHOD=AES-128`
//! with an `identity` key, RFC 8216 section 5.2).
//!
//! Any HLS player, the phone's own included, fetches such a key next to the video and undoes the
//! encryption before it plays; the TV can't, so the relay does it here. This is no DRM: streams
//! with a DRM key format or a sample-level method stay refused in [`crate::relay`].
//!
//! `ring` (already in the tree) offers no CBC, hence this small table-free implementation. The
//! key is public to everyone who may fetch the playlist, so timing is no concern.

const ROUNDS: usize = 10;
const BLOCK: usize = 16;

/// Multiplication by x in GF(2^8).
const fn double(b: u8) -> u8 {
    (b << 1) ^ if b & 0x80 != 0 { 0x1b } else { 0 }
}

const fn multiply(mut a: u8, mut b: u8) -> u8 {
    let mut p = 0;
    while b != 0 {
        if b & 1 != 0 {
            p ^= a;
        }
        a = double(a);
        b >>= 1;
    }
    p
}

const fn sbox() -> [u8; 256] {
    let mut s = [0u8; 256];
    let (mut p, mut q) = (1u8, 1u8);
    loop {
        p ^= double(p); // times 3
        q ^= q << 1; // divided by 3
        q ^= q << 2;
        q ^= q << 4;
        if q & 0x80 != 0 {
            q ^= 0x09;
        }
        s[p as usize] =
            q ^ q.rotate_left(1) ^ q.rotate_left(2) ^ q.rotate_left(3) ^ q.rotate_left(4) ^ 0x63;
        if p == 1 {
            break;
        }
    }
    s[0] = 0x63;
    s
}

const fn inverse(s: &[u8; 256]) -> [u8; 256] {
    let mut inv = [0u8; 256];
    let mut i = 0;
    while i < 256 {
        inv[s[i] as usize] = i.to_le_bytes()[0];
        i += 1;
    }
    inv
}

/// The factors 9, 11, 13 and 14 of the inverse column mix, looked up instead of multiplied:
/// a segment is megabytes long.
const fn times(factor: u8) -> [u8; 256] {
    let mut t = [0u8; 256];
    let mut i = 0;
    while i < 256 {
        t[i] = multiply(i.to_le_bytes()[0], factor);
        i += 1;
    }
    t
}

static SBOX: [u8; 256] = sbox();
static INVERSE: [u8; 256] = inverse(&sbox());
static T9: [u8; 256] = times(9);
static T11: [u8; 256] = times(11);
static T13: [u8; 256] = times(13);
static T14: [u8; 256] = times(14);

/// Decrypts one CBC message piece by piece.
pub struct CbcDecryptor {
    round_keys: [[u8; BLOCK]; ROUNDS + 1],
    previous: [u8; BLOCK],
    /// Input that isn't decrypted yet: an incomplete block, or the last one (it may be padding).
    rest: Vec<u8>,
}

impl CbcDecryptor {
    #[must_use]
    pub fn new(key: &[u8; BLOCK], iv: [u8; BLOCK]) -> Self {
        let mut w = [[0u8; 4]; 4 * (ROUNDS + 1)];
        for (i, k) in key.as_chunks::<4>().0.iter().enumerate() {
            w[i] = *k;
        }
        let mut rcon = 1u8;
        for i in 4..w.len() {
            let mut t = w[i - 1];
            if i % 4 == 0 {
                t.rotate_left(1);
                for b in &mut t {
                    *b = SBOX[usize::from(*b)];
                }
                t[0] ^= rcon;
                rcon = double(rcon);
            }
            for (b, t) in t.iter_mut().enumerate() {
                *t ^= w[i - 4][b];
            }
            w[i] = t;
        }
        let mut round_keys = [[0u8; BLOCK]; ROUNDS + 1];
        for (r, k) in round_keys.iter_mut().enumerate() {
            for c in 0..4 {
                k[4 * c..4 * c + 4].copy_from_slice(&w[4 * r + c]);
            }
        }
        Self {
            round_keys,
            previous: iv,
            rest: Vec::new(),
        }
    }

    /// Takes the next bytes and returns what can be decrypted already.
    pub fn push(&mut self, bytes: &[u8]) -> Vec<u8> {
        self.rest.extend_from_slice(bytes);
        // The last block stays back until it is clear whether it is the padding.
        let ready = self.rest.len().saturating_sub(1) / BLOCK * BLOCK;
        let mut out: Vec<u8> = self.rest.drain(..ready).collect();
        for block in out.as_chunks_mut::<BLOCK>().0 {
            self.block(block);
        }
        out
    }

    /// The end of the message: its last block without the padding. A message that was cut off or
    /// isn't padded properly gives what is there.
    pub fn finish(&mut self) -> Vec<u8> {
        let rest = std::mem::take(&mut self.rest);
        let Ok(mut last) = <[u8; BLOCK]>::try_from(rest) else {
            return Vec::new();
        };
        self.block(&mut last);
        let pad = usize::from(last[BLOCK - 1]);
        let padded = (1..=BLOCK).contains(&pad)
            && last[BLOCK - pad..].iter().all(|b| usize::from(*b) == pad);
        last[..if padded { BLOCK - pad } else { BLOCK }].to_vec()
    }

    fn block(&mut self, b: &mut [u8; BLOCK]) {
        let input = *b;
        xor(b, &self.round_keys[ROUNDS]);
        for round in (0..ROUNDS).rev() {
            // Inverse row shift and byte substitution in one go.
            let s = *b;
            for (i, out) in b.iter_mut().enumerate() {
                let (row, column) = (i % 4, i / 4);
                *out = INVERSE[usize::from(s[row + 4 * ((column + 4 - row) % 4)])];
            }
            xor(b, &self.round_keys[round]);
            if round > 0 {
                for c in b.as_chunks_mut::<4>().0 {
                    let [w, x, y, z] = c.map(usize::from);
                    *c = [
                        T14[w] ^ T11[x] ^ T13[y] ^ T9[z],
                        T9[w] ^ T14[x] ^ T11[y] ^ T13[z],
                        T13[w] ^ T9[x] ^ T14[y] ^ T11[z],
                        T11[w] ^ T13[x] ^ T9[y] ^ T14[z],
                    ];
                }
            }
        }
        xor(b, &self.previous);
        self.previous = input;
    }
}

fn xor(a: &mut [u8; BLOCK], b: &[u8; BLOCK]) {
    for (a, b) in a.iter_mut().zip(b) {
        *a ^= b;
    }
}

#[cfg(test)]
pub(crate) mod fixtures {
    use super::*;

    /// Encrypts with PKCS#7 padding (tests only; written from the standard, not from the
    /// decryptor above).
    pub fn encrypt(key: &[u8; 16], iv: [u8; 16], plain: &[u8]) -> Vec<u8> {
        let keys = CbcDecryptor::new(key, iv).round_keys;
        let mut data = plain.to_vec();
        let pad = BLOCK - data.len() % BLOCK;
        data.extend(vec![u8::try_from(pad).unwrap(); pad]);
        let mut previous = iv;
        for b in data.as_chunks_mut::<BLOCK>().0 {
            xor(b, &previous);
            xor(b, &keys[0]);
            for (round, key) in keys.iter().enumerate().skip(1) {
                let s = *b;
                for (i, out) in b.iter_mut().enumerate() {
                    *out = SBOX[usize::from(s[(i + 4 * (i % 4)) % 16])];
                }
                if round < ROUNDS {
                    for c in b.as_chunks_mut::<4>().0 {
                        let [w, x, y, z] = *c;
                        let (d, t) = (double, |v| double(v) ^ v);
                        *c = [
                            d(w) ^ t(x) ^ y ^ z,
                            w ^ d(x) ^ t(y) ^ z,
                            w ^ x ^ d(y) ^ t(z),
                            t(w) ^ x ^ y ^ d(z),
                        ];
                    }
                }
                xor(b, key);
            }
            previous = *b;
        }
        data
    }
}

#[cfg(test)]
mod tests {
    use super::fixtures::encrypt;
    use super::*;

    fn hex(s: &str) -> Vec<u8> {
        s.as_bytes()
            .chunks(2)
            .map(|p| u8::from_str_radix(std::str::from_utf8(p).unwrap(), 16).unwrap())
            .collect()
    }

    fn block(s: &str) -> [u8; 16] {
        hex(s).try_into().unwrap()
    }

    /// NIST SP 800-38A, F.2.2 (CBC-AES128.Decrypt).
    #[test]
    fn decrypts_the_nist_example() {
        let mut d = CbcDecryptor::new(
            &block("2b7e151628aed2a6abf7158809cf4f3c"),
            block("000102030405060708090a0b0c0d0e0f"),
        );
        let mut out = d.push(&hex(concat!(
            "7649abac8119b246cee98e9b12e9197d",
            "5086cb9b507219ee95db113a917678b2",
            "73bed6b8e3c1743b7116e69e22229516",
            "3ff1caa1681fac09120eca307586e1a7"
        )));
        out.extend(d.finish());
        assert_eq!(
            out,
            hex(concat!(
                "6bc1bee22e409f96e93d7e117393172a",
                "ae2d8a571e03ac9c9eb76fac45af8e51",
                "30c81c46a35ce411e5fbc1191a0a52ef",
                "f69f2445df4f9b17ad2b417be66c3710"
            ))
        );
    }

    #[test]
    fn any_length_in_any_pieces() {
        let key = block("2b7e151628aed2a6abf7158809cf4f3c");
        for len in [0usize, 1, 15, 16, 17, 188, 1000] {
            let plain: Vec<u8> = (0..len).map(|i| i.to_le_bytes()[0]).collect();
            let secret = encrypt(&key, [7; 16], &plain);
            for piece in [1, 16, 33, 5000] {
                let mut d = CbcDecryptor::new(&key, [7; 16]);
                let mut out = Vec::new();
                for c in secret.chunks(piece) {
                    out.extend(d.push(c));
                }
                out.extend(d.finish());
                assert_eq!(out, plain, "{len} bytes in pieces of {piece}");
            }
        }
    }
}
