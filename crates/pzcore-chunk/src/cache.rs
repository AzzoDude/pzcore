use crossbeam_channel::{bounded, Receiver, Sender};
use std::collections::{HashMap, VecDeque};
use std::ffi::{c_char, CStr};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

type Key = (i64, i32, i32);

struct Cache {
    entries: HashMap<Key, Arc<Vec<u8>>>,
    order: VecDeque<Key>,
    bytes: usize,
    max_bytes: usize,
}

static CACHE: OnceLock<Mutex<Cache>> = OnceLock::new();
static PREFETCH_TX: OnceLock<Sender<(i64, i32, i32, PathBuf)>> = OnceLock::new();

/// Bumped on every chunk invalidation. A read that started before an
/// invalidation is not allowed to insert its (possibly old) bytes afterwards.
static EPOCH: AtomicU64 = AtomicU64::new(0);

static HITS: AtomicU64 = AtomicU64::new(0);
static MISSES: AtomicU64 = AtomicU64::new(0);
static PREFETCHED: AtomicU64 = AtomicU64::new(0);

fn max_bytes() -> usize {
    std::env::var("PZ_CORE_CHUNK_CACHE_MB")
        .ok()
        .and_then(|value| value.parse::<usize>().ok())
        .unwrap_or(128)
        .saturating_mul(1024 * 1024)
}

fn cache() -> &'static Mutex<Cache> {
    CACHE.get_or_init(|| {
        Mutex::new(Cache {
            entries: HashMap::new(),
            order: VecDeque::new(),
            bytes: 0,
            max_bytes: max_bytes(),
        })
    })
}

fn epoch() -> u64 {
    EPOCH.load(Ordering::Acquire)
}

fn insert(scope: i64, wx: i32, wy: i32, data: Vec<u8>, expected_epoch: u64) -> bool {
    if data.len() > 64 * 1024 * 1024 {
        return false;
    }

    let mut cache = cache().lock().unwrap_or_else(|error| error.into_inner());

    // A save invalidated this chunk while we were reading it.
    if epoch() != expected_epoch {
        return false;
    }

    let key = (scope, wx, wy);
    if cache.entries.contains_key(&key) {
        return false;
    }

    while cache.bytes + data.len() > cache.max_bytes {
        let Some(old_key) = cache.order.pop_front() else {
            break;
        };
        if let Some(old) = cache.entries.remove(&old_key) {
            cache.bytes = cache.bytes.saturating_sub(old.len());
        }
    }

    cache.bytes += data.len();
    cache.entries.insert(key, Arc::new(data));
    cache.order.push_back(key);
    true
}

/// PZ chunk files are `[debug:1][version:4][length:4][crc:8][payload...]`,
/// all big-endian. Prefetch reads outside the chunk lock, so only accept
/// bytes that are a complete, CRC-valid chunk.
fn valid_chunk(data: &[u8]) -> bool {
    if data.len() < 17 {
        return false;
    }

    let declared = u32::from_be_bytes([data[5], data[6], data[7], data[8]]) as usize;
    if declared != data.len() {
        return false;
    }

    let expected = u64::from_be_bytes([
        data[9], data[10], data[11], data[12], data[13], data[14], data[15], data[16],
    ]);

    let mut hasher = crc32fast::Hasher::new();
    hasher.update(&data[17..]);
    hasher.finalize() as u64 == expected
}

fn copy_to(data: &[u8], out: *mut u8, capacity: usize) -> i32 {
    if out.is_null() {
        return -1;
    }
    if data.len() > capacity {
        return -2;
    }

    unsafe {
        std::ptr::copy_nonoverlapping(data.as_ptr(), out, data.len());
    }

    data.len() as i32
}

fn prefetch_sender() -> &'static Sender<(i64, i32, i32, PathBuf)> {
    PREFETCH_TX.get_or_init(|| {
        let (tx, rx) = bounded::<(i64, i32, i32, PathBuf)>(2048);

        std::thread::Builder::new()
            .name("pzcore-chunk-prefetch".to_string())
            .spawn(move || prefetch_worker(rx))
            .ok();

        tx
    })
}

