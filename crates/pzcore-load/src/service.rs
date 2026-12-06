use crossbeam_channel::{unbounded, Sender};
use pzcore_abi::{ABI_VERSION, AbiPlugin, PZ_MISS, PZ_OK, PluginHost, PluginInfo};
use pzcore_chunk::ChunkCache;
use std::any::TypeId;
use std::fs::{self, File};
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::priority;
use crate::scope::path_scope;

const MAP_WORKERS: usize = 8;
const MEDIA_WORKERS: usize = 12;
// anims_X (508 MB) and models_X (304 MB) dominate the first-load asset
// barrier, so the media budget must cover them plus the usual media.
const MEDIA_BUDGET_BYTES: u64 = 2048 * 1024 * 1024;
const SAVE_BUDGET_BYTES: u64 = 768 * 1024 * 1024;
const MEDIA_MAX_FILE_BYTES: u64 = 8 * 1024 * 1024;
const SAVE_MAX_FILE_BYTES: u64 = 64 * 1024 * 1024;

#[derive(Default)]
struct LoadStats {
    chunks: AtomicU64,
    chunk_bytes: AtomicU64,
    files: AtomicU64,
    file_bytes: AtomicU64,
    save_bytes: AtomicU64,
    map_elapsed_ms: AtomicU64,
    media_elapsed_ms: AtomicU64,
}

/// Native startup prefetcher. It only reads and caches files; no game state
/// is touched, so it is safe to run next to the loading thread.
pub struct LoadService {
    chunk_cache: Option<Arc<ChunkCache>>,
    started: AtomicBool,
    paused: Arc<AtomicBool>,
    stats: Arc<LoadStats>,
}

impl LoadService {
    fn new(chunk_cache: Option<Arc<ChunkCache>>) -> Self {
        Self {
            chunk_cache,
            started: AtomicBool::new(false),
            paused: Arc::new(AtomicBool::new(false)),
            stats: Arc::new(LoadStats::default()),
        }
    }

    /// Pauses all prefetch workers between files. Called when the load screen
    /// starts so the prefetch can never compete with it.
    pub fn pause(&self) {
        self.paused.store(true, Ordering::Release);
    }

    /// Resumes prefetching after the load screen.
    pub fn resume(&self) {
        self.paused.store(false, Ordering::Release);
    }

    /// Starts the background map and media prefetchers exactly once.
    pub fn start(&self, game_dir: PathBuf, home_dir: PathBuf) -> bool {
        if self.started.swap(true, Ordering::AcqRel) {
            return true;
        }

        let cache = self.chunk_cache.clone();
        let stats = Arc::clone(&self.stats);
        let map_home = home_dir.clone();
        let map_paused = Arc::clone(&self.paused);

        thread::Builder::new()
            .name("pzcore-load-map".to_string())
            .spawn(move || {
                priority::set_below_normal();
                let started = Instant::now();

                for save_root in all_save_dirs(&map_home) {
                    prefetch_save(&save_root, &map_paused, &stats);

                    let map_dir = save_root.join("map");
                    if map_dir.is_dir() {
                        prefetch_map(cache.clone(), &map_dir, &map_paused, &stats);
                    }
                }
                stats
                    .map_elapsed_ms
                    .store(started.elapsed().as_millis() as u64, Ordering::Relaxed);
            })
            .ok();

        let stats = Arc::clone(&self.stats);
        // The media pass warms exactly the files the load screen waits for, so
        // it keeps running when the map/save pass pauses. Pausing it too made
        // the asset barrier wait on cold reads (assetWait ~9.6 s on a fast
        // Continue).
        let media_paused = Arc::new(AtomicBool::new(false));

        thread::Builder::new()
            .name("pzcore-load-media".to_string())
            .spawn(move || {
                priority::set_below_normal();
                let started = Instant::now();

                prefetch_media(&game_dir, &home_dir, &media_paused, &stats);

                stats
                    .media_elapsed_ms
                    .store(started.elapsed().as_millis() as u64, Ordering::Relaxed);
            })
            .ok();

        true
    }

