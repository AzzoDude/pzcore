//! Native simulation batches for PzCore.
//!
//! LOS, zombie LOD/target scoring, and animation transforms will live here.
//! Only read-only snapshots and output buffers cross the FFI boundary; game
//! state mutation stays on the Java main thread.

use pzcore_abi::{ABI_VERSION, AbiPlugin, PluginHost, PluginInfo};

/// Registers the simulation services with the application.
pub struct SimPlugin;

impl AbiPlugin for SimPlugin {
    fn info(&self) -> PluginInfo {
        PluginInfo {
            name: "sim",
            version: 1,
            abi_version: ABI_VERSION,
        }
    }

    fn install(&self, _host: &mut dyn PluginHost) {
        // LOS/zombie services will be registered here.
    }
}
