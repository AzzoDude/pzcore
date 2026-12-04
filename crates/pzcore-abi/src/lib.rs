//! Shared ABI types and the plugin contract for the PzCore native boundary.
//!
//! Every feature crate implements [`AbiPlugin`]. The application assembly in
//! the `pzcore` cdylib registers those plugins and keeps the C exports flat.

use std::any::{Any, TypeId};

/// Version of the exported C ABI. Bump only when an existing export changes.
pub const ABI_VERSION: u32 = 1;

/// Result codes shared by the native exports.
pub const PZ_OK: i32 = 0;
pub const PZ_ERR_ARG: i32 = -1;
pub const PZ_MISS: i32 = PZ_ERR_ARG;
pub const PZ_ERR_CAPACITY: i32 = -2;
pub const PZ_ERR_PANIC: i32 = -3;
pub const PZ_ERR_INVALID: i32 = -4;
pub const PZ_ERR_NOT_READY: i32 = -5;
pub const PZ_ERR_IO: i32 = -6;

/// Static metadata reported by a plugin.
#[derive(Clone, Copy, Debug)]
pub struct PluginInfo {
    pub name: &'static str,
    pub version: u32,
    pub abi_version: u32,
}

/// Registration surface available to a plugin during app construction.
///
/// Services are type-keyed. A plugin may only register mutable state through
/// interior mutability; the app itself is immutable after construction.
pub trait PluginHost {
    fn add_service(&mut self, service: Box<dyn Any + Send + Sync>);

    /// Read a service registered by an earlier plugin (for dependencies
    /// such as LoadPlugin reading the loaded ChunkCache).
    fn get_service(&self, type_id: TypeId) -> Option<&(dyn Any + Send + Sync)>;
}

/// Contract implemented once by every feature crate.
pub trait AbiPlugin: Send + Sync + 'static {
    fn info(&self) -> PluginInfo;
    fn install(&self, host: &mut dyn PluginHost);
}
