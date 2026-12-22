//! Motor nativo del protocolo Neusoft QDLink (`!BIN` + `A6A6` y `5A5A` + JSON).
//!
//! Diseñado para cero asignaciones en el envío de video (las cabeceras se escriben
//! en buffers de pila `[u8; 512]` / `[u8; 48]` y se envían con `writev`).

pub const BLOCK: usize = 512;
pub const MAX_PACKET: usize = 8 * 1024 * 1024;
pub const PHONE_APP_ID: &str = "QDRIVE_ASSISTANT";

pub const OLD_DT_CONTROL: i32 = 0;
pub const OLD_DT_SCREEN: i32 = 1;
pub const OLD_DT_HU_MSG: i32 = 3;
pub const OLD_DT_TOUCH: i32 = 10;
pub const OLD_DT_SPEECH: i32 = 12;

pub const OLD_ACTION_REQUEST: i32 = 1;
pub const OLD_CMD_APP_STATUS: i32 = 1;
pub const OLD_CMD_VERSION: i32 = 3;
pub const OLD_CMD_LAND_MODE: i32 = 5;
pub const OLD_CMD_HEARTBEAT: i32 = 10;
pub const OLD_CMD_PLAY_STATUS: i32 = 12;
pub const OLD_CMD_UPGRADE: i32 = 13;
pub const OLD_CMD_MIRROR_SUPPORT: i32 = 16;
pub const OLD_CMD_KEY_FRAME: i32 = 17;
pub const OLD_SCREEN_ACTION_ARGS: i32 = 18;

