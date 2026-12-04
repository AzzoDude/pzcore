use crossbeam_channel::{bounded, Receiver, RecvTimeoutError, Sender};
use pzcore_abi::{PZ_ERR_CAPACITY, PZ_ERR_INVALID, PZ_ERR_IO, PZ_MISS, PZ_OK};
use std::collections::{HashMap, VecDeque};
use std::ffi::{c_char, CStr};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use std::time::Duration;

type Key = (i64, i32, i32);

struct Cache {
    entries: HashMap<Key, Arc<Vec<u8>>>,
    order: VecDeque<Key>,
    bytes: usize,
    max_bytes: usize,
}

/// Owned chunk cache registered by [`crate::ChunkPlugin`].
///
/// All state is here instead of in process-wide statics, so the service is
/// created and owned by the app and can be tested independently.
pub struct ChunkCache {
    state: Mutex<Cache>,
    prefetch_tx: OnceLock<Sender<(i64, i32, i32, PathBuf)>>,

    /// Bumped on every invalidation. A read that started before an
    /// invalidation is not allowed to insert its (possibly old) bytes after it.
    epoch: AtomicU64,

    hits: AtomicU64,
    misses: AtomicU64,
    prefetched: AtomicU64,
    saved: AtomicU64,
}

impl ChunkCache {
    pub fn new() -> Arc<Self> {
        let cache = Arc::new(Self {
            state: Mutex::new(Cache {
                entries: HashMap::new(),
                order: VecDeque::new(),
                bytes: 0,
                max_bytes: max_bytes(),
            }),
            prefetch_tx: OnceLock::new(),
            epoch: AtomicU64::new(0),
            hits: AtomicU64::new(0),
            misses: AtomicU64::new(0),
            prefetched: AtomicU64::new(0),
            saved: AtomicU64::new(0),
        });

        let (tx, rx) = bounded(2048);
        let worker = Arc::downgrade(&cache);

        std::thread::Builder::new()
            .name("pzcore-chunk-prefetch".to_string())
            .spawn(move || prefetch_worker(worker, rx))
            .ok();

        cache.prefetch_tx.set(tx).ok();
        cache
    }

