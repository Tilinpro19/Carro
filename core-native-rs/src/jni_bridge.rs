//! Puente JNI para Android (`--features android`).
//!
//! Recibe el `fd` del `UsbAccessory` desde Kotlin y los frames H.264 mediante
//! `DirectByteBuffer` (`get_direct_buffer_address`) para enviar con `writev` sin copias.

#![cfg(feature = "android")]

use std::sync::Arc;

use jni::objects::{GlobalRef, JByteArray, JByteBuffer, JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jlong};
use jni::{JNIEnv, JavaVM};

use crate::io::{EventSink, NativeSession};
use crate::protocol::{EngineEvent, PhoneDeviceInfo, Proto};

struct JniEventSink {
    vm: JavaVM,
    callback: GlobalRef,
}

impl EventSink for JniEventSink {
    fn on_event(&self, event: EngineEvent) {
        let Ok(mut env) = self.vm.attach_current_thread() else {
            return;
        };
        match event {
            EngineEvent::Handshaking { dialect } => {
                if let Ok(s) = env.new_string(dialect) {
                    let _ = env.call_method(
                        &self.callback,
                        "onHandshaking",
                        "(Ljava/lang/String;)V",
                        &[JValue::Object(&s)],
                    );
                }
            }
            EngineEvent::Active {
                dialect,
                width,
                height,
                fps,
                car_width,
                car_height,
            } => {
                if let Ok(s) = env.new_string(dialect) {
                    let _ = env.call_method(
                        &self.callback,
                        "onActive",
                        "(Ljava/lang/String;IIIII)V",
                        &[
                            JValue::Object(&s),
                            JValue::Int(width),
                            JValue::Int(height),
                            JValue::Int(fps),
                            JValue::Int(car_width),
                            JValue::Int(car_height),
                        ],
                    );
                }
            }
            EngineEvent::Touch {
                action,
                pointer_id,
                x,
                y,
            } => {
                let _ = env.call_method(
                    &self.callback,
                    "onTouch",
                    "(IIII)V",
                    &[
                        JValue::Int(action as i32),
                        JValue::Int(pointer_id),
                        JValue::Int(x),
                        JValue::Int(y),
                    ],
                );
            }
            EngineEvent::KeyFrameRequest => {
                let _ = env.call_method(&self.callback, "onKeyFrameRequest", "()V", &[]);
            }
            EngineEvent::VideoControl { enabled } => {
                let _ = env.call_method(
                    &self.callback,
                    "onVideoControl",
                    "(Z)V",
                    &[JValue::Bool(enabled as jboolean)],
                );
            }
            EngineEvent::Info(msg) => {
                if let Ok(s) = env.new_string(msg) {
                    let _ = env.call_method(
                        &self.callback,
                        "onInfo",
                        "(Ljava/lang/String;)V",
                        &[JValue::Object(&s)],
                    );
                }
            }
        }
    }

    fn on_closed(&self, reason: &str) {
        let Ok(mut env) = self.vm.attach_current_thread() else {
            return;
        };
        if let Ok(s) = env.new_string(reason) {
            let _ = env.call_method(
                &self.callback,
                "onClosed",
                "(Ljava/lang/String;)V",
                &[JValue::Object(&s)],
            );
        }
    }
}

fn jstr(env: &mut JNIEnv, s: JString, fallback: &str) -> String {
    env.get_string(&s)
        .map(|v| v.into())
        .unwrap_or_else(|_| fallback.to_string())
}

#[no_mangle]
pub extern "system" fn Java_com_carro_qdlink_core_protocol_NativeQdLinkBridge_nativeStart(
    mut env: JNIEnv,
    _class: JClass,
    fd: jint,
    sdk_int: jint,
    phone_long: jint,
    phone_short: jint,
    brand: JString,
    model: JString,
    uuid: JString,
    forced_proto: jint,
    callback: JObject,
) -> jlong {
    let Ok(vm) = env.get_java_vm() else { return 0 };
    let Ok(cb) = env.new_global_ref(callback) else { return 0 };
    let device = PhoneDeviceInfo {
        sdk_int,
        phone_long,
        phone_short,
        brand: jstr(&mut env, brand, "Android"),
        model: jstr(&mut env, model, "Phone"),
        uuid: jstr(&mut env, uuid, "qdlink-phone"),
        bt_address: "00:00:00:00:00:00".to_string(),
    };
    let proto = match forced_proto {
        1 => Proto::BinOld,
        2 => Proto::Json5a5a,
        _ => Proto::Unknown,
    };
    let sink = Arc::new(JniEventSink { vm, callback: cb });
    let session = Box::new(NativeSession::start(fd, device, proto, sink));
    Box::into_raw(session) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_carro_qdlink_core_protocol_NativeQdLinkBridge_nativeSendVideoDirect(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    direct_buf: JByteBuffer,
    offset: jint,
    length: jint,
    csd_bytes: JByteArray,
) -> jint {
    if handle == 0 || offset < 0 || length <= 0 {
        return -1;
    }
    let session = unsafe { &*(handle as *const NativeSession) };
    let Ok(ptr) = env.get_direct_buffer_address(&direct_buf) else {
        return -2;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&direct_buf) else {
        return -2;
    };
    let off = offset as usize;
    let len = length as usize;
    if off.saturating_add(len) > cap {
        return -3;
    }
    let h264 = unsafe { std::slice::from_raw_parts(ptr.add(off), len) };
    let csd_vec = if !csd_bytes.is_null() {
        env.convert_byte_array(csd_bytes).ok()
    } else {
        None
    };
    match session.send_video_zero_copy(csd_vec.as_deref(), h264) {
        Ok(sent) => sent as jint,
        Err(_) => -4,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_carro_qdlink_core_protocol_NativeQdLinkBridge_nativeUpdateFrameSize(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    width: jint,
    height: jint,
) {
    if handle == 0 {
        return;
    }
    let session = unsafe { &*(handle as *const NativeSession) };
    session.update_encoded_frame_size(width, height);
}

#[no_mangle]
pub extern "system" fn Java_com_carro_qdlink_core_protocol_NativeQdLinkBridge_nativeSendProbe(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    if handle == 0 {
        return 0;
    }
    let session = unsafe { &*(handle as *const NativeSession) };
    session.send_probe().is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_carro_qdlink_core_protocol_NativeQdLinkBridge_nativeStop(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let session = unsafe { Box::from_raw(handle as *mut NativeSession) };
    session.stop();
}