fn prefetch_worker(rx: Receiver<(i64, i32, i32, PathBuf)>) {
    while let Ok((scope, wx, wy, path)) = rx.recv() {
        {
            let cache = cache().lock().unwrap_or_else(|error| error.into_inner());
            if cache.entries.contains_key(&(scope, wx, wy)) {
                continue;
            }
        }

        let expected_epoch = epoch();

        let Ok(data) = fs::read(&path) else {
            continue;
        };

        if !valid_chunk(&data) {
            continue;
        }

        if insert(scope, wx, wy, data, expected_epoch) {
            PREFETCHED.fetch_add(1, Ordering::Relaxed);
        }
    }
}

fn queue_neighbours(scope: i64, wx: i32, wy: i32, path: &Path) {
    let Some(wx_dir) = path.parent() else {
        return;
    };
    let Some(map_dir) = wx_dir.parent() else {
        return;
    };

    let tx = prefetch_sender();

    for dx in -2..=2 {
        for dy in -2..=2 {
            if dx == 0 && dy == 0 {
                continue;
            }

            let neighbour = map_dir
                .join((wx + dx).to_string())
                .join(format!("{}.bin", wy + dy));

            tx.try_send((scope, wx + dx, wy + dy, neighbour)).ok();
        }
    }
}

fn path_from_ptr(path: *const c_char) -> Option<PathBuf> {
    if path.is_null() {
        return None;
    }

    let path = unsafe { CStr::from_ptr(path) }.to_string_lossy();
    Some(PathBuf::from(path.as_ref()))
}

fn cache_get(scope: i64, wx: i32, wy: i32, out: *mut u8, capacity: usize) -> i32 {
    let cache = cache().lock().unwrap_or_else(|error| error.into_inner());

    if let Some(entry) = cache.entries.get(&(scope, wx, wy)) {
        HITS.fetch_add(1, Ordering::Relaxed);
        copy_to(entry, out, capacity)
    } else {
        MISSES.fetch_add(1, Ordering::Relaxed);
        -1
    }
}

pub extern "C" fn pzcore_chunk_cache_get(
    scope: i64,
    wx: i32,
    wy: i32,
    out: *mut u8,
    capacity: u32,
) -> i32 {
    std::panic::catch_unwind(|| cache_get(scope, wx, wy, out, capacity as usize)).unwrap_or(-3)
}

pub extern "C" fn pzcore_chunk_read_cached(
    scope: i64,
    wx: i32,
    wy: i32,
    path: *const c_char,
    out: *mut u8,
    capacity: u32,
) -> i32 {
    let result = std::panic::catch_unwind(|| {
        let Some(path) = path_from_ptr(path) else {
            return -1;
        };

        // Called by the game thread while it holds IsoChunk's read lock, so
        // this read cannot overlap a save of the same chunk. The epoch still
        // guards against inserting after an invalidation raced past us.
        let expected_epoch = epoch();

        let Ok(data) = fs::read(&path) else {
            return -1;
        };

        let length = copy_to(&data, out, capacity as usize);
        if length >= 0 {
            insert(scope, wx, wy, data, expected_epoch);
            queue_neighbours(scope, wx, wy, &path);
        }

        length
    });

    result.unwrap_or(-3)
}

pub extern "C" fn pzcore_chunk_cache_invalidate(wx: i32, wy: i32) {
    let _ = std::panic::catch_unwind(|| {
        EPOCH.fetch_add(1, Ordering::AcqRel);

        let mut cache = cache().lock().unwrap_or_else(|error| error.into_inner());

        let keys: Vec<Key> = cache
            .entries
            .keys()
            .filter(|(_, x, y)| *x == wx && *y == wy)
            .copied()
            .collect();

        for key in keys {
            if let Some(old) = cache.entries.remove(&key) {
                cache.bytes = cache.bytes.saturating_sub(old.len());
            }
        }

        cache.order.retain(|(_, x, y)| !(*x == wx && *y == wy));
    });
}

pub extern "C" fn pzcore_chunk_cache_stats(out: *mut u64) -> i32 {
    if out.is_null() {
        return -1;
    }

    let cache = cache().lock().unwrap_or_else(|error| error.into_inner());

    unsafe {
        *out.add(0) = HITS.load(Ordering::Relaxed);
        *out.add(1) = MISSES.load(Ordering::Relaxed);
        *out.add(2) = PREFETCHED.load(Ordering::Relaxed);
        *out.add(3) = cache.bytes as u64;
        *out.add(4) = cache.entries.len() as u64;
    }

    0
}
