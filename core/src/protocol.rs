//! Compact 14-byte connectionless BLE Manufacturer Data protocol for EchoArena.
//!
//! Fits comfortably inside legacy 31-byte BLE Advertising frames alongside headers
//! and a Service UUID. Authenticated with a truncated HMAC-SHA256 tag derived
//! from the local 4-digit room PIN (zero internet required).
//!
//! Layout (14 bytes total):
//! - Byte  0: `magic_ver` (0xE1 = EchoArena magic nibble 0xE + version 0x1)
//! - Bytes 1..3: `room_hash` (u16 BE)
//! - Byte  3: `player_id` (0..=15)
//! - Byte  4: `flags` bitfield (`is_hunter`, `is_pinging`, `is_eliminated`, `is_tagged`, `has_beacon`)
//! - Byte  5: `noise_level` (0..=255)
//! - Byte  6: `tx_power_cal` (signed i8 calibrated RSSI at 1m)
//! - Byte  7: `seq_counter` (rolling u8 for freshness & replay protection)
//! - Bytes 8..10: `ping_nonce` (u16 BE active radar sweep ID)
//! - Bytes 10..14: `mac_tag` (4-byte truncated HMAC-SHA256 over bytes 0..10)

use std::collections::HashMap;

pub const PROTOCOL_MAGIC: u8 = 0xE0;
pub const PROTOCOL_VERSION: u8 = 0x01;
pub const MAGIC_VER_BYTE: u8 = PROTOCOL_MAGIC | PROTOCOL_VERSION;
pub const PACKET_LEN: usize = 14;
pub const MAX_PLAYER_ID: u8 = 15;

/// EchoArena BLE Manufacturer Company ID (0xFFFF reserved for local testing/prototyping).
pub const ECHOARENA_MANUFACTURER_ID: u16 = 0xFFFF;
/// EchoArena 128-bit BLE Service UUID.
pub const ECHOARENA_SERVICE_UUID: &str = "e0a7e4a0-504e-4152-9100-ec0a1e4a0001";

