use crate::cache::ChunkCache;
use pzcore_abi::{ABI_VERSION, AbiPlugin, PluginHost, PluginInfo};

/// Registers the chunk cache service with the application.
pub struct ChunkPlugin;

impl AbiPlugin for ChunkPlugin {
    fn info(&self) -> PluginInfo {
        PluginInfo {
            name: "chunk",
            version: 1,
            abi_version: ABI_VERSION,
        }
    }

    fn install(&self, host: &mut dyn PluginHost) {
        host.add_service(Box::new(ChunkCache::new()));
    }
}
