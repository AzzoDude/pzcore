use pzcore_chunk::ChunkPlugin;
use pzcore_core::App;
use pzcore_load::LoadPlugin;
use pzcore_render::RenderPlugin;
use pzcore_sim::SimPlugin;
use std::sync::OnceLock;

static APP: OnceLock<App> = OnceLock::new();

/// Builds the native application once and returns the shared instance.
///
/// This is the only place that knows the full plugin list. Feature crates
/// never depend on the final cdylib.
pub fn app() -> &'static App {
    APP.get_or_init(|| {
        let mut app = App::new();
        app.add_plugin(ChunkPlugin)
            .add_plugin(LoadPlugin)
            .add_plugin(SimPlugin)
            .add_plugin(RenderPlugin);
        app
    })
}
