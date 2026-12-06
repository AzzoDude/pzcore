package io.pzcore.warm;


import io.pzcore.agent.PzCoreLog;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Runs a small, side-effect-free Lua workload on the game thread while the
 * main menu is up, so the Kahlua interpreter and the Lua compiler are already
 * compiled when a save loads.
 *
 * The cold OnLoadMapZones pass costs ~2 s more than a warm reload doing the
 * same work. That is not file I/O or cache misses: the Kahlua interpreter loop
 * is large, C1 gives up compiling it and it has not reached the C2 threshold
 * yet, so the zone loop runs interpreted on the first load. Executing this
 * table/ipairs loop at the menu warms exactly those interpreter paths without
 * touching world, save or mod state.
 *
 * The script only uses locals and builtins; it defines no globals and fires no
 * events. Called from MainScreenState.update(); disable with
 * -Dpzcore.luawarm=off.
 */
public final class PzCoreLuaWarm {
    private static volatile boolean done;

    private static final String SCRIPT =
        "local function pzcoreWarm(n)\n"
            + "  local t = {}\n"
            + "  for i = 1, n do\n"
            + "    t[i] = { type = \"TownZone\", x = i, y = i,"
            + " w = 2, h = 2, name = \"z\" .. i }\n"
            + "  end\n"
            + "  local acc = 0\n"
            + "  for pass = 1, 40 do\n"
            + "    for k, v in ipairs(t) do\n"
            + "      if v.type ~= \"Vegitation\" and v.type ~= \"Forest\" then\n"
            + "        acc = acc + v.x + v.y\n"
            + "      end\n"
            + "    end\n"
            + "  end\n"
            + "  return acc\n"
            + "end\n"
            + "local a = pzcoreWarm(1200)\n"
            + "local b = pzcoreWarm(1200)\n"
            + "return a + b\n";

    private PzCoreLuaWarm() {}

    /** Called once per menu frame from MainScreenState.update(). */
    public static void tick() {
        if (done) {
            return;
        }
        if ("off".equals(System.getProperty("pzcore.luawarm"))) {
            done = true;
            return;
        }

        try {
            ClassLoader loader = PzCoreLuaWarm.class.getClassLoader();
            Class<?> manager = Class.forName(
                "zombie.Lua.LuaManager", false, loader
            );
            Field threadField = manager.getField("thread");
            Field envField = manager.getField("env");
            Object thread = threadField.get(null);
            Object env = envField.get(null);
            if (thread == null || env == null) {
                // Lua is not initialised yet; try again next frame.
                return;
            }

            Class<?> table = Class.forName(
                "se.krka.kahlua.vm.KahluaTable", false, loader
            );
            Method rawget = table.getMethod("rawget", Object.class);
            if (rawget.invoke(env, "ipairs") == null) {
                // Builtins are not registered yet; try again next frame.
                return;
            }

            Class<?> compiler = Class.forName(
                "se.krka.kahlua.luaj.compiler.LuaCompiler", false, loader
            );
            Class<?> threadClass = Class.forName(
                "se.krka.kahlua.vm.KahluaThread", false, loader
            );

            Method loadstring = compiler.getMethod(
                "loadstring", String.class, String.class, table
            );
            Method call = threadClass.getMethod(
                "pcall", Object.class, Object[].class
            );

            // Do not let the synthetic chunk go through the event rewrite.
            Field rewrite = compiler.getField("rewriteEvents");
            boolean oldRewrite = rewrite.getBoolean(null);
            rewrite.setBoolean(null, false);

            // Set before running so a failure never retries every frame.
            done = true;
            long start = System.nanoTime();
            Object closure;
            try {
                closure = loadstring.invoke(null, SCRIPT, "pzcore-warm", env);
            } finally {
                rewrite.setBoolean(null, oldRewrite);
            }
            Object result = call.invoke(thread, closure, new Object[0]);
            PzCoreLog.info(
                "lua warm result=" + java.util.Arrays.toString((Object[]) result)
                    + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
            );
        } catch (Throwable t) {
            done = true;
            PzCoreLog.warn("lua warm skipped: " + t);
        }
    }
}
