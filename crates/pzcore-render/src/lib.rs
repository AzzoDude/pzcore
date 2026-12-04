//! Native render helpers for PzCore.

use pzcore_abi::{ABI_VERSION, AbiPlugin, PluginHost, PluginInfo};

/// Registers the render services with the application.
pub struct RenderPlugin;

impl AbiPlugin for RenderPlugin {
    fn info(&self) -> PluginInfo {
        PluginInfo {
            name: "render",
            version: 1,
            abi_version: ABI_VERSION,
        }
    }

    fn install(&self, _host: &mut dyn PluginHost) {
        // Render-side services will be registered here.
    }
}
