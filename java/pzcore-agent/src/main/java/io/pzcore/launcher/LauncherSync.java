package io.pzcore.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Java-only launcher sync (no PS1/BAT).
 * Patches ProjectZomboid64.json vmArgs based on PzCore mod toggle + config.
 *
 * Commands: apply, disable, status, guard
 */
public final class LauncherSync {
    private static final String NATIVE_ARG = "--enable-native-access=ALL-UNNAMED";
    private static final Pattern HEAP = Pattern.compile("^-(Xmx|Xms)(.+)$", Pattern.CASE_INSENSITIVE);

    private final Path home = Path.of(System.getProperty("user.home"));
    private final Path zomboidDir = home.resolve("Zomboid");
    private final Path pzcoreDir = zomboidDir.resolve("PzCore");
    private final Path configJson = pzcoreDir.resolve("config.json");
    private final Path configIni = pzcoreDir.resolve("config.ini");
    private final Path stateJson = pzcoreDir.resolve("state.json");
    private final Path legacyState = pzcoreDir.resolve("guard-state.txt");
    private final Path modsList = zomboidDir.resolve("mods").resolve("default.txt");
    private final Path defaultAgentJar = pzcoreDir.resolve("pzcore-agent.jar");
    private final Path gameDirOverride;

    public LauncherSync() { this(null); }
    public LauncherSync(Path gameDirOverride) { this.gameDirOverride = gameDirOverride; }

    public static void main(String[] args) throws Exception {
        String cmd = args.length == 0 ? "apply" : args[0].trim().toLowerCase();
        Path gameDir = null;
        for (int i = 1; i < args.length; i++) {
            if ("--game-dir".equals(args[i]) && i + 1 < args.length) { gameDir = Path.of(args[++i]); }
            else if (args[i].startsWith("--game-dir=")) { gameDir = Path.of(args[i].substring("--game-dir=".length())); }
        }
        LauncherSync s = new LauncherSync(gameDir);
        switch (cmd) {
            case "apply" -> { s.sync(false); System.out.println("[PzCore] apply done"); }
            case "disable" -> { s.sync(true); System.out.println("[PzCore] disable done"); }
            case "status" -> s.status();
            case "guard" -> s.guardLoop();
            case "install-guard" -> s.installGuard();
            case "uninstall-guard" -> s.uninstallGuard();
            default -> {
                System.err.println("Usage: LauncherSync [apply|disable|status|guard|install-guard|uninstall-guard] [--game-dir <path>]");
                System.exit(2);
            }
        }
    }

    void guardLoop() throws Exception {
        log("guard started (java)");
        while (true) {
            try { sync(false); } catch (Throwable t) { log("sync failed: " + t); }
            Thread.sleep(2000L);
        }
    }

    void status() throws Exception {
        System.out.println("enabled=" + isModEnabled());
        System.out.println("game=" + findGameDir());
        System.out.println("config=" + loadConfig());
        State st = loadState();
        System.out.println("state={addedNativeAccess=" + st.addedNativeAccess + ", originalXmx=" + st.originalXmx
            + ", addedXmx=" + st.addedXmx + ", originalXms=" + st.originalXms + ", addedXms=" + st.addedXms + "}");
    }

    void installGuard() throws Exception {
        // No PS1/BAT: register a per-user scheduled task that runs the Java guard.
        String javaw = javawPath();
        String jar = defaultAgentJar.toAbsolutePath().toString();
        String tr = "\\\"" + javaw + "\\\" -jar \\\"" + jar + "\\\" guard";
        // schtasks is a Windows system command (no script file needed).
        ProcessBuilder pb = new ProcessBuilder("schtasks", "/Create", "/F", "/TN", "PzCore Guard",
            "/SC", "ONLOGON", "/RL", "LIMITED", "/TR", tr);
        pb.inheritIO();
        int rc = pb.start().waitFor();
        if (rc != 0) throw new IOException("schtasks create failed rc=" + rc);
        // start it now
        new ProcessBuilder("schtasks", "/Run", "/TN", "PzCore Guard").inheritIO().start().waitFor();
        log("java guard scheduled task installed");
    }

    void uninstallGuard() throws Exception {
        new ProcessBuilder("schtasks", "/End", "/TN", "PzCore Guard").inheritIO().start().waitFor();
        ProcessBuilder pb = new ProcessBuilder("schtasks", "/Delete", "/F", "/TN", "PzCore Guard");
        pb.inheritIO();
        pb.start().waitFor();
        // also remove legacy Startup VBS if present
        Path vbs = home.resolve("AppData/Roaming/Microsoft/Windows/Start Menu/Programs/Startup/PzCore Guard.vbs");
        Files.deleteIfExists(vbs);
        log("java guard removed");
    }

