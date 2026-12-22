//! Capa de I/O POSIX zero-copy sobre file descriptor (`UsbAccessory` AOA o socket TCP).
//!
//! - Lectura directa con `read(fd, &mut [0u8; 512])` (bloque exacto de 512B requerido por `f_accessory`).
//! - Escritura de video con `writev(fd, iovecs)` sin copiar ni asignar el frame H.264.

use std::ffi::c_void;
use std::io;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use crate::protocol::{
    build_new_json_packet, build_old_app_status, EngineEvent, OutboundAction, PhoneDeviceInfo,
    Proto, ProtocolEngine, BLOCK, NEW_TYPE_CMD, NEW_VIDEO_HEADER,
};

/// Buffer estático de ceros para rellenar bloques a múltiplo de 512 bytes sin asignar memoria.
static ZERO_PAD: [u8; BLOCK] = [0u8; BLOCK];

#[repr(C)]
#[derive(Clone, Copy)]
struct IoVec {
    iov_base: *const c_void,
    iov_len: usize,
}

extern "C" {
    fn read(fd: i32, buf: *mut c_void, count: usize) -> isize;
    fn writev(fd: i32, iov: *const IoVec, iovcnt: i32) -> isize;
}

/// Lee hasta `buf.len()` bytes del descriptor manejando `EINTR`.
pub fn read_fd(fd: i32, buf: &mut [u8]) -> io::Result<usize> {
    loop {
        let n = unsafe { read(fd, buf.as_mut_ptr() as *mut c_void, buf.len()) };
        if n >= 0 {
            return Ok(n as usize);
        }
        let err = io::Error::last_os_error();
        if err.kind() == io::ErrorKind::Interrupted {
            continue;
        }
        return Err(err);
    }
}

/// Envía múltiples slices contiguos en el cable usando `writev` (scatter-gather) sin copiarlos.
pub fn writev_all(fd: i32, parts: &[&[u8]]) -> io::Result<usize> {
    let mut iovs: [IoVec; 8] = [IoVec {
        iov_base: std::ptr::null(),
        iov_len: 0,
    }; 8];
    let mut count = 0usize;
    for p in parts {
        if p.is_empty() {
            continue;
        }
        assert!(count < iovs.len(), "too many iovecs");
        iovs[count] = IoVec {
            iov_base: p.as_ptr() as *const c_void,
            iov_len: p.len(),
        };
        count += 1;
    }
    if count == 0 {
        return Ok(0);
    }

    let mut idx = 0usize;
    let mut sent = 0usize;
    while idx < count {
        let n = unsafe { writev(fd, iovs.as_ptr().add(idx), (count - idx) as i32) };
        if n < 0 {
            let err = io::Error::last_os_error();
            if err.kind() == io::ErrorKind::Interrupted {
                continue;
            }
            return Err(err);
        }
        if n == 0 {
            return Err(io::Error::new(io::ErrorKind::WriteZero, "writev returned 0"));
        }
        let mut remaining = n as usize;
        sent += remaining;
        while idx < count && remaining >= iovs[idx].iov_len {
            remaining -= iovs[idx].iov_len;
            idx += 1;
        }
        if idx < count && remaining > 0 {
            iovs[idx].iov_base = unsafe { (iovs[idx].iov_base as *const u8).add(remaining) as *const c_void };
            iovs[idx].iov_len -= remaining;
        }
    }
    Ok(sent)
}

pub trait EventSink: Send + Sync + 'static {
    fn on_event(&self, event: EngineEvent);
    fn on_closed(&self, reason: &str);
}

struct Shared {
    fd: i32,
    engine: Mutex<ProtocolEngine>,
    write_lock: Mutex<()>,
    running: AtomicBool,
    legal_started: AtomicBool,
    video_frames: AtomicU64,
    video_bytes: AtomicU64,
    sink: Arc<dyn EventSink>,
    forced_proto: Proto,
}

impl Shared {
    fn fail_session(&self, reason: &str) {
        if self.running.swap(false, Ordering::AcqRel) {
            self.sink.on_closed(reason);
        }
    }

    fn write_slices(&self, slices: &[&[u8]]) -> io::Result<usize> {
        let _guard = self.write_lock.lock().unwrap();
        writev_all(self.fd, slices)
    }

