use pzcore_abi::{AbiPlugin, PluginHost, PluginInfo};
use std::any::{Any, TypeId};
use std::collections::HashMap;

/// Lightweight plugin host for the native side.
///
/// It is built exactly once, before any export runs, and is immutable after
/// that. Plugins own their state behind interior mutability, so FFI calls can
/// access services concurrently without locking the whole app.
pub struct App {
    plugins: Vec<PluginInfo>,
    services: HashMap<TypeId, Box<dyn Any + Send + Sync>>,
}

impl App {
    pub fn new() -> Self {
        Self {
            plugins: Vec::new(),
            services: HashMap::new(),
        }
    }

    pub fn add_plugin<P: AbiPlugin>(&mut self, plugin: P) -> &mut Self {
        let info = plugin.info();
        plugin.install(self);
        self.plugins.push(info);
        self
    }

    pub fn plugins(&self) -> &[PluginInfo] {
        &self.plugins
    }

    pub fn service<T: Send + Sync + 'static>(&self) -> Option<&T> {
        self.services
            .get(&TypeId::of::<T>())
            .and_then(|service| service.downcast_ref::<T>())
    }
}

impl Default for App {
    fn default() -> Self {
        Self::new()
    }
}

impl PluginHost for App {
    fn add_service(&mut self, service: Box<dyn Any + Send + Sync>) {
        let type_id = service.as_ref().type_id();

        if self.services.insert(type_id, service).is_some() {
            panic!("duplicate service registered in PzCore App");
        }
    }

    fn get_service(&self, type_id: TypeId) -> Option<&(dyn Any + Send + Sync)> {
        self.services.get(&type_id).map(|service| service.as_ref())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::any::Any;

    struct NumberPlugin;

    impl AbiPlugin for NumberPlugin {
        fn info(&self) -> PluginInfo {
            PluginInfo {
                name: "number",
                version: 1,
                abi_version: 1,
            }
        }

        fn install(&self, host: &mut dyn PluginHost) {
            host.add_service(Box::new(42u32));
        }
    }

    struct TextPlugin;

    impl AbiPlugin for TextPlugin {
        fn info(&self) -> PluginInfo {
            PluginInfo {
                name: "text",
                version: 2,
                abi_version: 1,
            }
        }

        fn install(&self, host: &mut dyn PluginHost) {
            host.add_service(Box::new("pzcore"));
        }
    }

    #[test]
    fn registers_plugins_and_services() {
        let mut app = App::new();
        app.add_plugin(NumberPlugin).add_plugin(TextPlugin);

        assert_eq!(app.plugins().len(), 2);
        assert_eq!(app.plugins()[0].name, "number");
        assert_eq!(app.plugins()[1].version, 2);
        assert_eq!(app.service::<u32>(), Some(&42));
        assert_eq!(app.service::<&'static str>(), Some(&"pzcore"));
        assert!(app.service::<i64>().is_none());
    }

    #[test]
    #[should_panic(expected = "duplicate service")]
    fn rejects_duplicate_services() {
        let mut app = App::new();
        app.add_plugin(NumberPlugin).add_plugin(NumberPlugin);
    }

    fn _assert_send_sync() {
        fn check<T: Send + Sync>() {}
        check::<App>();
    }

    fn _assert_any(_: Box<dyn Any + Send + Sync>) {}
}