    private String javawPath() {
        String home = System.getProperty("java.home");
        Path javaw = Path.of(home, "bin", "javaw.exe");
        if (Files.exists(javaw)) return javaw.toString();
        Path java = Path.of(home, "bin", "java.exe");
        if (Files.exists(java)) return java.toString();
        return "javaw";
    }

    synchronized void sync(boolean forceDisabled) throws Exception {
        Path game = findGameDir();
        if (game == null) { log("game directory not found; waiting"); return; }
        Path jsonPath = game.resolve("ProjectZomboid64.json");
        if (!Files.exists(jsonPath)) { log("missing " + jsonPath); return; }

        boolean enabled = !forceDisabled && (isModEnabled() || isServerTarget(jsonPath));
        Map<String, String> cfg = loadConfig();
        State state = loadState();
        String desiredXmx = heapArg("Xmx", cfg.getOrDefault("ram", ""));
        String desiredXms = heapArg("Xms", cfg.getOrDefault("xms", ""));

        String text = Files.readString(jsonPath, StandardCharsets.UTF_8);
        Object rootObj = MiniJson.parse(text);
        Map<String, Object> root = MiniJson.obj(rootObj);
        Object vm = root.get("vmArgs");
        if (!(vm instanceof List)) { log("vmArgs array not found"); return; }
        List<Object> vmArgs = MiniJson.arr(vm);

        List<String> args = new ArrayList<>();
        for (Object o : vmArgs) args.add(String.valueOf(o));

        List<String> out = new ArrayList<>();
        boolean sawNative = false;
        boolean sawXmx = false;
        boolean sawXms = false;

        for (String arg : args) {
            if (arg.startsWith("-javaagent:") && arg.contains("pzcore-agent.jar")) {
                continue; // always managed
            }
            if (arg.equals(NATIVE_ARG)) {
                if (!enabled && "1".equals(state.addedNativeAccess)) {
                    continue; // remove what we added
                }
                sawNative = true;
                out.add(arg);
                continue;
            }
            Matcher m = HEAP.matcher(arg);
            if (m.matches()) {
                boolean isXmx = m.group(1).equalsIgnoreCase("Xmx");
                if (isXmx) sawXmx = true; else sawXms = true;
                String desired = isXmx ? desiredXmx : desiredXms;
                String original = isXmx ? state.originalXmx : state.originalXms;
                String added = isXmx ? state.addedXmx : state.addedXms;

                if (enabled && desired != null) {
                    if (original.isEmpty() && added.isEmpty()) {
                        if (isXmx) state.originalXmx = arg; else state.originalXms = arg;
                    }
                    out.add(desired);
                    if (isXmx) state.addedXmx = desired; else state.addedXms = desired;
                    continue;
                } else {
                    // disabled OR no desired value configured: restore original if we have one
                    if (!original.isEmpty()) {
                        out.add(original);
                        if (isXmx) { state.originalXmx = ""; state.addedXmx = ""; }
                        else { state.originalXms = ""; state.addedXms = ""; }
                        continue;
                    }
                    if (!added.isEmpty() && arg.equals(added)) {
                        // we added it but have no original to restore; remove it
                        if (isXmx) state.addedXmx = ""; else state.addedXms = "";
                        continue;
                    }
                }
                out.add(arg);
                continue;
            }
            out.add(arg);
        }

        if (enabled && desiredXmx != null && !sawXmx) { out.add(desiredXmx); state.addedXmx = desiredXmx; }
        if (enabled && desiredXms != null && !sawXms) { out.add(desiredXms); state.addedXms = desiredXms; }

        // If enabled but no desired configured and we previously overrode, restore is handled above only when
        // the arg was present. If absent, clear stale markers.
        if (!enabled || desiredXmx == null) { if (state.originalXmx.isEmpty()) state.addedXmx = ""; }
        if (!enabled || desiredXms == null) { if (state.originalXms.isEmpty()) state.addedXms = ""; }
        if (!enabled) { state.addedXmx = ""; state.addedXms = ""; state.addedNativeAccess = "0"; }

        if (enabled) {
            if (!sawNative) { out.add(NATIVE_ARG); state.addedNativeAccess = "1"; }
            if (Files.exists(defaultAgentJar)) {
                out.add("-javaagent:" + defaultAgentJar.toAbsolutePath().toString().replace('\\', '/'));
            } else {
                log("agent jar missing, not enabling: " + defaultAgentJar);
            }
        }

        root.put("vmArgs", new ArrayList<Object>(out));
        String newText = MiniJson.pretty(root);
        MiniJson.parse(newText); // sanity

        if (!newText.equals(text)) {
            Path backup = jsonPath.resolveSibling(jsonPath.getFileName().toString() + ".pzcore-backup");
            if (!Files.exists(backup)) Files.copy(jsonPath, backup);
            atomicWrite(jsonPath, newText);
            log("launcher updated enabled=" + enabled + " ram=" + cfg.getOrDefault("ram", "") + " xms=" + cfg.getOrDefault("xms", ""));
        }

        patchServerBat(game.resolve("StartServer64.bat"), enabled);
        patchServerBat(game.resolve("StartServer64_nosteam.bat"), enabled);
        saveState(state);
    }