    /// [0] chunks, [1] chunk bytes, [2] files, [3] file bytes,
    /// [4] map elapsed ms, [5] media elapsed ms.
    pub fn write_stats(&self, out: *mut u64) -> i32 {
        if out.is_null() {
            return PZ_MISS;
        }

        unsafe {
            *out.add(0) = self.stats.chunks.load(Ordering::Relaxed);
            *out.add(1) = self.stats.chunk_bytes.load(Ordering::Relaxed);
            *out.add(2) = self.stats.files.load(Ordering::Relaxed);
            *out.add(3) = self.stats.file_bytes.load(Ordering::Relaxed);
            *out.add(4) = self.stats.map_elapsed_ms.load(Ordering::Relaxed);
            *out.add(5) = self.stats.media_elapsed_ms.load(Ordering::Relaxed);
        }

        PZ_OK
    }
}

pub struct LoadPlugin;

impl AbiPlugin for LoadPlugin {
    fn info(&self) -> PluginInfo {
        PluginInfo {
            name: "load",
            version: 1,
            abi_version: ABI_VERSION,
        }
    }

    fn install(&self, host: &mut dyn PluginHost) {
        let chunk_cache = host
            .get_service(TypeId::of::<Arc<ChunkCache>>())
            .and_then(|service| service.downcast_ref::<Arc<ChunkCache>>())
            .cloned();

        host.add_service(Box::new(Arc::new(LoadService::new(chunk_cache))));
    }
}

fn prefetch_map(
    cache: Option<Arc<ChunkCache>>,
    map_dir: &Path,
    paused: &Arc<AtomicBool>,
    stats: &Arc<LoadStats>,
) {
    let scope = path_scope(map_dir);

    let (tx, rx) = unbounded::<(i32, i32, PathBuf)>();
    let mut workers = Vec::with_capacity(MAP_WORKERS);

    for _ in 0..MAP_WORKERS {
        let rx = rx.clone();
        let cache = cache.clone();
        let stats = Arc::clone(stats);
        let paused = Arc::clone(paused);

        let handle = thread::Builder::new()
            .name("pzcore-load-chunk".to_string())
            .spawn(move || {
                priority::set_below_normal();

                while let Ok((wx, wy, path)) = rx.recv() {
                    wait_if_paused(&paused);

                    let bytes = fs::metadata(&path).map(|meta| meta.len()).unwrap_or(0);
                    if bytes == 0
                        || stats.save_bytes.load(Ordering::Relaxed) + bytes
                            > SAVE_BUDGET_BYTES
                    {
                        continue;
                    }

                    let inserted = match &cache {
                        Some(cache) => cache.preload_file(scope, wx, wy, &path),
                        None => fs::read(&path).is_ok(),
                    };

                    if inserted {
                        stats.chunks.fetch_add(1, Ordering::Relaxed);
                        stats.chunk_bytes.fetch_add(bytes, Ordering::Relaxed);
                        stats.save_bytes.fetch_add(bytes, Ordering::Relaxed);
                    }
                }
            })
            .ok();

        if let Some(handle) = handle {
            workers.push(handle);
        }
    }

    'walk: {
        let Ok(wx_dirs) = fs::read_dir(map_dir) else {
            break 'walk;
        };

        for wx_dir in wx_dirs.flatten() {
            wait_if_paused(paused);

            if !is_dir(&wx_dir) {
                continue;
            }

            let Ok(wx) = wx_dir.file_name().to_string_lossy().parse::<i32>() else {
                continue;
            };

            let Ok(wy_files) = fs::read_dir(wx_dir.path()) else {
                continue;
            };

            for wy_file in wy_files.flatten() {
                let name = wy_file.file_name();
                let name = name.to_string_lossy();

                let Some(stem) = name.strip_suffix(".bin") else {
                    continue;
                };
                let Ok(wy) = stem.parse::<i32>() else {
                    continue;
                };

                if tx.send((wx, wy, wy_file.path())).is_err() {
                    break 'walk;
                }
            }
        }
    }

    drop(tx);

    for worker in workers {
        worker.join().ok();
    }
}

