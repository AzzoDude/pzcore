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