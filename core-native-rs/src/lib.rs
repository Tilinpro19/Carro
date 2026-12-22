//! Backend nativo en Rust para QDLink (`!BIN` / `A6A6` / `5A5A` + `writev` zero-copy).

pub mod io;
pub mod jni_bridge;
pub mod protocol;

#[cfg(test)]
mod tests {
    use super::io::writev_all;
    use super::protocol::*;
    use std::io::Read;
    use std::os::unix::net::UnixStream;
    use std::os::unix::io::AsRawFd;

    #[test]
    fn a6a6_roundtrip_and_crc16() {
        let raw = create_a6a6(PHONE_APP_ID, "LEGAL_APP_ON", &[r#"{"D":0,"T":"i","V":1}"#]);
        let parsed = parse_a6a6(raw.as_bytes()).expect("valid A6A6");
        assert_eq!(parsed.app_id, PHONE_APP_ID);
        assert_eq!(parsed.logic_id, "LEGAL_APP_ON");
        assert_eq!(parsed.data, vec![r#"{"D":0,"T":"i","V":1}"#]);

        // Corromper un byte debe invalidar el CRC16
        let mut bad = raw.into_bytes();
        bad[10] ^= 0x01;
        assert!(parse_a6a6(&bad).is_none());
    }

    #[test]
    fn protocol_5a5a_handshake_video_and_touch() {
        let mut eng = ProtocolEngine::new(PhoneDeviceInfo::default());

        // 1. CAR_INFO
        let car_info = build_new_json_packet(
            NEW_TYPE_CMD,
            r#"{"CMD":"CAR_INFO","PARA":{"CarWidth":1280,"CarHeight":720,"MirrorTypeReq":1,"legal_app_watch":1}}"#,
        );
        let s1 = eng.feed_chunk(&car_info);
        assert_eq!(eng.proto, Proto::Json5a5a);
        assert_eq!(eng.car_width, 1280);
        assert_eq!(eng.car_height, 720);
        assert_eq!(s1.actions.len(), 3); // PHONE_INFO + UPDATE_NOTIFY + HEARTBEAT

        // 2. VIDEO_SUP_REQ -> activa WhitelistAppOn timer
        let sup = build_new_json_packet(NEW_TYPE_CMD, r#"{"CMD":"VIDEO_SUP_REQ"}"#);
        let s2 = eng.feed_chunk(&sup);
        assert!(s2.actions.iter().any(|a| matches!(a, OutboundAction::StartLegalTimer(_))));

        // 3. VIDEO_ARGS + VIDEO_CTRL(PlayStatus=1) -> Active
        let args = build_new_json_packet(
            NEW_TYPE_CMD,
            r#"{"CMD":"VIDEO_ARGS","PARA":{"Width":1280,"Height":720,"FrameRate":30,"BitRate":4000000,"FrameInterval":2}}"#,
        );
        let _ = eng.feed_chunk(&args);

        let ctrl = build_new_json_packet(NEW_TYPE_CMD, r#"{"CMD":"VIDEO_CTRL","PARA":{"PlayStatus":1}}"#);
        let s3 = eng.feed_chunk(&ctrl);
        assert!(eng.video_running);
        assert!(s3.events.iter().any(|e| matches!(
            e,
            EngineEvent::Active {
                dialect: "5A5A+JSON",
                width: 1280,
                height: 720,
                fps: 30,
                ..
            }
        )));

        // 4. Touch 5A5A (1 dedo DOWN en 640.0, 360.0)
        let mut touch_body = vec![0u8; 5 + 10];
        touch_body[4] = 1; // count
        touch_body[5] = 0; // pointer id
        touch_body[6] = 1; // DOWN
        touch_body[7..11].copy_from_slice(&640.0f32.to_be_bytes());
        touch_body[11..15].copy_from_slice(&360.0f32.to_be_bytes());
        let total = NEW_HEADER + touch_body.len();
        let mut touch_pkt = vec![0u8; padded512(total)];
        touch_pkt[0..4].copy_from_slice(b"5A5A");
        touch_pkt[4..8].copy_from_slice(&(total as i32).to_be_bytes());
        touch_pkt[10] = NEW_TYPE_TOUCH;
        touch_pkt[NEW_HEADER..total].copy_from_slice(&touch_body);

        let s4 = eng.feed_chunk(&touch_pkt);
        assert!(s4.events.contains(&EngineEvent::Touch {
            action: TouchAction::Down,
            pointer_id: 0,
            x: 640,
            y: 360,
        }));
    }

    #[test]
    fn zero_copy_writev_sends_aligned_bin_video_packet() {
        let mut eng = ProtocolEngine::new(PhoneDeviceInfo::default());
        eng.video.width = 800;
        eng.video.height = 480;
        eng.update_encoded_frame_size(800, 480);

        let csd = [0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0x00, 0x1E];
        let idr = [0x00, 0x00, 0x00, 0x01, 0x65, 0x88, 0x84, 0x21, 0xAA, 0xBB];
        let payload_len = csd.len() + idr.len();

        let mut hdr = [0u8; BLOCK];
        let (total, pad) = eng.fill_old_video_header(payload_len, &mut hdr);
        assert_eq!(total % BLOCK, 0);
        assert_eq!(total, BLOCK + payload_len + pad);

        let (mut rx, tx) = UnixStream::pair().expect("unix socketpair");
        let zero_pad = vec![0u8; pad];
        let sent = writev_all(tx.as_raw_fd(), &[&hdr, &csd, &idr, &zero_pad]).expect("writev");
        assert_eq!(sent, total);

        let mut received = vec![0u8; total];
        rx.read_exact(&mut received).expect("read_exact");
        assert_eq!(&received[0..4], b"!BIN");
        assert_eq!(&received[BLOCK..BLOCK + csd.len()], &csd);
        assert_eq!(&received[BLOCK + csd.len()..BLOCK + payload_len], &idr);
        assert!(received[BLOCK + payload_len..].iter().all(|&b| b == 0));
    }

    #[test]
    fn protocol_bin_handshake_and_touch() {
        let mut eng = ProtocolEngine::new(PhoneDeviceInfo::default());

        // Simular solicitud OLD_CMD_VERSION con pantalla 800x480
        let mut ver = vec![0u8; BLOCK];
        ver[0..4].copy_from_slice(b"!BIN");
        ver[4..8].copy_from_slice(&OLD_DT_CONTROL.to_be_bytes());
        ver[8..12].copy_from_slice(&(BLOCK as i32).to_be_bytes());
        ver[28..32].copy_from_slice(&OLD_ACTION_REQUEST.to_be_bytes());
        ver[68..72].copy_from_slice(&OLD_CMD_VERSION.to_be_bytes());
        ver[128..132].copy_from_slice(&800i32.to_be_bytes());
        ver[132..136].copy_from_slice(&480i32.to_be_bytes());

        let s1 = eng.feed_chunk(&ver);
        assert_eq!(eng.proto, Proto::BinOld);
        assert_eq!(eng.car_width, 800);
        assert_eq!(eng.car_height, 480);
        assert_eq!(s1.actions.len(), 2); // reply + upgradeStatus

        // Simular PLAY_STATUS=1
        let mut play = vec![0u8; BLOCK];
        play[0..4].copy_from_slice(b"!BIN");
        play[4..8].copy_from_slice(&OLD_DT_CONTROL.to_be_bytes());
        play[8..12].copy_from_slice(&(BLOCK as i32).to_be_bytes());
        play[28..32].copy_from_slice(&OLD_ACTION_REQUEST.to_be_bytes());
        play[68..72].copy_from_slice(&OLD_CMD_PLAY_STATUS.to_be_bytes());
        play[72..76].copy_from_slice(&1i32.to_be_bytes());

        let s2 = eng.feed_chunk(&play);
        assert!(eng.video_running);
        assert!(s2.events.iter().any(|e| matches!(e, EngineEvent::Active { dialect: "!BIN", .. })));

        // Simular toque DOWN (x=400, y=240)
        let mut touch = vec![0u8; BLOCK];
        touch[0..4].copy_from_slice(b"!BIN");
        touch[4..8].copy_from_slice(&OLD_DT_TOUCH.to_be_bytes());
        touch[8..12].copy_from_slice(&(BLOCK as i32).to_be_bytes());
        touch[66..68].copy_from_slice(&i16::MIN.to_be_bytes());
        touch[68..70].copy_from_slice(&400i16.to_be_bytes());
        touch[70..72].copy_from_slice(&240i16.to_be_bytes());

        let s3 = eng.feed_chunk(&touch);
        assert!(s3.events.contains(&EngineEvent::Touch {
            action: TouchAction::Down,
            pointer_id: 0,
            x: 400,
            y: 240,
        }));
    }

    #[test]
    fn parse_a6a6_rejects_overflow_lengths_without_panic() {
        let mut body = b"A6A6000000002401A01B01ffffffff".to_vec();
        let c = crc16(&body);
        body.extend_from_slice(format!("{c:04x}").as_bytes());
        assert!(parse_a6a6(&body).is_none());
    }

    #[test]
    fn json_field_ignores_value_occurrences_and_finds_real_key() {
        let json = r#"{"Note":"Width","PARA":{"Width":1280,"Height":720}}"#;
        assert_eq!(json_field(json, "Width").as_deref(), Some("1280"));
        assert_eq!(json_field(json, "Height").as_deref(), Some("720"));
    }

    #[test]
    fn native_session_closes_once_on_remote_eof_and_rejects_video_after_stop() {
        use super::io::{EventSink, NativeSession};
        use std::sync::atomic::{AtomicUsize, Ordering};
        use std::sync::Arc;
        use std::time::Duration;

        struct CountSink {
            closed: AtomicUsize,
        }
        impl EventSink for CountSink {
            fn on_event(&self, _event: EngineEvent) {}
            fn on_closed(&self, _reason: &str) {
                self.closed.fetch_add(1, Ordering::SeqCst);
            }
        }

        let (peer, local) = UnixStream::pair().expect("socketpair");
        let sink = Arc::new(CountSink {
            closed: AtomicUsize::new(0),
        });
        let session = NativeSession::start(
            local.as_raw_fd(),
            PhoneDeviceInfo::default(),
            Proto::Unknown,
            Arc::clone(&sink) as Arc<dyn EventSink>,
        );
        // Cerrar el extremo remoto debe provocar EOF y exactamente 1 notificación on_closed.
        drop(peer);
        for _ in 0..40 {
            if sink.closed.load(Ordering::SeqCst) > 0 {
                break;
            }
            std::thread::sleep(Duration::from_millis(25));
        }
        assert_eq!(sink.closed.load(Ordering::SeqCst), 1);
        session.stop();
        assert!(session.send_video_zero_copy(None, &[0, 0, 0, 1, 0x65]).is_err());
        drop(local);
    }
}
