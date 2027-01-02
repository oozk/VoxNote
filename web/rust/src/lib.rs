//! TinyASR for a web page. The C API of the vendored library is exported as it is; this adds the two things a page
//! cannot do through it: give a session the browser's clock, and get a loading error as text.
extern crate tinyasr; // its C functions are exported from here

use core::ffi::{c_char, c_void};

#[link(wasm_import_module = "env")]
unsafe extern "C" {
    /// performance.now() / 1000
    safe fn now() -> f64;
}

extern "C" fn clock() -> f64 {
    now()
}

/// `tinyasr_session_new` with the browser's clock, so a slow PC refreshes its text less often instead of falling behind.
/// # Safety: as `tinyasr_session_new`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn vox_session_new(
    m: *const c_void,
    lang: *const c_char,
    low_cpu: i32,
    err: *mut c_char,
    err_len: usize,
) -> *mut c_void {
    unsafe extern "C" {
        fn tinyasr_session_new(
            m: *const c_void,
            lang: *const c_char,
            clock: Option<extern "C" fn() -> f64>,
            beam: u32,
            low_cpu: i32,
            err: *mut c_char,
            err_len: usize,
        ) -> *mut c_void;
    }
    unsafe { tinyasr_session_new(m, lang, Some(clock), 0, low_cpu, err, err_len) }
}