    fn lock(&self) -> MutexGuard<'_, Cache> {
        self.state
            .lock()
            .unwrap_or_else(|error| error.into_inner())
    }

    fn epoch(&self) -> u64 {
        self.epoch.load(Ordering::Acquire)
    }

    fn insert(
        &self,
        scope: i64,
        wx: i32,
        wy: i32,
        data: Vec<u8>,
        expected_epoch: u64,
    ) -> bool {
        if data.len() > 64 * 1024 * 1024 {
            return false;
        }

        let mut cache = self.lock();

        // A save invalidated this chunk while we were reading it.
        if self.epoch() != expected_epoch {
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

    /// Insert bytes the game just wrote to disk. This replaces any existing
    /// entry: the saved buffer is newer than anything a reader/prefetcher may
    /// have put there. Prefetch and read inserts remain insert-only.
    fn insert_saved(&self, scope: i64, wx: i32, wy: i32, data: Vec<u8>) -> bool {
        if data.len() > 64 * 1024 * 1024 {
            return false;
        }

        let mut cache = self.lock();
        let key = (scope, wx, wy);

        if let Some(old) = cache.entries.remove(&key) {
            cache.bytes = cache.bytes.saturating_sub(old.len());
            cache.order.retain(|entry| *entry != key);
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

    pub fn get(
        &self,
        scope: i64,
        wx: i32,
        wy: i32,
        out: *mut u8,
        capacity: u32,
    ) -> i32 {
        let cache = self.lock();

        if let Some(entry) = cache.entries.get(&(scope, wx, wy)) {
            self.hits.fetch_add(1, Ordering::Relaxed);
            copy_to(entry, out, capacity as usize)
        } else {
            self.misses.fetch_add(1, Ordering::Relaxed);
            PZ_MISS
        }
    }

    pub fn read_cached(
        &self,
        scope: i64,
        wx: i32,
        wy: i32,
        path: *const c_char,
        out: *mut u8,
        capacity: u32,
    ) -> i32 {
        let Some(path) = path_from_ptr(path) else {
            return PZ_MISS;
        };

        // The Java hook calls this while holding IsoChunk's read lock, so the
        // read cannot overlap a save of the same chunk. The epoch still guards
        // against inserting after an invalidation raced past us.
        let expected_epoch = self.epoch();

        let Ok(data) = fs::read(&path) else {
            return PZ_ERR_IO;
        };

        let length = copy_to(&data, out, capacity as usize);
        if length >= 0 {
            self.insert(scope, wx, wy, data, expected_epoch);
            self.queue_neighbours(scope, wx, wy, &path);
        }

        length
    }

    /// Read a chunk file during startup prefetch and cache it if valid.
    pub fn preload_file(&self, scope: i64, wx: i32, wy: i32, path: &Path) -> bool {
        let Ok(data) = fs::read(path) else {
            return false;
        };

        if data.len() > 64 * 1024 * 1024 || !valid_chunk(&data) {
            return false;
        }

        if self.insert(scope, wx, wy, data, self.epoch()) {
            self.prefetched.fetch_add(1, Ordering::Relaxed);
            true
        } else {
            false
        }
    }

    pub fn put(
        &self,
        scope: i64,
        wx: i32,
        wy: i32,
        data: *const u8,
        length: u32,
    ) -> i32 {
        if data.is_null() || length == 0 || length > 64 * 1024 * 1024 {
            return PZ_MISS;
        }

        let data = unsafe { std::slice::from_raw_parts(data, length as usize) };
        if !valid_chunk(data) {
            return PZ_ERR_INVALID;
        }

        if self.insert_saved(scope, wx, wy, data.to_vec()) {
            self.saved.fetch_add(1, Ordering::Relaxed);
            PZ_OK
        } else {
            PZ_ERR_INVALID
        }
    }

    pub fn invalidate(&self, wx: i32, wy: i32) {
        self.epoch.fetch_add(1, Ordering::AcqRel);

        let mut cache = self.lock();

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
    }

    pub fn stats(&self, out: *mut u64) -> i32 {
        if out.is_null() {
            return PZ_MISS;
        }

        let cache = self.lock();

        unsafe {
            *out.add(0) = self.hits.load(Ordering::Relaxed);
            *out.add(1) = self.misses.load(Ordering::Relaxed);
            *out.add(2) = self.prefetched.load(Ordering::Relaxed);
            *out.add(3) = cache.bytes as u64;
            *out.add(4) = cache.entries.len() as u64;
            *out.add(5) = self.saved.load(Ordering::Relaxed);
        }

        PZ_OK
    }

    fn queue_neighbours(&self, scope: i64, wx: i32, wy: i32, path: &Path) {
        let Some(tx) = self.prefetch_tx.get() else {
            return;
        };

        let Some(wx_dir) = path.parent() else {
            return;
        };
        let Some(map_dir) = wx_dir.parent() else {
            return;
        };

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
}

fn prefetch_worker(cache: Weak<ChunkCache>, rx: Receiver<(i64, i32, i32, PathBuf)>) {
    loop {
        let message = match rx.recv_timeout(Duration::from_secs(30)) {
            Ok(message) => message,
            Err(RecvTimeoutError::Timeout) => {
                if cache.strong_count() == 0 {
                    return;
                }
                continue;
            }
            Err(RecvTimeoutError::Disconnected) => return,
        };

        let Some(cache) = cache.upgrade() else {
            return;
        };

        let (scope, wx, wy, path) = message;

        {
            let state = cache.lock();
            if state.entries.contains_key(&(scope, wx, wy)) {
                continue;
            }
        }

        let expected_epoch = cache.epoch();

        let Ok(data) = fs::read(&path) else {
            continue;
        };

        if !valid_chunk(&data) {
            continue;
        }

        if cache.insert(scope, wx, wy, data, expected_epoch) {
            cache.prefetched.fetch_add(1, Ordering::Relaxed);
        }
    }
}

fn max_bytes() -> usize {
    std::env::var("PZ_CORE_CHUNK_CACHE_MB")
        .ok()
        .and_then(|value| value.parse::<usize>().ok())
        .unwrap_or(128)
        .saturating_mul(1024 * 1024)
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
        return PZ_MISS;
    }
    if data.len() > capacity {
        return PZ_ERR_CAPACITY;
    }

    unsafe {
        std::ptr::copy_nonoverlapping(data.as_ptr(), out, data.len());
    }

    data.len() as i32
}

fn path_from_ptr(path: *const c_char) -> Option<PathBuf> {
    if path.is_null() {
        return None;
    }

    let path = unsafe { CStr::from_ptr(path) }.to_string_lossy();
    Some(PathBuf::from(path.as_ref()))
}