fn prefetch_media(
    game_dir: &Path,
    home_dir: &Path,
    paused: &Arc<AtomicBool>,
    stats: &Arc<LoadStats>,
) {
    let (tx, rx) = unbounded::<PathBuf>();
    let mut workers = Vec::with_capacity(MEDIA_WORKERS);

    for _ in 0..MEDIA_WORKERS {
        let rx = rx.clone();
        let paused = Arc::clone(paused);
        let stats = Arc::clone(stats);

        let handle = thread::Builder::new()
            .name("pzcore-load-media".to_string())
            .spawn(move || {
                priority::set_below_normal();

                while let Ok(path) = rx.recv() {
                    wait_if_paused(&paused);
                    read_and_count(&path, &stats);
                }
            })
            .ok();

        if let Some(handle) = handle {
            workers.push(handle);
        }
    }

    // PzCore's own tile/meta caches are read by the load thread before any
    // map data. Warm them first so the cache hit is memory, not disk.
    warm_tree_direct(
        &home_dir.join("Zomboid").join("PzCore").join("cache"),
        paused,
        stats,
        is_bin,
    );

    // Lotheaders first: the meta-grid threads need them early. They are
    // separate from the 4 GB of lotpacks.
    send_tree(
        &game_dir.join("media").join("maps"),
        paused,
        &tx,
        stats,
        is_lotheader,
    );

    let mut roots = Vec::new();
    // The loading-thread asset barrier waits on ModelManager animations and
    // the file-system queue; these two trees are ~812 MB of .x/.fbx files.
    // Queue them first so a fast Continue almost never finds the barrier
    // still waiting on cold reads of AnimSets/actiongroups.
    roots.push(game_dir.join("media").join("anims_X"));
    roots.push(game_dir.join("media").join("models_X"));
    roots.push(game_dir.join("media").join("AnimSets"));
    roots.push(game_dir.join("media").join("actiongroups"));
    roots.push(home_dir.join("Zomboid").join("mods"));
    roots.push(game_dir.join("mods"));
    roots.push(game_dir.join("media").join("scripts"));
    roots.push(game_dir.join("media").join("tile_definitions"));
    roots.push(game_dir.join("media").join("lua"));
    // Map Lua/objects only; lotpacks and lotheaders are filtered above.
    roots.push(game_dir.join("media").join("maps"));
    roots.push(game_dir.join("media").join("models"));

    if let Some(workshop) = workshop_root(game_dir) {
        roots.push(workshop);
    }

    for root in roots {
        if stats.file_bytes.load(Ordering::Relaxed) >= MEDIA_BUDGET_BYTES {
            break;
        }

        send_tree(&root, paused, &tx, stats, warm_extension);
    }

    drop(tx);

    for worker in workers {
        worker.join().ok();
    }
}

fn send_tree(
    root: &Path,
    paused: &Arc<AtomicBool>,
    tx: &Sender<PathBuf>,
    stats: &LoadStats,
    wanted: fn(&Path) -> bool,
) {
    let mut stack = vec![root.to_path_buf()];

    while let Some(dir) = stack.pop() {
        wait_if_paused(paused);

        if stats.file_bytes.load(Ordering::Relaxed) >= MEDIA_BUDGET_BYTES {
            return;
        }

        let Ok(entries) = fs::read_dir(&dir) else {
            continue;
        };

        for entry in entries.flatten() {
            let Ok(file_type) = entry.file_type() else {
                continue;
            };

            if file_type.is_dir() {
                stack.push(entry.path());
                continue;
            }

            if !file_type.is_file() || !wanted(&entry.path()) {
                continue;
            }

            let Ok(meta) = entry.metadata() else {
                continue;
            };

            let len = meta.len();
            if len == 0 || len > MEDIA_MAX_FILE_BYTES {
                continue;
            }
            if stats.file_bytes.load(Ordering::Relaxed) + len > MEDIA_BUDGET_BYTES {
                continue;
            }

            if tx.send(entry.path()).is_err() {
                return;
            }
        }
    }
}

fn read_and_count(path: &Path, stats: &LoadStats) {
    let Ok(meta) = fs::metadata(path) else {
        return;
    };

    let len = meta.len();
    if len == 0 || len > MEDIA_MAX_FILE_BYTES {
        return;
    }
    if stats.file_bytes.load(Ordering::Relaxed) + len > MEDIA_BUDGET_BYTES {
        return;
    }

    if warm_file(path) {
        stats.files.fetch_add(1, Ordering::Relaxed);
        stats.file_bytes.fetch_add(len, Ordering::Relaxed);
    }
}

