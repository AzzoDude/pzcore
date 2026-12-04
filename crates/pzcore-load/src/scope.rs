use std::path::Path;

/// Must match PzCoreHooks.scopeOf(): FNV-1a over Java's UTF-16 path string.
pub fn path_scope(path: &Path) -> i64 {
    text_scope(&path.to_string_lossy())
}

pub fn text_scope(text: &str) -> i64 {
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;

    for unit in text.encode_utf16() {
        hash ^= unit as u64;
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
    }

    hash as i64
}

#[cfg(test)]
mod tests {
    use super::text_scope;

    #[test]
    fn matches_java_utf16_fnv() {
        assert_eq!(text_scope("hello") as u64, 11_831_194_018_420_276_491);

        let path = r"C:\Users\AzzoDude\Zomboid\Saves\Apocalypse\2026-12-04_15-46-57\map";
        assert_eq!(text_scope(path) as u64, 11_351_994_669_488_586_867);
    }
}