pub const NEW_HEADER: usize = 16;
pub const NEW_VIDEO_EXT: usize = 32;
pub const NEW_VIDEO_HEADER: usize = NEW_HEADER + NEW_VIDEO_EXT;
pub const NEW_TYPE_CMD: u8 = 0;
pub const NEW_TYPE_VIDEO: u8 = 1;
pub const NEW_TYPE_TOUCH: u8 = 2;
pub const NEW_TYPE_APP: u8 = 13;
pub const NEW_FORMAT_JSON: u8 = 1;
pub const NEW_FORMAT_VIDEO: u8 = 2;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Proto {
    Unknown = 0,
    BinOld = 1,
    Json5a5a = 2,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TouchAction {
    Down = 0,
    Move = 1,
    Up = 2,
    Cancel = 3,
}

#[derive(Debug, Clone)]
pub struct PhoneDeviceInfo {
    pub sdk_int: i32,
    pub phone_long: i32,
    pub phone_short: i32,
    pub brand: String,
    pub model: String,
    pub uuid: String,
    pub bt_address: String,
}

impl Default for PhoneDeviceInfo {
    fn default() -> Self {
        Self {
            sdk_int: 34,
            phone_long: 2400,
            phone_short: 1080,
            brand: "Android".to_string(),
            model: "Phone".to_string(),
            uuid: "00000000-0000-0000-0000-000000000001".to_string(),
            bt_address: "00:00:00:00:00:00".to_string(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PhoneDisplayGeometry {
    pub phone_long: i32,
    pub phone_short: i32,
    pub in_app_width: i32,
    pub in_app_height: i32,
    pub out_app_width: i32,
    pub out_app_height: i32,
}

impl PhoneDisplayGeometry {
    pub fn compute(phone_long: i32, phone_short: i32, car_w: i32, car_h: i32) -> Self {
        let in_w = even(car_w.max(320));
        let in_h = even(car_h.max(240));
        if car_w <= car_h {
            return Self {
                phone_long,
                phone_short,
                in_app_width: in_w,
                in_app_height: in_h,
                out_app_width: in_w,
                out_app_height: in_h,
            };
        }
        let car_ratio = car_w as f32 / car_h as f32;
        let phone_ratio = phone_long as f32 / phone_short.max(1) as f32;
        let (out_w, out_h) = if car_ratio > phone_ratio {
            ((in_h as f32 * phone_ratio) as i32, in_h)
        } else {
            (in_w, (in_w as f32 / phone_ratio) as i32)
        };
        Self {
            phone_long,
            phone_short,
            in_app_width: in_w,
            in_app_height: in_h,
            out_app_width: even(out_w),
            out_app_height: even(out_h),
        }
    }
}

#[inline]
pub fn even(v: i32) -> i32 {
    if v % 2 != 0 { v + 1 } else { v }
}

#[inline]
pub fn padded512(size: usize) -> usize {
    let rem = size % BLOCK;
    if rem == 0 { size } else { size + BLOCK - rem }
}

#[derive(Debug, Clone)]
pub struct VideoParams {
    pub width: i32,
    pub height: i32,
    pub angle: i32,
    pub orientation: i32,
    pub encoding_type: i32,
    pub frame_rate: i32,
    pub bit_rate: i32,
    pub frame_interval: i32,
    pub app_capture: i32,
    pub phone_width: i32,
    pub phone_height: i32,
    pub frame_width: i32,
    pub frame_height: i32,
}

impl Default for VideoParams {
    fn default() -> Self {
        Self {
            width: 800,
            height: 480,
            angle: 90,
            orientation: 1,
            encoding_type: 3,
            frame_rate: 24,
            bit_rate: 0,
            frame_interval: 4,
            app_capture: 1,
            phone_width: 2400,
            phone_height: 1080,
            frame_width: 0,
            frame_height: 0,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EngineEvent {
    Handshaking { dialect: &'static str },
    Active {
        dialect: &'static str,
        width: i32,
        height: i32,
        fps: i32,
        car_width: i32,
        car_height: i32,
    },
    Touch {
        action: TouchAction,
        pointer_id: i32,
        x: i32,
        y: i32,
    },
    KeyFrameRequest,
    VideoControl { enabled: bool },
    Info(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OutboundAction {
    SendNow(Vec<u8>),
    SendDelayed { delay_ms: u64, payload: Vec<u8> },
    StartLegalTimer(Vec<u8>),
}

#[derive(Debug, Default)]
pub struct StepOutput {
    pub events: Vec<EngineEvent>,
    pub actions: Vec<OutboundAction>,
}

/// Máquina de estados pura de Neusoft QDLink (sin I/O bloqueante, 100% testeable).
pub struct ProtocolEngine {
    pub device: PhoneDeviceInfo,
    pub proto: Proto,
    pub car_width: i32,
    pub car_height: i32,
    pub video: VideoParams,
    pub video_running: bool,
    screen_req: Option<[u8; BLOCK]>,
    geometry: Option<PhoneDisplayGeometry>,
    buf: Vec<u8>,
    heartbeats_rx: u64,
    new_legal_watch: bool,
}

impl ProtocolEngine {
    pub fn new(device: PhoneDeviceInfo) -> Self {
        Self {
            device,
            proto: Proto::Unknown,
            car_width: 800,
            car_height: 480,
            video: VideoParams::default(),
            video_running: false,
            screen_req: None,
            geometry: None,
            buf: Vec::with_capacity(16 * 1024),
            heartbeats_rx: 0,
            new_legal_watch: false,
        }
    }

    pub fn update_encoded_frame_size(&mut self, width: i32, height: i32) {
        self.video.frame_width = width;
        self.video.frame_height = height;
    }

    /// Alimenta un chunk recibido desde USB/TCP y procesa todas las tramas completas.
    pub fn feed_chunk(&mut self, chunk: &[u8]) -> StepOutput {
        self.buf.extend_from_slice(chunk);
        let mut out = StepOutput::default();
        self.parse_buffer(&mut out);
        out
    }

    /// Llena una cabecera de video `!BIN` (512 bytes) directamente en pila sin asignaciones.
    /// Devuelve `(total_padded_bytes, padding_zeros_needed)`.
    pub fn fill_old_video_header(&self, payload_len: usize, header_out: &mut [u8; BLOCK]) -> (usize, usize) {
        let total = padded512(BLOCK + payload_len);
        let pad = total - (BLOCK + payload_len);
        if let Some(req) = &self.screen_req {
            header_out.copy_from_slice(req);
        } else {
            header_out.fill(0);
            apply_old_screen_defaults(header_out);
        }
        if i32_be(header_out, 12) == 0 {
            header_out[0..4].copy_from_slice(b"!BIN");
            put_i32_be(header_out, 4, OLD_DT_SCREEN);
            put_i32_be(header_out, 12, BLOCK as i32);
            put_i32_be(header_out, 16, 64);
            put_i32_be(header_out, 20, 28);
            put_i32_be(header_out, 24, 88);
        }
        let fw = if self.video.frame_width > 0 { self.video.frame_width } else { self.video.width };
        let fh = if self.video.frame_height > 0 { self.video.frame_height } else { self.video.height };
        put_i32_be(header_out, 8, total as i32);
        put_i32_be(header_out, 92, payload_len as i32);
        put_i32_be(header_out, 100, self.video.phone_width);
        put_i32_be(header_out, 104, self.video.phone_height);
        put_i32_be(header_out, 116, fw);
        put_i32_be(header_out, 120, fh);
        put_i32_be(header_out, 132, 3);
        put_i32_be(header_out, 136, self.video.angle);
        put_i32_be(header_out, 140, self.video.orientation);
        put_i32_be(header_out, 148, 1920);
        put_i32_be(header_out, 152, 1080);
        put_i32_be(header_out, 204, self.video.app_capture);
        (total, pad)
    }

    /// Llena una cabecera de video `5A5A` (48 bytes) directamente en pila sin asignaciones.
    /// Devuelve `(total_padded_bytes, padding_zeros_needed)`.
    pub fn fill_new_video_header(&self, payload_len: usize, header_out: &mut [u8; NEW_VIDEO_HEADER]) -> (usize, usize) {
        header_out.fill(0);
        let unpadded = NEW_VIDEO_HEADER + payload_len;
        let total_padded = padded512(unpadded);
        let pad = total_padded - unpadded;
        put_new_header(header_out, unpadded as i32, NEW_VIDEO_EXT as u16, NEW_TYPE_VIDEO, NEW_FORMAT_VIDEO);

        let fw = if self.video.frame_width > 0 { self.video.frame_width } else { self.video.width };
        let fh = if self.video.frame_height > 0 { self.video.frame_height } else { self.video.height };
        let ext = &mut header_out[NEW_HEADER..NEW_VIDEO_HEADER];
        put_u16_be(ext, 0, NEW_VIDEO_EXT as u16);
        ext[2] = 1;
        ext[3] = 0;
        put_i32_be(ext, 4, fw);
        put_i32_be(ext, 8, fh);
        put_u16_be(ext, 12, self.video.angle as u16);
        ext[14] = self.video.orientation as u8;
        ext[15] = self.video.encoding_type as u8;
        put_i32_be(ext, 16, self.video.frame_rate);
        put_i32_be(ext, 20, self.video.bit_rate);
        put_i32_be(ext, 24, self.video.frame_interval);
        ext[28] = self.video.app_capture as u8;
        (total_padded, pad)
    }

    fn parse_buffer(&mut self, out: &mut StepOutput) {
        loop {
            let start = find_magic(&self.buf);
            match start {
                None => {
                    let keep = self.buf.len().min(3);
                    let skip = self.buf.len() - keep;
                    if skip > 0 {
                        self.buf.drain(..skip);
                    }
                    return;
                }
                Some(s) if s > 0 => {
                    self.buf.drain(..s);
                }
                Some(_) => {}
            }
            if self.buf.len() < 16 {
                return;
            }
            if self.buf[0] == b'5' {
                let total = i32_be(&self.buf, 4);
                if total < NEW_HEADER as i32 || total as usize > MAX_PACKET {
                    out.events.push(EngineEvent::Info(format!("← radio: paquete 5A5A inválido ({total})")));
                    self.buf.drain(..4);
                    continue;
                }
                let total_u = total as usize;
                if self.buf.len() < total_u {
                    return;
                }
                let pkt: Vec<u8> = self.buf.drain(..total_u).collect();
                self.set_proto(Proto::Json5a5a, out);
                self.handle_new(&pkt, out);
            } else {
                let raw_total = i32_be(&self.buf, 8);
                let total_u = if raw_total < BLOCK as i32 || raw_total as usize > MAX_PACKET {
                    BLOCK
                } else {
                    raw_total as usize
                };
                if self.buf.len() < total_u {
                    return;
                }
                let pkt: Vec<u8> = self.buf.drain(..total_u).collect();
                self.set_proto(Proto::BinOld, out);
                self.handle_old(&pkt, out);
            }
        }
    }

    fn set_proto(&mut self, p: Proto, out: &mut StepOutput) {
        if self.proto == p {
            return;
        }
        self.proto = p;
        let label = if p == Proto::Json5a5a { "5A5A+JSON" } else { "!BIN" };
        out.events.push(EngineEvent::Handshaking { dialect: label });
        out.events.push(EngineEvent::Info(format!("✔ protocolo detectado (Rust): {label}")));
    }

    // ==================== PROTOCOLO !BIN ====================

    fn handle_old(&mut self, pkt: &[u8], out: &mut StepOutput) {
        if pkt.len() < 76 {
            return;
        }
        let data_type = i32_be(pkt, 4);
        let action = i32_be(pkt, 28);
        match data_type {
            OLD_DT_CONTROL => {
                let cmd = i32_be(pkt, 68);
                let value = i32_be(pkt, 72);
                if cmd == OLD_CMD_HEARTBEAT {
                    self.heartbeats_rx += 1;
                    if value == 1 {
                        out.actions.push(OutboundAction::SendNow(build_old_reply(pkt, true, &[1])));
                    }
                    return;
                }
                if cmd == OLD_CMD_KEY_FRAME && action == OLD_ACTION_REQUEST {
                    out.events.push(EngineEvent::KeyFrameRequest);
                    return;
                }
                if action != OLD_ACTION_REQUEST {
                    return;
                }
                self.on_old_command(pkt, cmd, value, out);
            }
            OLD_DT_SCREEN => self.on_old_screen(pkt, action, out),
            OLD_DT_TOUCH => {
                let act = i16_be(pkt, 66);
                let x = i16_be(pkt, 68) as i32;
                let y = i16_be(pkt, 70) as i32;
                let touch_action = if act == i16::MIN {
                    TouchAction::Down
                } else if act == i16::MIN + 1 {
                    TouchAction::Move
                } else {
                    TouchAction::Up
                };
                let finger_id = if pkt.len() >= 76 && i16_be(pkt, 72) == 1 {
                    (i16_be(pkt, 74) as u16) as i32
                } else {
                    0
                };
                out.events.push(EngineEvent::Touch {
                    action: touch_action,
                    pointer_id: finger_id,
                    x,
                    y,
                });
            }
            OLD_DT_HU_MSG => self.on_old_app_packet(pkt, action, out),
            _ => {}
        }
    }

    fn on_old_command(&mut self, pkt: &[u8], cmd: i32, value: i32, out: &mut StepOutput) {
        match cmd {
            OLD_CMD_VERSION => {
                let w = if pkt.len() >= 136 { i32_be(pkt, 128) } else { 800 };
                let h = if pkt.len() >= 136 { i32_be(pkt, 132) } else { 480 };
                self.car_width = if w > 0 { w } else { 800 };
                self.car_height = if h > 0 { h } else { 480 };
                let geom = PhoneDisplayGeometry::compute(
                    self.device.phone_long,
                    self.device.phone_short,
                    self.car_width,
                    self.car_height,
                );
                self.geometry = Some(geom);
                out.events.push(EngineEvent::Info(format!(
                    "✔ radio !BIN pantalla {}×{}",
                    self.car_width, self.car_height
                )));
                out.actions.push(OutboundAction::SendNow(build_old_reply(
                    pkt,
                    false,
                    &[
                        self.device.sdk_int,
                        geom.phone_long,
                        geom.phone_short,
                        geom.out_app_width,
                        geom.out_app_height,
                    ],
                )));
                out.actions.push(OutboundAction::SendNow(build_old_upgrade_status()));
            }
            OLD_CMD_LAND_MODE => {
                out.actions.push(OutboundAction::SendNow(build_old_reply(pkt, true, &[value, 2])));
            }
            OLD_CMD_MIRROR_SUPPORT => {
                let reply = build_old_reply(pkt, false, &[1]);
                out.actions.push(OutboundAction::SendDelayed {
                    delay_ms: 300,
                    payload: build_old_app_packet(&create_a6a6(PHONE_APP_ID, "phoneready", &[])),
                });
                out.actions.push(OutboundAction::SendDelayed {
                    delay_ms: 600,
                    payload: build_old_app_packet(&create_a6a6(PHONE_APP_ID, "phonereadynew", &[])),
                });
                out.actions.push(OutboundAction::SendDelayed {
                    delay_ms: 1000,
                    payload: reply,
                });
            }
            OLD_CMD_PLAY_STATUS => {
                if value == 1 {
                    self.activate_video(out);
                } else {
                    self.deactivate_video(out);
                }
            }
            _ => {}
        }
    }

    fn on_old_screen(&mut self, pkt: &[u8], action: i32, out: &mut StepOutput) {
        if action == OLD_SCREEN_ACTION_ARGS {
            if pkt.len() >= 76 {
                let fps = i32_be(pkt, 64);
                let br = i32_be(pkt, 68);
                let iv = i32_be(pkt, 72);
                if fps > 0 { self.video.frame_rate = fps; }
                if br > 0 { self.video.bit_rate = br; }
                if iv > 0 { self.video.frame_interval = iv; }
            }
            return;
        }
        let mut req = [0u8; BLOCK];
        let n = pkt.len().min(BLOCK);
        req[..n].copy_from_slice(&pkt[..n]);
        apply_old_screen_defaults(&mut req);
        self.screen_req = Some(req);

        let w = i32_be(&req, 64);
        let h = i32_be(&req, 68);
        let enc = i32_be(&req, 80);
        let fps = i32_be(&req, 180);
        let br = i32_be(&req, 184);
        let iv = i32_be(&req, 188);
        self.video.width = if w > 0 { w } else { self.car_width };
        self.video.height = if h > 0 { h } else { self.car_height };
        self.video.encoding_type = if enc > 0 { enc } else { 3 };
        self.video.frame_rate = if fps > 0 { fps } else { 24 };
        self.video.bit_rate = if br > 0 { br } else { self.video.width * self.video.height * 3 };
        self.video.frame_interval = if iv > 0 { iv } else { 4 };
        out.actions.push(OutboundAction::SendNow(build_old_speech_args()));
    }

    fn on_old_app_packet(&mut self, pkt: &[u8], action: i32, out: &mut StepOutput) {
        if action != OLD_ACTION_REQUEST || pkt.len() < BLOCK {
            return;
        }
        let size = i32_be(pkt, 64);
        if size <= 0 || BLOCK + size as usize > pkt.len() {
            return;
        }
        let Some(msg) = parse_a6a6(&pkt[BLOCK..BLOCK + size as usize]) else {
            return;
        };
        match msg.logic_id.as_str() {
            "BTADDRESS" => {
                let u = a6_unit_string(&self.device.bt_address);
                out.actions.push(OutboundAction::SendNow(build_old_app_packet(&create_a6a6(
                    PHONE_APP_ID,
                    "BTADDRESS",
                    &[u.as_str()],
                ))));
            }
            "HUINFO" => {
                let raw = msg.data.first().map(String::as_str).unwrap_or("");
                let legal = raw.contains("\"legal_app_watch\":1") || raw.contains("\\\"legal_app_watch\\\":1");
                out.actions.push(OutboundAction::SendDelayed {
                    delay_ms: 500,
                    payload: build_old_app_packet(&create_a6a6(PHONE_APP_ID, "phoneinitok", &[])),
                });
                let u1 = a6_unit_int(1);
                out.actions.push(OutboundAction::SendDelayed {
                    delay_ms: 500,
                    payload: build_old_app_packet(&create_a6a6(PHONE_APP_ID, "NEEDUPGRADE", &[u1.as_str()])),
                });
                if legal {
                    let legal_pkt = build_old_app_packet(&create_a6a6(PHONE_APP_ID, "LEGAL_APP_ON", &[u1.as_str()]));
                    out.actions.push(OutboundAction::StartLegalTimer(legal_pkt));
                }
            }
            "CARBTADDRESS" => {
                out.actions.push(OutboundAction::SendNow(build_old_app_packet(&create_a6a6(
                    PHONE_APP_ID,
                    "COMPARE_OK",
                    &[],
                ))));
            }
            "BT_AUTO_CONNECTED" => {
                let t = a6_tuple("(is)", &[a6_unit_int(2), a6_unit_string("")]);
                out.actions.push(OutboundAction::SendNow(build_old_app_packet(&create_a6a6(
                    PHONE_APP_ID,
                    "BT_AUTO_CONNECTED",
                    &[t.as_str()],
                ))));
            }
            "ASSISTANT-04" => {
                let ver = msg.data.first().and_then(|s| json_field(s, "V")).unwrap_or_default();
                let t = a6_tuple("(sss)", &[a6_unit_string(&ver), a6_unit_string(""), a6_unit_string("")]);
                out.actions.push(OutboundAction::SendNow(build_old_app_packet(&create_a6a6(
                    PHONE_APP_ID,
                    "SUBAPP_PKGMD5",
                    &[t.as_str()],
                ))));
            }
            _ => {}
        }
    }

    // ==================== PROTOCOLO 5A5A + JSON ====================

    fn handle_new(&mut self, pkt: &[u8], out: &mut StepOutput) {
        if pkt.len() < NEW_HEADER {
            return;
        }
        let ext = u16_be(pkt, 8) as usize;
        let msg_type = pkt[10];
        let fmt = pkt[13];
        let body_off = NEW_HEADER + ext;
        if body_off > pkt.len() {
            return;
        }
        let body = &pkt[body_off..];
        match msg_type {
            NEW_TYPE_CMD if fmt == NEW_FORMAT_JSON => {
                if let Ok(json) = std::str::from_utf8(body) {
                    self.on_new_command(json.trim(), out);
                }
            }
            NEW_TYPE_TOUCH => self.on_new_touch(body, out),
            _ => {}
        }
    }

    fn on_new_command(&mut self, json: &str, out: &mut StepOutput) {
        let Some(cmd) = json_field(json, "CMD") else {
            return;
        };
        if cmd == "HEARTBEAT" {
            self.heartbeats_rx += 1;
            return;
        }
        match cmd.as_str() {
            "CAR_INFO" => {
                let w = json_field_i32(json, "CarWidth").unwrap_or(800);
                let h = json_field_i32(json, "CarHeight").unwrap_or(480);
                self.car_width = if w > 0 { w } else { 800 };
                self.car_height = if h > 0 { h } else { 480 };
                let geom = PhoneDisplayGeometry::compute(
                    self.device.phone_long,
                    self.device.phone_short,
                    self.car_width,
                    self.car_height,
                );
                self.geometry = Some(geom);
                let mirror_req = json_field_i32(json, "MirrorTypeReq").unwrap_or(0);
                self.new_legal_watch = json_field_i32(json, "legal_app_watch") == Some(1);

                let phone_info = format!(
                    r#"{{"CMD":"PHONE_INFO","PARA":{{"PhoneWidth":{},"PhoneHeight":{},"MirrorWidth":{},"MirrorHeight":{},"PhoneWidthInApp":{},"PhoneHeightInApp":{},"MirrorWidthInApp":{},"MirrorHeightInApp":{},"MirrorTypeSupport":{},"PhoneBrand":"{}","PhoneModel":"{}","PhoneName":"{}","PhoneUUID":"{}","PhoneSystemTime":0,"Platform":0,"PlatformVersion":"{}","Version":"1.9.7","PhoneFeature":{{"PassistMobileNum":""}}}}}}"#,
                    geom.phone_long,
                    geom.phone_short,
                    geom.out_app_width,
                    geom.out_app_height,
                    self.car_width,
                    self.car_height,
                    self.car_width,
                    self.car_height,
                    mirror_req,
                    esc_json(&self.device.brand),
                    esc_json(&self.device.model),
                    esc_json(&self.device.model),
                    esc_json(&self.device.uuid),
                    self.device.sdk_int,
                );
                out.actions.push(OutboundAction::SendNow(build_new_json_packet(NEW_TYPE_CMD, &phone_info)));
                out.actions.push(OutboundAction::SendNow(build_new_json_packet(
                    NEW_TYPE_CMD,
                    r#"{"CMD":"UPDATE_NOTIFY","PARA":{"UpdateStatus":5}}"#,
                )));
                out.actions.push(OutboundAction::SendNow(build_new_json_packet(
                    NEW_TYPE_CMD,
                    r#"{"CMD":"HEARTBEAT"}"#,
                )));
            }
            "VIDEO_SUP_REQ" => {
                out.actions.push(OutboundAction::SendNow(build_new_json_packet(
                    NEW_TYPE_CMD,
                    r#"{"CMD":"VIDEO_SUP_RSP","PARA":{"VideoFormat":3,"VideoSupport":1}}"#,
                )));
                if self.new_legal_watch {
                    let pkt = build_new_json_packet(
                        NEW_TYPE_APP,
                        r#"{"AppID":"Mirror","FunctionID":"WhitelistAppOn","Para":{"WhitelistAppOn":1}}"#,
                    );
                    out.actions.push(OutboundAction::StartLegalTimer(pkt));
                }
            }
            "VIDEO_ARGS" => {
                self.video.width = json_field_i32(json, "Width").filter(|&v| v > 0).unwrap_or(self.car_width);
                self.video.height = json_field_i32(json, "Height").filter(|&v| v > 0).unwrap_or(self.car_height);
                self.video.encoding_type = json_field_i32(json, "EncodingType").unwrap_or(3);
                self.video.frame_rate = json_field_i32(json, "FrameRate").filter(|&v| v > 0).unwrap_or(24);
                self.video.bit_rate = json_field_i32(json, "BitRate").unwrap_or(0);
                self.video.frame_interval = json_field_i32(json, "FrameInterval").filter(|&v| v > 0).unwrap_or(4);
                out.actions.push(OutboundAction::SendNow(build_new_json_packet(
                    NEW_TYPE_CMD,
                    r#"{"CMD":"SPEECH_ARGS","PARA":{"EncodingType":1,"SampleRate":16000,"ChannelConfig":1,"AudioFormat":16}}"#,
                )));
            }
            "VIDEO_CTRL" => {
                if json_field_i32(json, "PlayStatus") == Some(1) {
                    self.activate_video(out);
                } else {
                    self.deactivate_video(out);
                }
            }
            "KEY_FRAME_REQ" => out.events.push(EngineEvent::KeyFrameRequest),
            "LAND_MODE_REQ" => {
                let ori = json_field_i32(json, "Orientation").unwrap_or(0);
                let rsp = format!(
                    r#"{{"CMD":"LAND_MODE_RSP","PARA":{{"Orientation":{ori},"Authority":2,"StatusArg":0}}}}"#
                );
                out.actions.push(OutboundAction::SendNow(build_new_json_packet(NEW_TYPE_CMD, &rsp)));
            }
            "DISCONNECT_REQ" => self.deactivate_video(out),
            _ => {}
        }
    }

    fn on_new_touch(&self, body: &[u8], out: &mut StepOutput) {
        if body.len() < 5 {
            return;
        }
        let count = body[4] as usize;
        if body.len() - 5 < count * 10 {
            return;
        }
        let mut p = 5;
        for _ in 0..count {
            let id = body[p] as i32;
            let finger_action = body[p + 1] as i8;
            let x = f32::from_be_bytes([body[p + 2], body[p + 3], body[p + 4], body[p + 5]]);
            let y = f32::from_be_bytes([body[p + 6], body[p + 7], body[p + 8], body[p + 9]]);
            p += 10;
            if !x.is_finite() || !y.is_finite() {
                return;
            }
            let action = match finger_action {
                1 => TouchAction::Down,
                2 => TouchAction::Up,
                3 => TouchAction::Move,
                _ => TouchAction::Cancel,
            };
            out.events.push(EngineEvent::Touch {
                action,
                pointer_id: id,
                x: x as i32,
                y: y as i32,
            });
        }
    }

    fn activate_video(&mut self, out: &mut StepOutput) {
        if self.video.width <= 0 || self.video.height <= 0 {
            self.video.width = self.car_width;
            self.video.height = self.car_height;
        }
        let geom = self.geometry.unwrap_or_else(|| {
            PhoneDisplayGeometry::compute(
                self.device.phone_long,
                self.device.phone_short,
                self.car_width,
                self.car_height,
            )
        });
        self.geometry = Some(geom);
        self.video.orientation = 1;
        self.video.angle = 90;
        self.video.app_capture = 1;
        self.video.phone_width = geom.phone_long;
        self.video.phone_height = geom.phone_short;
        if self.video.frame_rate <= 0 { self.video.frame_rate = 24; }
        if self.video.bit_rate <= 0 {
            self.video.bit_rate = self
                .video
                .width
                .saturating_mul(self.video.height)
                .saturating_mul(3);
        }
        if self.video.frame_interval <= 0 { self.video.frame_interval = 4; }
        self.video_running = true;

        let dialect = if self.proto == Proto::Json5a5a { "5A5A+JSON" } else { "!BIN" };
        out.events.push(EngineEvent::Active {
            dialect,
            width: self.video.width,
            height: self.video.height,
            fps: self.video.frame_rate,
            car_width: self.car_width,
            car_height: self.car_height,
        });
        out.events.push(EngineEvent::VideoControl { enabled: true });
    }

    fn deactivate_video(&mut self, out: &mut StepOutput) {
        self.video_running = false;
        out.events.push(EngineEvent::VideoControl { enabled: false });
    }
}

// ==================== CONSTRUCTORES DE PAQUETES ====================

fn fresh_old(data_type: i32, total: i32, req: i32, rsp: i32, action: i32) -> Vec<u8> {
    let mut b = vec![0u8; BLOCK];
    b[0..4].copy_from_slice(b"!BIN");
    put_i32_be(&mut b, 4, data_type);
    put_i32_be(&mut b, 8, total);
    put_i32_be(&mut b, 12, BLOCK as i32);
    put_i32_be(&mut b, 16, 64);
    put_i32_be(&mut b, 20, req);
    put_i32_be(&mut b, 24, rsp);
    put_i32_be(&mut b, 28, action);
    for i in 0..32 {
        b[32 + i] = (i + 32) as u8;
    }
    b
}

pub fn build_old_app_status(sdk: i32) -> Vec<u8> {
    let mut b = fresh_old(OLD_DT_CONTROL, BLOCK as i32, 128, 128, 2);
    put_i32_be(&mut b, 64, 0);
    put_i32_be(&mut b, 68, OLD_CMD_APP_STATUS);
    put_i32_be(&mut b, 72, 1);
    put_i32_be(&mut b, 76, sdk);
    put_i32_be(&mut b, 80, 2);
    b
}

pub fn build_old_upgrade_status() -> Vec<u8> {
    let mut b = fresh_old(OLD_DT_CONTROL, BLOCK as i32, 128, 128, 2);
    put_i32_be(&mut b, 64, 0);
    put_i32_be(&mut b, 68, OLD_CMD_UPGRADE);
    put_i32_be(&mut b, 72, 5);
    b
}

pub fn build_old_speech_args() -> Vec<u8> {
    let mut b = fresh_old(OLD_DT_SPEECH, BLOCK as i32, 16, 16, 0);
    put_i32_be(&mut b, 64, 1);
    put_i32_be(&mut b, 68, 16000);
    put_i32_be(&mut b, 72, 1);
    put_i32_be(&mut b, 76, 16);
    b
}

pub fn build_old_reply(req: &[u8], copy_value: bool, response: &[i32]) -> Vec<u8> {
    let mut out = vec![0u8; BLOCK];
    let n = req.len().min(72);
    out[..n].copy_from_slice(&req[..n]);
    if copy_value && req.len() >= 76 {
        out[72..76].copy_from_slice(&req[72..76]);
    }
    for (idx, &v) in response.iter().enumerate() {
        put_i32_be(&mut out, 192 + idx * 4, v);
    }
    out
}

pub fn build_old_app_packet(message: &str) -> Vec<u8> {
    let data = message.as_bytes();
    let total = padded512(BLOCK + data.len());
    let mut out = vec![0u8; total];
    out[0..4].copy_from_slice(b"!BIN");
    put_i32_be(&mut out, 4, OLD_DT_HU_MSG);
    put_i32_be(&mut out, 8, total as i32);
    put_i32_be(&mut out, 12, BLOCK as i32);
    put_i32_be(&mut out, 16, 64);
    put_i32_be(&mut out, 20, 64);
    put_i32_be(&mut out, 24, 0);
    put_i32_be(&mut out, 28, 2);
    for i in 0..32 {
        out[32 + i] = (i + 32) as u8;
    }
    put_i32_be(&mut out, 64, data.len() as i32);
    put_i32_be(&mut out, 68, 0);
    out[BLOCK..BLOCK + data.len()].copy_from_slice(data);
    out
}

pub fn build_new_json_packet(msg_type: u8, json: &str) -> Vec<u8> {
    let payload = json.as_bytes();
    let total = NEW_HEADER + payload.len();
    let mut out = vec![0u8; padded512(total)];
    put_new_header(&mut out, total as i32, 0, msg_type, NEW_FORMAT_JSON);
    out[NEW_HEADER..total].copy_from_slice(payload);
    out
}

fn put_new_header(buf: &mut [u8], total: i32, ext: u16, msg_type: u8, fmt: u8) {
    buf[0..4].copy_from_slice(b"5A5A");
    put_i32_be(buf, 4, total);
    put_u16_be(buf, 8, ext);
    buf[10] = msg_type;
    buf[11] = 0;
    buf[12] = 0;
    buf[13] = fmt;
    buf[14] = 0;
    buf[15] = 0;
}

fn apply_old_screen_defaults(req: &mut [u8; BLOCK]) {
    let fps = {
        let v = i32_be(req, 180);
        if v == 0 { 24 } else { v }
    };
    let bit_rate = {
        let v = i32_be(req, 184);
        if v == 0 {
            i32_be(req, 116)
                .saturating_mul(i32_be(req, 120))
                .saturating_mul(3)
        } else {
            v
        }
    };
    let interval = {
        let v = i32_be(req, 188);
        if v == 0 { 4 } else { v }
    };
    put_i32_be(req, 180, fps);
    put_i32_be(req, 184, bit_rate);
    put_i32_be(req, 188, interval);
    put_i32_be(req, 192, fps);
    put_i32_be(req, 196, bit_rate);
    put_i32_be(req, 200, interval);
}

// ==================== CAPA A6A6 (CRC-16/CCITT) ====================

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct A6Message {
    pub app_id: String,
    pub logic_id: String,
    pub data: Vec<String>,
}

pub fn crc16(bytes: &[u8]) -> u16 {
    let mut crc: u16 = 0;
    for &byte in bytes {
        let mut mask: u8 = 0x80;
        while mask != 0 {
            crc = if (crc & 0x8000) != 0 { (crc << 1) ^ 0x1021 } else { crc << 1 };
            if (byte & mask) != 0 {
                crc ^= 0x1021;
            }
            mask >>= 1;
        }
    }
    crc
}

pub fn create_a6a6(app_id: &str, logic_id: &str, data: &[&str]) -> String {
    let app_len = app_id.len();
    let logic_len = logic_id.len();
    let mut total = app_len + 16 + 2 + logic_len + 2;
    for item in data {
        total += item.len() + 8;
    }
    let mut s = format!(
        "A6A6{:02x}{:08x}{:02x}{}{:02x}{}{:02x}",
        0u8,
        total + 4,
        app_len,
        app_id,
        logic_len,
        logic_id,
        data.len()
    );
    for item in data {
        s.push_str(&format!("{:08x}{}", item.len(), item));
    }
    let c = crc16(s.as_bytes());
    s.push_str(&format!("{:04x}", c));
    s
}

pub fn parse_a6a6(bytes: &[u8]) -> Option<A6Message> {
    if bytes.len() < 20 {
        return None;
    }
    let magic = std::str::from_utf8(&bytes[..4]).ok()?;
    if !magic.eq_ignore_ascii_case("A6A6") {
        return None;
    }
    let body_end = bytes.len() - 4;
    let expected_crc = u16::from_str_radix(std::str::from_utf8(&bytes[body_end..]).ok()?, 16).ok()?;
    if crc16(&bytes[..body_end]) != expected_crc {
        return None;
    }
    let body = &bytes[..body_end];
    let mut p = 14usize;
    let next = p.checked_add(2)?;
    let app_len = usize::from_str_radix(std::str::from_utf8(body.get(p..next)?).ok()?, 16).ok()?;
    p = next;
    let next = p.checked_add(app_len)?;
    let app_id = std::str::from_utf8(body.get(p..next)?).ok()?.to_string();
    p = next;
    let next = p.checked_add(2)?;
    let logic_len = usize::from_str_radix(std::str::from_utf8(body.get(p..next)?).ok()?, 16).ok()?;
    p = next;
    let next = p.checked_add(logic_len)?;
    let logic_id = std::str::from_utf8(body.get(p..next)?).ok()?.to_string();
    p = next;
    let next = p.checked_add(2)?;
    let count = usize::from_str_radix(std::str::from_utf8(body.get(p..next)?).ok()?, 16).ok()?;
    p = next;
    let mut data = Vec::with_capacity(count);
    for _ in 0..count {
        let next = p.checked_add(8)?;
        let dl = usize::from_str_radix(std::str::from_utf8(body.get(p..next)?).ok()?, 16).ok()?;
        p = next;
        let next = p.checked_add(dl)?;
        data.push(std::str::from_utf8(body.get(p..next)?).ok()?.to_string());
        p = next;
    }
    Some(A6Message { app_id, logic_id, data })
}

fn a6_unit_int(v: i32) -> String {
    format!(r#"{{"D":0,"T":"i","V":{v}}}"#)
}

fn a6_unit_string(v: &str) -> String {
    format!(r#"{{"D":0,"T":"s","V":"{}"}}"#, esc_json(v))
}

fn a6_tuple(fmt: &str, units: &[String]) -> String {
    format!(r#"{{"D":1,"T":"{}","V":[{}]}}"#, esc_json(fmt), units.join(","))
}

// ==================== UTILIDADES BINARIAS Y JSON LIGERO ====================

fn esc_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '\\' => out.push_str("\\\\"),
            '"' => out.push_str("\\\""),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            _ => out.push(c),
        }
    }
    out
}

/// Extractor ligero de campos JSON planos (sin dependencias externas).
pub fn json_field(json: &str, key: &str) -> Option<String> {
    let pattern = format!("\"{key}\"");
    let mut search_from = 0usize;
    while let Some(rel) = json[search_from..].find(&pattern) {
        let after_key = search_from + rel + pattern.len();
        let rest = json[after_key..].trim_start();
        if let Some(after_colon) = rest.strip_prefix(':') {
            let val = after_colon.trim_start();
            if let Some(stripped) = val.strip_prefix('"') {
                let mut out = String::new();
                let mut escaped = false;
                for ch in stripped.chars() {
                    if escaped {
                        out.push(ch);
                        escaped = false;
                    } else if ch == '\\' {
                        escaped = true;
                    } else if ch == '"' {
                        return Some(out);
                    } else {
                        out.push(ch);
                    }
                }
                return None;
            } else {
                let end = val
                    .find(|c: char| matches!(c, ',' | '}' | ']' | ' ' | '\t' | '\r' | '\n'))
                    .unwrap_or(val.len());
                let token = &val[..end];
                return if token.is_empty() { None } else { Some(token.to_string()) };
            }
        }
        search_from = after_key;
    }
    None
}

fn json_field_i32(json: &str, key: &str) -> Option<i32> {
    json_field(json, key)?.parse::<i32>().ok()
}

fn find_magic(b: &[u8]) -> Option<usize> {
    if b.len() < 4 {
        return None;
    }
    b.windows(4).position(|w| w == b"!BIN" || w == b"5A5A")
}

#[inline]
fn i32_be(b: &[u8], off: usize) -> i32 {
    i32::from_be_bytes([b[off], b[off + 1], b[off + 2], b[off + 3]])
}

#[inline]
fn i16_be(b: &[u8], off: usize) -> i16 {
    i16::from_be_bytes([b[off], b[off + 1]])
}

#[inline]
fn u16_be(b: &[u8], off: usize) -> u16 {
    u16::from_be_bytes([b[off], b[off + 1]])
}

#[inline]
fn put_i32_be(b: &mut [u8], off: usize, v: i32) {
    b[off..off + 4].copy_from_slice(&v.to_be_bytes());
}

#[inline]
fn put_u16_be(b: &mut [u8], off: usize, v: u16) {
    b[off..off + 2].copy_from_slice(&v.to_be_bytes());
}