    fn try_write_slices(&self, slices: &[&[u8]]) -> io::Result<usize> {
        let _guard = self
            .write_lock
            .try_lock()
            .map_err(|_| io::Error::new(io::ErrorKind::WouldBlock, "usb write busy"))?;
        writev_all(self.fd, slices)
    }

    fn execute_actions(self: &Arc<Self>, actions: Vec<OutboundAction>) {
        for act in actions {
            match act {
                OutboundAction::SendNow(pkt) => {
                    if let Err(e) = self.write_slices(&[&pkt]) {
                        self.fail_session(&format!("write error: {e}"));
                        break;
                    }
                }
                OutboundAction::SendDelayed { delay_ms, payload } => {
                    let me = Arc::clone(self);
                    thread::spawn(move || {
                        thread::sleep(Duration::from_millis(delay_ms));
                        if me.running.load(Ordering::Acquire) {
                            if let Err(e) = me.write_slices(&[&payload]) {
                                me.fail_session(&format!("delayed write error: {e}"));
                            }
                        }
                    });
                }
                OutboundAction::StartLegalTimer(pkt) => {
                    if !self.legal_started.swap(true, Ordering::AcqRel) {
                        let me = Arc::clone(self);
                        thread::spawn(move || {
                            while me.running.load(Ordering::Acquire) {
                                thread::sleep(Duration::from_secs(1));
                                if !me.running.load(Ordering::Acquire) {
                                    break;
                                }
                                if let Err(e) = me.write_slices(&[&pkt]) {
                                    me.fail_session(&format!("legal timer write error: {e}"));
                                    break;
                                }
                            }
                        });
                    }
                }
            }
        }
    }
}

/// Sesión nativa activa vinculada a un file descriptor abierto por Android/Kotlin.
pub struct NativeSession {
    shared: Arc<Shared>,
}

