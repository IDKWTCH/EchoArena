//! Minimal C-ABI surface matching `echoarena.udl` for future UniFFI / Android JNI / iOS Swift linking.

use crate::rssi_kalman::{rssi_to_distance, DistanceBand, EnvironmentPreset, RssiKalmanFilter};
use crate::haptics::HeartbeatPattern;
use crate::protocol::{ArenaPacket, PacketFlags, RoomKey, PACKET_LEN};

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct CRssiResult {
    pub kalman_rssi: f64,
    pub rssi_velocity: f64,
    pub estimated_meters: f64,
    pub band: u8,
    pub bpm: u16,
}

#[no_mangle]
pub extern "C" fn echoarena_kalman_new() -> *mut RssiKalmanFilter {
    Box::into_raw(Box::new(RssiKalmanFilter::with_defaults()))
}

/// # Safety
/// `ptr` must be a valid pointer returned by `echoarena_kalman_new` and not yet freed.
#[no_mangle]
pub unsafe extern "C" fn echoarena_kalman_free(ptr: *mut RssiKalmanFilter) {
    if !ptr.is_null() {
        drop(Box::from_raw(ptr));
    }
}

/// # Safety
/// `ptr` must be a valid pointer returned by `echoarena_kalman_new`.
#[no_mangle]
pub unsafe extern "C" fn echoarena_kalman_update(
    ptr: *mut RssiKalmanFilter,
    player_id: u8,
    raw_rssi: f64,
    tx_power_1m: f64,
    path_loss_n: f64,
    ts_ms: u64,
    active_ping: bool,
) -> CRssiResult {
    if ptr.is_null() {
        let est_m = rssi_to_distance(raw_rssi, tx_power_1m, EnvironmentPreset::Custom(path_loss_n));
        let band = DistanceBand::from_meters(est_m);
        let hb = HeartbeatPattern::for_band(band, active_ping);
        return CRssiResult {
            kalman_rssi: raw_rssi,
            rssi_velocity: 0.0,
            estimated_meters: est_m,
            band: band.as_u8(),
            bpm: hb.bpm,
        };
    }
    let filter = &mut *ptr;
    let est = filter.update(
        player_id,
        raw_rssi,
        tx_power_1m,
        EnvironmentPreset::Custom(path_loss_n),
        ts_ms,
    );
    let hb = HeartbeatPattern::for_band(est.band, active_ping);
    CRssiResult {
        kalman_rssi: est.kalman_rssi,
        rssi_velocity: est.rssi_velocity,
        estimated_meters: est.estimated_meters,
        band: est.band.as_u8(),
        bpm: hb.bpm,
    }
}

/// Encodes a signed 14-byte BLE frame into `out_buf`. Returns 0 on success.
///
/// # Safety
/// `out_buf` must point to at least 14 writable bytes.
#[no_mangle]
pub unsafe extern "C" fn echoarena_encode_packet(
    pin: u16,
    player_id: u8,
    flags: u8,
    noise_level: u8,
    tx_power_cal: i8,
    seq_counter: u8,
    ping_nonce: u16,
    out_buf: *mut u8,
) -> i32 {
    if out_buf.is_null() {
        return -1;
    }
    let room = RoomKey::from_pin(pin);
    match ArenaPacket::build(
        &room,
        player_id,
        PacketFlags(flags),
        noise_level,
        tx_power_cal,
        seq_counter,
        ping_nonce,
    ) {
        Ok(pkt) => {
            let bytes = pkt.encode();
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_buf, PACKET_LEN);
            0
        }
        Err(_) => -2,
    }
}
