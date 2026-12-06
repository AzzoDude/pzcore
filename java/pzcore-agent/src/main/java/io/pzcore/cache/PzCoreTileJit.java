package io.pzcore.cache;


import io.pzcore.agent.PzCoreLog;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/**
 * Lets C1 compile IsoWorld.LoadTileDefinitions.
 *
 * The tile-definition reader is large enough that C1 bails out ("out of virtual
 * registers") and C2's OSR compile takes longer than the pass itself, so it
 * runs interpreted. A compiler directive that disables inlining *into* that
 * method only lets C1 finish; it cannot change what the method does.
 *
 * Added through the DiagnosticCommand MBean on a daemon thread so JMX startup
 * stays off the boot path. Disable with -Dpzcore.tilejit=off.
 */
public final class PzCoreTileJit {
    private static final String DIRECTIVE =
        "[{ match: \"zombie/iso/IsoWorld.LoadTileDefinitions\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/characters/IsoPlayer.<init>\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/characters/IsoLivingCharacter.<init>\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/characters/IsoGameCharacter.<init>\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/iso/IsoMovingObject.<init>\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/iso/IsoObject.<init>\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/characters/action/ActionGroup.getActionGroup\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/characters/action/ActionGroup.load\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/characters/action/ActionState.load\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/iso/IsoWorld.init\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/iso/IsoMetaGrid.CreateStep1\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/iso/IsoMetaGrid.CreateStep2\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/iso/IsoMetaGrid.loadCells\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/Lua/Event.trigger\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"zombie/Lua/LuaEventManager.triggerEvent\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"se/krka/kahlua/vm/KahluaThread.call\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } },"
            + "{ match: \"se/krka/kahlua/vm/KahluaThread.callJava\","
            + " c1: { inline: \"-*.*\" }, c2: { inline: \"-*.*\" } }]";

    private PzCoreTileJit() {}

    public static void install() {
        if ("off".equals(System.getProperty("pzcore.tilejit"))) {
            return;
        }

        Thread thread = new Thread(PzCoreTileJit::add, "pzcore-tilejit");
        thread.setDaemon(true);
        thread.start();
    }

    /** Reads the leading count from "N compiler directives added". */
    private static int addedCount(String answer) {
        int space = answer.indexOf(' ');
        if (space <= 0) {
            return 0;
        }
        try {
            return Integer.parseInt(answer.substring(0, space));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void add() {
        Path file = null;
        try {
            file = Files.createTempFile("pzcore-tilejit", ".json");
            Files.writeString(file, DIRECTIVE, StandardCharsets.UTF_8);

            MBeanServer server = ManagementFactory.getPlatformMBeanServer();
            ObjectName dcmd = new ObjectName(
                "com.sun.management:type=DiagnosticCommand"
            );
            Object out = server.invoke(
                dcmd,
                "compilerDirectivesAdd",
                new Object[] { new String[] { file.toString() } },
                new String[] { String[].class.getName() }
            );

            String answer = String.valueOf(out).trim();
            if (addedCount(answer) > 0) {
                PzCoreLog.info("tilejit: " + answer);
            } else {
                PzCoreLog.warn("tilejit unavailable: " + answer);
            }
        } catch (Throwable t) {
            PzCoreLog.warn("tilejit unavailable: " + t);
        } finally {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