    private void patchServerBat(Path bat, boolean enabled) {
        if (!Files.exists(bat)) return;
        try {
            String text = Files.readString(bat, StandardCharsets.UTF_8);
            String orig = text;
            // remove previous pzcore agent/native-access args
            text = text.replaceAll("\\s+-javaagent:[^\\s\"]*pzcore-agent\\.jar", "");
            text = text.replaceAll("\\s+--enable-native-access=ALL-UNNAMED", "");
            if (enabled && Files.exists(defaultAgentJar)) {
                String args = " -javaagent:" + defaultAgentJar.toAbsolutePath().toString().replace('\\','/') + " --enable-native-access=ALL-UNNAMED";
                if (text.contains("-cp %PZ_CLASSPATH%")) {
                    text = text.replace("-cp %PZ_CLASSPATH%", args + " -cp %PZ_CLASSPATH%");
                } else if (text.contains("-cp %PZ_CLASSPATH%".toLowerCase())) {
                    // unlikely
                }
            }
            if (!text.equals(orig)) {
                Path backup = bat.resolveSibling(bat.getFileName().toString() + ".pzcore-backup");
                if (!Files.exists(backup)) Files.copy(bat, backup);
                atomicWrite(bat, text);
                log("patched server bat: " + bat.getFileName());
            }
        } catch (Throwable t) {
            log("bat patch failed (" + bat.getFileName() + "): " + t);
        }
    }

    private Map<String, String> loadConfig() throws IOException {
        Map<String, String> cfg = new LinkedHashMap<>();
        cfg.put("ram", "");
        cfg.put("xms", "");
        // Prefer config.json, fallback to legacy config.ini.
        if (Files.exists(configJson)) {
            try {
                Object o = MiniJson.parse(Files.readString(configJson, StandardCharsets.UTF_8));
                Map<String, Object> m = MiniJson.obj(o);
                // support flat {ram,xms} or {desired:{ram,xms}}
                Map<String, Object> src = m;
                if (m.get("desired") instanceof Map) src = MiniJson.obj(m.get("desired"));
                if (src.get("ram") != null) cfg.put("ram", String.valueOf(src.get("ram")).trim());
                if (src.get("xms") != null) cfg.put("xms", String.valueOf(src.get("xms")).trim());
            } catch (Throwable t) { log("config.json read failed: " + t); }
            return cfg;
        }
        if (Files.exists(configIni)) {
            for (String line : Files.readAllLines(configIni, StandardCharsets.UTF_8)) {
                String trim = line.trim();
                if (trim.isEmpty() || trim.startsWith("#") || trim.startsWith(";")) continue;
                int eq = trim.indexOf('=');
                if (eq <= 0) continue;
                String key = trim.substring(0, eq).trim().toLowerCase();
                String val = trim.substring(eq + 1).trim();
                if (cfg.containsKey(key)) cfg.put(key, val);
            }
        }
        return cfg;
    }

    static final class State {
        String addedNativeAccess = "0";
        String originalXmx = "";
        String addedXmx = "";
        String originalXms = "";
        String addedXms = "";
    }

    private State loadState() throws IOException {
        State s = new State();
        Path path = Files.exists(stateJson) ? stateJson : (Files.exists(legacyState) ? legacyState : null);
        if (path == null) return s;
        try {
            String raw = Files.readString(path, StandardCharsets.UTF_8).trim();
            if (raw.startsWith("{")) {
                Map<String, Object> m = MiniJson.obj(MiniJson.parse(raw));
                s.addedNativeAccess = str(m, "addedNativeAccess", "0");
                s.originalXmx = str(m, "originalXmx", "");
                s.addedXmx = str(m, "addedXmx", "");
                s.originalXms = str(m, "originalXms", "");
                s.addedXms = str(m, "addedXms", "");
                return s;
            }
            for (String line : raw.split("\\R")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                switch (k) {
                    case "addedNativeAccess" -> s.addedNativeAccess = v;
                    case "originalXmx" -> s.originalXmx = v;
                    case "addedXmx" -> s.addedXmx = v;
                    case "originalXms" -> s.originalXms = v;
                    case "addedXms" -> s.addedXms = v;
                    default -> { }
                }
            }
        } catch (Throwable t) { log("state read failed: " + t); }
        return s;
    }

