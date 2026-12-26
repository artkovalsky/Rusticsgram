use crate::{
    engine::Engine,
    model::{n, s},
};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use serde_json::{json, Value as V};
use std::sync::atomic::{AtomicI32, Ordering};
use std::{
    cell::RefCell,
    ffi::{c_char, CStr, CString},
    ptr,
};

#[link(name = "tdjson")]
extern "C" {
    fn td_create_client_id() -> i32;
    fn td_send(id: i32, request: *const c_char);
    fn td_receive(timeout: f64) -> *const c_char;
    fn td_execute(request: *const c_char) -> *const c_char;
}

// Native.step is confined to the single application-wide transport thread.
// td_receive's borrowed buffer is parsed before the next receive/execute.
thread_local! {
    static SESSION: RefCell<Option<(i32,Engine)>> = const { RefCell::new(None) };
}
static ACTIVE: AtomicI32 = AtomicI32::new(0);

// td_send is thread-safe. Wake the blocking receiver only when UI work arrives.
#[no_mangle]
pub extern "system" fn Java_io_rustics_gram_Native_wake(_env: JNIEnv, _class: JClass) {
    let id = ACTIVE.load(Ordering::Acquire);
    if id != 0 {
        unsafe {
            td_send(
                id,
                c"{\"@type\":\"getOption\",\"name\":\"version\",\"@extra\":[\"quiet\"]}".as_ptr(),
            );
        }
    }
}

fn send_all(client: i32, engine: &mut Engine) {
    for req in engine.requests.drain(..) {
        if let Ok(request) = CString::new(req.to_string()) {
            unsafe {
                td_send(client, request.as_ptr());
            }
        }
    }
}

fn step(command: Option<V>, timeout: i32) -> Vec<V> {
    SESSION.with(|slot| {
        let mut state = slot.borrow_mut();
        if let Some(c) = command {
            if s(&c["cmd"]) == "start" && state.is_none() {
                let id = unsafe {
                    td_execute(
                        c"{\"@type\":\"setLogVerbosityLevel\",\"new_verbosity_level\":0}".as_ptr(),
                    );
                    td_create_client_id()
                };
                ACTIVE.store(id, Ordering::Release);
                *state = Some((id, Engine::new(&c)));
            } else if let Some((_, engine)) = state.as_mut() {
                engine.command(&c);
            }
        }
        let Some((client, engine)) = state.as_mut() else {
            return vec![];
        };
        send_all(*client, engine);
        for i in 0..96 {
            let time = if i == 0 && engine.events.is_empty() {
                f64::from(timeout) / 1000.0
            } else {
                0.0
            };
            let ptr = unsafe { td_receive(time) };
            if ptr.is_null() {
                engine.td_queue_drained();
                break;
            }
            let bytes = unsafe { CStr::from_ptr(ptr) }.to_bytes();
            if let Ok(update) = serde_json::from_slice::<V>(bytes) {
                if n(&update["@client_id"]) == i64::from(*client) {
                    engine.update(&update);
                    if engine.closed {
                        break;
                    }
                    send_all(*client, engine);
                }
            }
        }
        let events = engine.flush();
        if !engine.closed {
            send_all(*client, engine);
        }
        if engine.closed {
            ACTIVE.store(0, Ordering::Release);
            *state = None;
        }
        events
    })
}

#[no_mangle]
pub extern "system" fn Java_io_rustics_gram_Native_step(
    mut env: JNIEnv,
    _class: JClass,
    command: JString,
    timeout: i32,
) -> jstring {
    let c = if command.is_null() {
        None
    } else {
        env.get_string(&command)
            .ok()
            .map(String::from)
            .and_then(|v| serde_json::from_str(&v).ok())
    };
    let events = step(c, timeout);
    if events.is_empty() {
        return ptr::null_mut();
    }
    env.new_string(json!(events).to_string())
        .map(|v| v.into_raw())
        .unwrap_or(ptr::null_mut())
}
