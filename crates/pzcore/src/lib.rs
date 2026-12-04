use std::ffi::{c_char, CStr, CString};
use std::panic::catch_unwind;

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_abi_version() -> i32 {
    1
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_add(a: i32, b: i32) -> i32 {
    a.saturating_add(b)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_greet(name: *const c_char) -> *mut c_char {
    let result = catch_unwind(|| {
        if name.is_null() {
            return std::ptr::null_mut();
        }
        let name = unsafe { CStr::from_ptr(name) }.to_string_lossy();
        match CString::new(format!("Hello, {name}")) {
            Ok(value) => value.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    });
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        unsafe { drop(CString::from_raw(ptr)); }
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_cache_get(
    scope: i64,
    wx: i32,
    wy: i32,
    out: *mut u8,
    capacity: u32,
) -> i32 {
    pzcore_chunk::cache::pzcore_chunk_cache_get(scope, wx, wy, out, capacity)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_read_cached(
    scope: i64,
    wx: i32,
    wy: i32,
    path: *const c_char,
    out: *mut u8,
    capacity: u32,
) -> i32 {
    pzcore_chunk::cache::pzcore_chunk_read_cached(scope, wx, wy, path, out, capacity)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_cache_invalidate(wx: i32, wy: i32) {
    pzcore_chunk::cache::pzcore_chunk_cache_invalidate(wx, wy);
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_cache_stats(out: *mut u64) -> i32 {
    pzcore_chunk::cache::pzcore_chunk_cache_stats(out)
}