impl NativeSession {
    pub fn start(
        fd: i32,
        device: PhoneDeviceInfo,
        forced_proto: Proto,
        sink: Arc<dyn EventSink>,
    ) -> Self {
        let shared = Arc::new(Shared {
            fd,
            engine: Mutex::new(ProtocolEngine::new(device)),
            write_lock: Mutex::new(()),
            running: AtomicBool::new(true),
            legal_started: AtomicBool::new(false),
            video_frames: AtomicU64::new(0),
            video_bytes: AtomicU64::new(0),
            sink,
            forced_proto,
        });

        // Hilo dedicado de lectura USB AOA (chunks exactos de 512 bytes)
        let reader_shared = Arc::clone(&shared);
        thread::Builder::new()
            .name("qdlink-rs-read".into())
            .spawn(move || {
                let mut buf = [0u8; BLOCK];
                loop {
                    if !reader_shared.running.load(Ordering::Acquire) {
                        break;
                    }
                    match read_fd(reader_shared.fd, &mut buf) {
                        Ok(0) => {
                            reader_shared.fail_session("EOF");
                            break;
                        }
                        Ok(n) => {
                            let step = {
                                let mut eng = reader_shared.engine.lock().unwrap();
                                eng.feed_chunk(&buf[..n])
                            };
                            for ev in step.events {
                                reader_shared.sink.on_event(ev);
                            }
                            reader_shared.execute_actions(step.actions);
                        }
                        Err(e) => {
                            reader_shared.fail_session(&format!("read error: {e}"));
                            break;
                        }
                    }
                }
            })
            .expect("spawn qdlink-rs-read");

        // Hilo ligero de saludo inicial y heartbeat
        let tick_shared = Arc::clone(&shared);
        thread::Builder::new()
            .name("qdlink-rs-tick".into())
            .spawn(move || {
                let mut attempts = 0u64;
                while tick_shared.running.load(Ordering::Acquire) {
                    let (proto, sdk) = {
                        let eng = tick_shared.engine.lock().unwrap();
                        (eng.proto, eng.device.sdk_int)
                    };
                    let pkt_opt = match proto {
                        Proto::Json5a5a => {
                            Some(build_new_json_packet(NEW_TYPE_CMD, r#"{"CMD":"HEARTBEAT"}"#))
                        }
                        Proto::Unknown => {
                            attempts += 1;
                            match tick_shared.forced_proto {
                                Proto::Json5a5a => {
                                    Some(build_new_json_packet(NEW_TYPE_CMD, r#"{"CMD":"HEARTBEAT"}"#))
                                }
                                Proto::BinOld => Some(build_old_app_status(sdk)),
                                Proto::Unknown => {
                                    if attempts % 2 == 1 {
                                        Some(build_old_app_status(sdk))
                                    } else {
                                        Some(build_new_json_packet(NEW_TYPE_CMD, r#"{"CMD":"HEARTBEAT"}"#))
                                    }
                                }
                            }
                        }
                        Proto::BinOld => None,
                    };
                    if let Some(pkt) = pkt_opt {
                        if let Err(e) = tick_shared.write_slices(&[&pkt]) {
                            tick_shared.fail_session(&format!("heartbeat write error: {e}"));
                            break;
                        }
                    }
                    let sleep_ms = if proto == Proto::Unknown && attempts >= 3 { 6000 } else { 3000 };
                    for _ in 0..(sleep_ms / 250) {
                        if !tick_shared.running.load(Ordering::Acquire) {
                            break;
                        }
                        thread::sleep(Duration::from_millis(250));
                    }
                }
            })
            .expect("spawn qdlink-rs-tick");

        Self { shared }
    }

    pub fn update_encoded_frame_size(&self, width: i32, height: i32) {
        let mut eng = self.shared.engine.lock().unwrap();
        eng.update_encoded_frame_size(width, height);
    }

    /// Envía un frame H.264 Annex-B (y opcionalmente SPS/PPS prefijados) con **CERO copias**
    /// usando `writev` sobre el descriptor de archivo.
    pub fn send_video_zero_copy(&self, csd: Option<&[u8]>, h264: &[u8]) -> io::Result<usize> {
        if !self.shared.running.load(Ordering::Acquire) {
            return Err(io::Error::new(io::ErrorKind::BrokenPipe, "session stopped"));
        }
        let csd_slice = csd.unwrap_or(&[]);
        let payload_len = csd_slice.len() + h264.len();

        let (proto, old_hdr, new_hdr, pad) = {
            let eng = self.shared.engine.lock().unwrap();
            if !eng.video_running {
                return Ok(0);
            }
            match eng.proto {
                Proto::Json5a5a => {
                    let mut h = [0u8; NEW_VIDEO_HEADER];
                    let (_total, p) = eng.fill_new_video_header(payload_len, &mut h);
                    (Proto::Json5a5a, [0u8; BLOCK], h, p)
                }
                _ => {
                    let mut h = [0u8; BLOCK];
                    let (_total, p) = eng.fill_old_video_header(payload_len, &mut h);
                    (Proto::BinOld, h, [0u8; NEW_VIDEO_HEADER], p)
                }
            }
        };

        let header_slice: &[u8] = if proto == Proto::Json5a5a {
            &new_hdr[..]
        } else {
            &old_hdr[..]
        };
        let pad_slice = &ZERO_PAD[..pad];

        let sent = self
            .shared
            .try_write_slices(&[header_slice, csd_slice, h264, pad_slice])?;
        self.shared.video_frames.fetch_add(1, Ordering::Relaxed);
        self.shared.video_bytes.fetch_add(sent as u64, Ordering::Relaxed);
        Ok(sent)
    }

    pub fn send_probe(&self) -> io::Result<()> {
        let (proto, sdk) = {
            let eng = self.shared.engine.lock().unwrap();
            (eng.proto, eng.device.sdk_int)
        };
        let pkt = if proto == Proto::Json5a5a || self.shared.forced_proto == Proto::Json5a5a {
            build_new_json_packet(NEW_TYPE_CMD, r#"{"CMD":"HEARTBEAT"}"#)
        } else {
            build_old_app_status(sdk)
        };
        self.shared.write_slices(&[&pkt])?;
        Ok(())
    }

    pub fn stats(&self) -> (u64, u64) {
        (
            self.shared.video_frames.load(Ordering::Relaxed),
            self.shared.video_bytes.load(Ordering::Relaxed),
        )
    }

    pub fn stop(&self) {
        self.shared.running.store(false, Ordering::Release);
    }
}