pub const FLAG_HUNTER: u8 = 0x01;
pub const FLAG_PINGING: u8 = 0x02;
pub const FLAG_ELIMINATED: u8 = 0x04;
pub const FLAG_TAGGED: u8 = 0x08;
pub const FLAG_BEACON: u8 = 0x10;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProtocolError {
    InvalidLength(usize),
    InvalidMagicVersion(u8),
    InvalidPlayerId(u8),
    RoomMismatch { expected: u16, got: u16 },
    InvalidMac,
    InvalidPin,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PacketFlags(pub u8);

impl PacketFlags {
    pub const fn empty() -> Self {
        Self(0)
    }
    pub const fn is_hunter(self) -> bool {
        (self.0 & FLAG_HUNTER) != 0
    }
    pub const fn is_pinging(self) -> bool {
        (self.0 & FLAG_PINGING) != 0
    }
    pub const fn is_eliminated(self) -> bool {
        (self.0 & FLAG_ELIMINATED) != 0
    }
    pub const fn is_tagged(self) -> bool {
        (self.0 & FLAG_TAGGED) != 0
    }
    pub const fn has_beacon(self) -> bool {
        (self.0 & FLAG_BEACON) != 0
    }
    pub fn with(mut self, flag: u8, enabled: bool) -> Self {
        if enabled {
            self.0 |= flag;
        } else {
            self.0 &= !flag;
        }
        self
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ArenaPacket {
    pub room_hash: u16,
    pub player_id: u8,
    pub flags: PacketFlags,
    pub noise_level: u8,
    pub tx_power_cal: i8,
    pub seq_counter: u8,
    pub ping_nonce: u16,
    pub mac_tag: [u8; 4],
}

/// Room secret and truncated hash derived locally from a 4-digit PIN (or QR payload).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RoomKey {
    pub pin: u16,
    pub secret: [u8; 32],
    pub room_hash: u16,
}

impl RoomKey {
    pub fn from_pin_str(pin: &str) -> Result<Self, ProtocolError> {
        if pin.len() != 4 || !pin.bytes().all(|b| b.is_ascii_digit()) {
            return Err(ProtocolError::InvalidPin);
        }
        let parsed: u16 = pin.parse().map_err(|_| ProtocolError::InvalidPin)?;
        Ok(Self::from_pin(parsed))
    }

    pub fn from_pin(pin: u16) -> Self {
        let clamped = pin % 10_000;
        let mut material = Vec::with_capacity(24);
        material.extend_from_slice(b"EchoArena:RoomKey:v1:");
        material.extend_from_slice(&clamped.to_be_bytes());
        let secret = sha256(&material);

        let mut hash_in = Vec::with_capacity(42);
        hash_in.extend_from_slice(b"room-hash:");
        hash_in.extend_from_slice(&secret);
        let h = sha256(&hash_in);
        let room_hash = u16::from_be_bytes([h[0], h[1]]);
        Self {
            pin: clamped,
            secret,
            room_hash,
        }
    }

    pub fn mac_tag(&self, header_10_bytes: &[u8; 10]) -> [u8; 4] {
        let digest = hmac_sha256(&self.secret, header_10_bytes);
        [digest[0], digest[1], digest[2], digest[3]]
    }
}

impl ArenaPacket {
    /// Builds and signs a packet for BLE advertising.
    pub fn build(
        room: &RoomKey,
        player_id: u8,
        flags: PacketFlags,
        noise_level: u8,
        tx_power_cal: i8,
        seq_counter: u8,
        ping_nonce: u16,
    ) -> Result<Self, ProtocolError> {
        if player_id > MAX_PLAYER_ID {
            return Err(ProtocolError::InvalidPlayerId(player_id));
        }
        let mut pkt = Self {
            room_hash: room.room_hash,
            player_id,
            flags,
            noise_level,
            tx_power_cal,
            seq_counter,
            ping_nonce,
            mac_tag: [0; 4],
        };
        let hdr = pkt.header_bytes();
        pkt.mac_tag = room.mac_tag(&hdr);
        Ok(pkt)
    }

    fn header_bytes(&self) -> [u8; 10] {
        let rh = self.room_hash.to_be_bytes();
        let pn = self.ping_nonce.to_be_bytes();
        [
            MAGIC_VER_BYTE,
            rh[0],
            rh[1],
            self.player_id & 0x0F,
            self.flags.0,
            self.noise_level,
            self.tx_power_cal as u8,
            self.seq_counter,
            pn[0],
            pn[1],
        ]
    }

    pub fn encode(&self) -> [u8; PACKET_LEN] {
        let hdr = self.header_bytes();
        let mut out = [0u8; PACKET_LEN];
        out[..10].copy_from_slice(&hdr);
        out[10..14].copy_from_slice(&self.mac_tag);
        out
    }

    pub fn encode_hex(&self) -> String {
        let bytes = self.encode();
        let mut s = String::with_capacity(PACKET_LEN * 2);
        for b in bytes {
            use std::fmt::Write;
            let _ = write!(&mut s, "{b:02X}");
        }
        s
    }

    /// Decodes and verifies magic/version, room hash, player ID range, and truncated HMAC.
    pub fn decode_and_verify(raw: &[u8], room: &RoomKey) -> Result<Self, ProtocolError> {
        if raw.len() != PACKET_LEN {
            return Err(ProtocolError::InvalidLength(raw.len()));
        }
        if raw[0] != MAGIC_VER_BYTE {
            return Err(ProtocolError::InvalidMagicVersion(raw[0]));
        }
        let room_hash = u16::from_be_bytes([raw[1], raw[2]]);
        if room_hash != room.room_hash {
            return Err(ProtocolError::RoomMismatch {
                expected: room.room_hash,
                got: room_hash,
            });
        }
        let player_id = raw[3];
        if player_id > MAX_PLAYER_ID {
            return Err(ProtocolError::InvalidPlayerId(player_id));
        }

        let mut hdr = [0u8; 10];
        hdr.copy_from_slice(&raw[..10]);
        let expected_mac = room.mac_tag(&hdr);
        let got_mac = [raw[10], raw[11], raw[12], raw[13]];
        if !ct_eq_4(expected_mac, got_mac) {
            return Err(ProtocolError::InvalidMac);
        }

        Ok(Self {
            room_hash,
            player_id,
            flags: PacketFlags(raw[4]),
            noise_level: raw[5],
            tx_power_cal: raw[6] as i8,
            seq_counter: raw[7],
            ping_nonce: u16::from_be_bytes([raw[8], raw[9]]),
            mac_tag: got_mac,
        })
    }
}

fn ct_eq_4(a: [u8; 4], b: [u8; 4]) -> bool {
    let diff = (a[0] ^ b[0]) | (a[1] ^ b[1]) | (a[2] ^ b[2]) | (a[3] ^ b[3]);
    diff == 0
}

/// Rolling 8-bit sequence replay/duplicate guard per peer.
#[derive(Debug, Default)]
pub struct ReplayGuard {
    last_seq: HashMap<u8, u8>,
}

impl ReplayGuard {
    pub fn accept(&mut self, player_id: u8, seq: u8) -> bool {
        match self.last_seq.get(&player_id).copied() {
            None => {
                self.last_seq.insert(player_id, seq);
                true
            }
            Some(prev) => {
                let delta = seq.wrapping_sub(prev);
                // Accept strictly newer frames within forward half-space (1..=127).
                if delta > 0 && delta < 128 {
                    self.last_seq.insert(player_id, seq);
                    true
                } else {
                    false
                }
            }
        }
    }

    pub fn reset(&mut self) {
        self.last_seq.clear();
    }
}

// ---------------------------------------------------------------------------
// Minimal zero-dependency SHA-256 & HMAC-SHA256 (FIPS 180-4 / RFC 2104)
// ---------------------------------------------------------------------------

const K256: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

pub fn sha256(data: &[u8]) -> [u8; 32] {
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ];

    let bit_len = (data.len() as u64) * 8;
    let mut padded = Vec::with_capacity(data.len() + 72);
    padded.extend_from_slice(data);
    padded.push(0x80);
    while (padded.len() % 64) != 56 {
        padded.push(0x00);
    }
    padded.extend_from_slice(&bit_len.to_be_bytes());

    for chunk in padded.chunks_exact(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                chunk[i * 4],
                chunk[i * 4 + 1],
                chunk[i * 4 + 2],
                chunk[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }

        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let temp1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K256[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);

            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }

        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }

    let mut out = [0u8; 32];
    for (i, word) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
    }
    out
}