    private void saveState(State s) throws IOException {
        Files.createDirectories(pzcoreDir);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("addedNativeAccess", s.addedNativeAccess);
        m.put("originalXmx", s.originalXmx);
        m.put("addedXmx", s.addedXmx);
        m.put("originalXms", s.originalXms);
        m.put("addedXms", s.addedXms);
        atomicWrite(stateJson, MiniJson.pretty(m));
        if (Files.exists(legacyState)) {
            try { Files.deleteIfExists(legacyState); } catch (Exception ignored) { }
        }
    }

    private static String str(Map<String, Object> m, String k, String def) {
        Object v = m.get(k);
        return v == null ? def : String.valueOf(v);
    }

    private boolean isModEnabled() throws IOException {
        if (!Files.exists(modsList)) return false;
        String text = Files.readString(modsList, StandardCharsets.UTF_8);
        return Pattern.compile("(?i)(^|[^A-Za-z0-9_])PzCore([^A-Za-z0-9_]|$)").matcher(text).find();
    }

    private boolean isServerTarget(Path jsonPath) {
        try {
            String p = jsonPath.toAbsolutePath().toString().toLowerCase();
            if (p.contains("dedicated server")) return true;
            String text = Files.readString(jsonPath, StandardCharsets.UTF_8);
            return text.contains("zombie/network/GameServer") || text.contains("zombie.network.GameServer");
        } catch (Exception ignored) {
            return false;
        }
    }

    private Path findGameDir() {
        if (gameDirOverride != null) {
            Path p = gameDirOverride.toAbsolutePath().normalize();
            return Files.exists(p.resolve("ProjectZomboid64.json")) ? p : p; // return anyway; sync() will report missing
        }
        List<Path> candidates = new ArrayList<>();
        candidates.add(Path.of("C:/Program Files (x86)/Steam/steamapps/common/ProjectZomboid"));
        candidates.add(Path.of("C:/Program Files (x86)/Steam/steamapps/common/Project Zomboid Dedicated Server"));
        List<Path> vdfs = List.of(
            Path.of("C:/Program Files (x86)/Steam/steamapps/libraryfolders.vdf"),
            home.resolve("AppData/Local/Steam/steamapps/libraryfolders.vdf")
        );
        for (Path vdf : vdfs) {
            if (!Files.exists(vdf)) continue;
            try {
                String raw = Files.readString(vdf, StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("\"path\"\\s+\"([^\"]+)\"").matcher(raw);
                while (m.find()) {
                    String lib = m.group(1).replace("\\\\", "\\");
                    candidates.add(Path.of(lib, "steamapps/common/ProjectZomboid"));
                    candidates.add(Path.of(lib, "steamapps/common/Project Zomboid Dedicated Server"));
                }
            } catch (Exception ignored) { }
        }
        for (Path c : candidates) {
            if (Files.exists(c.resolve("ProjectZomboid64.json"))) return c.toAbsolutePath().normalize();
        }
        return null;
    }

    private static String heapArg(String name, String value) {
        if (value == null) return null;
        String v = value.trim().toLowerCase();
        if (v.isEmpty()) return null;
        if (v.matches("^[0-9]+$")) v = v + "m";
        if (!v.matches("^[0-9]+[kmg]$")) {
            System.err.println("[PzCore] ignored invalid heap value for " + name + ": " + value);
            return null;
        }
        return "-" + name + v;
    }

    private static void atomicWrite(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        Path tmp = path.resolveSibling(path.getFileName().toString() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void log(String msg) {
        System.out.println("[PzCore] " + msg);
        try {
            Path dir = Path.of(System.getProperty("user.home"), "Zomboid", "PzCore");
            Files.createDirectories(dir);
            Path log = dir.resolve("guard.log");
            String line = "[" + java.time.LocalDateTime.now().withNano(0) + "] " + msg + System.lineSeparator();
            Files.writeString(log, line, StandardCharsets.UTF_8,
                Files.exists(log) ? java.nio.file.StandardOpenOption.APPEND : java.nio.file.StandardOpenOption.CREATE);
        } catch (Exception ignored) { }
    }
}