/// Save-root files (`map_meta.bin`, `map_zone.bin`, `players.db`, ...) and the
/// per-cell meta files are all read on the loading thread.
fn prefetch_save(save_root: &Path, paused: &Arc<AtomicBool>, stats: &LoadStats) {
    wait_if_paused(paused);

    if let Ok(entries) = fs::read_dir(save_root) {
        for entry in entries.flatten() {
            wait_if_paused(paused);

            let Ok(file_type) = entry.file_type() else {
                continue;
            };
            if !file_type.is_file() {
                continue;
            }

            let Ok(meta) = entry.metadata() else {
                continue;
            };
            let len = meta.len();
            if len == 0 || len > SAVE_MAX_FILE_BYTES {
                continue;
            }
            if stats.save_bytes.load(Ordering::Relaxed) + len > SAVE_BUDGET_BYTES {
                continue;
            }

            if warm_file(&entry.path()) {
                stats.save_bytes.fetch_add(len, Ordering::Relaxed);
            }
        }
    }

    warm_tree_direct(&save_root.join("metagrid"), paused, stats, is_bin);
}

fn warm_tree_direct(
    root: &Path,
    paused: &Arc<AtomicBool>,
    stats: &LoadStats,
    wanted: fn(&Path) -> bool,
) {
    let mut stack = vec![root.to_path_buf()];

    while let Some(dir) = stack.pop() {
        wait_if_paused(paused);

        if stats.save_bytes.load(Ordering::Relaxed) >= SAVE_BUDGET_BYTES {
            return;
        }

        let Ok(entries) = fs::read_dir(&dir) else {
            continue;
        };

        for entry in entries.flatten() {
            let Ok(file_type) = entry.file_type() else {
                continue;
            };

            if file_type.is_dir() {
                stack.push(entry.path());
                continue;
            }

            if !file_type.is_file() || !wanted(&entry.path()) {
                continue;
            }

            let Ok(meta) = entry.metadata() else {
                continue;
            };

            let len = meta.len();
            if len == 0 || len > SAVE_MAX_FILE_BYTES {
                continue;
            }
            if stats.save_bytes.load(Ordering::Relaxed) + len > SAVE_BUDGET_BYTES {
                continue;
            }

            if warm_file(&entry.path()) {
                stats.save_bytes.fetch_add(len, Ordering::Relaxed);
            }
        }
    }
}

fn warm_file(path: &Path) -> bool {
    let Ok(mut file) = File::open(path) else {
        return false;
    };
    io::copy(&mut file, &mut io::sink()).is_ok()
}

fn is_lotheader(path: &Path) -> bool {
    path.extension()
        .map(|ext| ext.eq_ignore_ascii_case("lotheader"))
        .unwrap_or(false)
}

fn is_bin(path: &Path) -> bool {
    path.extension()
        .map(|ext| ext.eq_ignore_ascii_case("bin"))
        .unwrap_or(false)
}

fn wait_if_paused(paused: &AtomicBool) {
    while paused.load(Ordering::Acquire) {
        thread::sleep(Duration::from_millis(25));
    }
}

fn warm_extension(path: &Path) -> bool {
    let Some(extension) = path.extension() else {
        return false;
    };

    matches!(
        extension.to_string_lossy().to_ascii_lowercase().as_str(),
        "lua" | "txt" | "tiles" | "info" | "json" | "xml" | "csv" | "properties" | "ini" | "md"
            | "x" | "fbx"
    )
}

fn all_save_dirs(home_dir: &Path) -> Vec<PathBuf> {
    let saves_root = home_dir.join("Zomboid").join("Saves");
    let Ok(modes) = fs::read_dir(saves_root) else {
        return Vec::new();
    };

    let mut saves: Vec<(SystemTime, PathBuf)> = Vec::new();

    for mode in modes.flatten() {
        if !is_dir(&mode) {
            continue;
        }

        let Ok(entries) = fs::read_dir(mode.path()) else {
            continue;
        };

        for save in entries.flatten() {
            if !is_dir(&save) {
                continue;
            }

            let map = save.path().join("map");
            if !map.is_dir() {
                continue;
            }

            let modified = map
                .metadata()
                .and_then(|meta| meta.modified())
                .unwrap_or(UNIX_EPOCH);
            saves.push((modified, save.path()));
        }
    }

    saves.sort_by(|a, b| b.0.cmp(&a.0));
    saves.into_iter().map(|(_, path)| path).collect()
}

fn workshop_root(game_dir: &Path) -> Option<PathBuf> {
    let steamapps = game_dir.parent()?.parent()?;
    let root = steamapps.join("workshop").join("content").join("108600");
    root.is_dir().then_some(root)
}

fn is_dir(entry: &fs::DirEntry) -> bool {
    entry.file_type().map(|kind| kind.is_dir()).unwrap_or(false)
}