pub fn hmac_sha256(key: &[u8], message: &[u8]) -> [u8; 32] {
    let mut k_block = [0u8; 64];
    if key.len() > 64 {
        let hashed = sha256(key);
        k_block[..32].copy_from_slice(&hashed);
    } else {
        k_block[..key.len()].copy_from_slice(key);
    }

    let mut inner = Vec::with_capacity(64 + message.len());
    for b in k_block {
        inner.push(b ^ 0x36);
    }
    inner.extend_from_slice(message);
    let inner_hash = sha256(&inner);

    let mut outer = [0u8; 96];
    for (i, b) in k_block.iter().enumerate() {
        outer[i] = b ^ 0x5c;
    }
    outer[64..96].copy_from_slice(&inner_hash);
    sha256(&outer)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hmac_sha256_matches_rfc_4231_case_2() {
        let mac = hmac_sha256(b"Jefe", b"what do ya want for nothing?");
        let expected_hex = "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843";
        let actual_hex: String = mac.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(actual_hex, expected_hex);
    }

    #[test]
    fn packet_roundtrip_and_tamper_rejection() {
        let room = RoomKey::from_pin_str("4829").unwrap();
        let other = RoomKey::from_pin_str("1111").unwrap();
        let flags = PacketFlags::empty()
            .with(FLAG_HUNTER, true)
            .with(FLAG_PINGING, true);
        let pkt = ArenaPacket::build(&room, 3, flags, 184, -61, 42, 0x1234).unwrap();
        let bytes = pkt.encode();
        assert_eq!(bytes.len(), PACKET_LEN);

        let decoded = ArenaPacket::decode_and_verify(&bytes, &room).unwrap();
        assert_eq!(decoded, pkt);
        assert!(decoded.flags.is_hunter());
        assert!(decoded.flags.is_pinging());
        assert_eq!(decoded.tx_power_cal, -61);

        // Wrong room key must fail
        assert!(matches!(
            ArenaPacket::decode_and_verify(&bytes, &other),
            Err(ProtocolError::RoomMismatch { .. })
        ));

        // Flipping noise byte must fail truncated HMAC verification
        let mut tampered = bytes;
        tampered[5] ^= 0x01;
        assert_eq!(
            ArenaPacket::decode_and_verify(&tampered, &room),
            Err(ProtocolError::InvalidMac)
        );
    }

    #[test]
    fn replay_guard_handles_duplicates_and_u8_wraparound() {
        let mut g = ReplayGuard::default();
        assert!(g.accept(1, 254));
        assert!(!g.accept(1, 254)); // duplicate
        assert!(!g.accept(1, 253)); // stale
        assert!(g.accept(1, 255));
        assert!(g.accept(1, 0)); // wraparound
        assert!(g.accept(1, 5));
        assert!(!g.accept(1, 2)); // stale after wrap
    }
}
