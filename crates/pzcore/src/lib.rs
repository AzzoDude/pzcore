mod app;

use pzcore_abi::{
    ABI_VERSION, PZ_ERR_ARG, PZ_ERR_CAPACITY, PZ_ERR_NOT_READY, PZ_ERR_PANIC,
};
use pzcore_chunk::ChunkCache;
use pzcore_load::LoadService;
use std::ffi::{CStr, c_char};
use std::panic::catch_unwind;
use std::path::PathBuf;
use std::sync::Arc;

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_abi_version() -> i32 {
    ABI_VERSION as i32
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_plugin_count() -> u32 {
    catch_unwind(|| app::app().plugins().len() as u32).unwrap_or(0)
}

/// Writes `"name vN abiN"` as NUL-terminated UTF-8 and returns the text length.
#[unsafe(no_mangle)]
pub extern "C" fn pzcore_plugin_describe(
    index: u32,
    out: *mut c_char,
    capacity: u32,
) -> i32 {
    catch_unwind(|| {
        if out.is_null() {
            return PZ_ERR_ARG;
        }

        let Some(info) = app::app().plugins().get(index as usize) else {
            return PZ_ERR_ARG;
        };

        let text = format!("{} v{} abi{}", info.name, info.version, info.abi_version);
        let bytes = text.as_bytes();

        if bytes.len() + 1 > capacity as usize {
            return PZ_ERR_CAPACITY;
        }

        unsafe {
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), out.cast::<u8>(), bytes.len());
            *out.add(bytes.len()) = 0;
        }

        bytes.len() as i32
    })
    .unwrap_or(PZ_ERR_PANIC)
}

fn chunk_cache() -> Option<&'static Arc<ChunkCache>> {
    app::app().service::<Arc<ChunkCache>>()
}

fn load_service() -> Option<&'static Arc<LoadService>> {
    app::app().service::<Arc<LoadService>>()
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_load_start(
    game_dir: *const c_char,
    home_dir: *const c_char,
) -> i32 {
    catch_unwind(|| {
        if game_dir.is_null() || home_dir.is_null() {
            return PZ_ERR_ARG;
        }

        let game_dir = unsafe { CStr::from_ptr(game_dir) }.to_string_lossy();
        let home_dir = unsafe { CStr::from_ptr(home_dir) }.to_string_lossy();

        let Some(service) = load_service() else {
            return PZ_ERR_NOT_READY;
        };

        if service.start(
            PathBuf::from(game_dir.as_ref()),
            PathBuf::from(home_dir.as_ref()),
        ) {
            pzcore_abi::PZ_OK
        } else {
            PZ_ERR_NOT_READY
        }
    })
    .unwrap_or(PZ_ERR_PANIC)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_load_pause() -> i32 {
    catch_unwind(|| match load_service() {
        Some(service) => {
            service.pause();
            pzcore_abi::PZ_OK
        }
        None => PZ_ERR_NOT_READY,
    })
    .unwrap_or(PZ_ERR_PANIC)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_load_resume() -> i32 {
    catch_unwind(|| match load_service() {
        Some(service) => {
            service.resume();
            pzcore_abi::PZ_OK
        }
        None => PZ_ERR_NOT_READY,
    })
    .unwrap_or(PZ_ERR_PANIC)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_load_stats(out: *mut u64) -> i32 {
    catch_unwind(|| match load_service() {
        Some(service) => service.write_stats(out),
        None => PZ_ERR_NOT_READY,
    })
    .unwrap_or(PZ_ERR_PANIC)
}

/// Diagnostic helper: returns the same FNV-1a scope Java uses for a path.
#[unsafe(no_mangle)]
pub extern "C" fn pzcore_load_path_scope(path: *const c_char) -> i64 {
    if path.is_null() {
        return 0;
    }

    let path = unsafe { CStr::from_ptr(path) }.to_string_lossy();
    pzcore_load::text_scope(&path)
}

/// Parses a PZ map zone lua file (objects/regions/spawnOrigins/roomtones)
/// into a compact binary buffer for Java registration. Returns byte count,
/// or negative error. When out is null/capacity 0 returns required size.
#[unsafe(no_mangle)]
pub extern "C" fn pzcore_mapzones_parse(
    path: *const c_char,
    out: *mut u8,
    capacity: u32,
) -> i32 {
    catch_unwind(|| {
        if path.is_null() {
            return PZ_ERR_ARG;
        }
        let path = unsafe { CStr::from_ptr(path) }.to_string_lossy();
        pzcore_load::parse_mapzones_file(&path, out, capacity)
    })
    .unwrap_or(PZ_ERR_PANIC)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_cache_get(
    scope: i64,
    wx: i32,
    wy: i32,
    out: *mut u8,
    capacity: u32,
) -> i32 {
    catch_unwind(|| match chunk_cache() {
        Some(cache) => cache.get(scope, wx, wy, out, capacity),
        None => PZ_ERR_NOT_READY,
    })
    .unwrap_or(PZ_ERR_PANIC)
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
    catch_unwind(|| match chunk_cache() {
        Some(cache) => cache.read_cached(scope, wx, wy, path, out, capacity),
        None => PZ_ERR_NOT_READY,
    })
    .unwrap_or(PZ_ERR_PANIC)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_cache_put(
    scope: i64,
    wx: i32,
    wy: i32,
    data: *const u8,
    length: u32,
) -> i32 {
    catch_unwind(|| match chunk_cache() {
        Some(cache) => cache.put(scope, wx, wy, data, length),
        None => PZ_ERR_NOT_READY,
    })
    .unwrap_or(PZ_ERR_PANIC)
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_cache_invalidate(wx: i32, wy: i32) {
    let _ = catch_unwind(|| {
        if let Some(cache) = chunk_cache() {
            cache.invalidate(wx, wy);
        }
    });
}

#[unsafe(no_mangle)]
pub extern "C" fn pzcore_chunk_cache_stats(out: *mut u64) -> i32 {
    catch_unwind(|| match chunk_cache() {
        Some(cache) => cache.stats(out),
        None => PZ_ERR_NOT_READY,
    })
    .unwrap_or(PZ_ERR_PANIC)
}
