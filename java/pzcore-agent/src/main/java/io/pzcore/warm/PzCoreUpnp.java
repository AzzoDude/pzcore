package io.pzcore.warm;

import io.pzcore.agent.PzCoreLog;
import java.lang.reflect.Method;

/**
 * Bounds the dedicated server's UPnP discovery.
 *
 * {@code GameServer.main} calls {@code PortMapper.discover()} synchronously
 * before it initialises server systems. When no UPnP gateway answers, the
 * native discovery blocks for ~11 seconds, which is pure boot latency for the
 * majority of servers behind a router that does not speak UPnP.
 *
 * Running the call on a daemon thread and waiting a short bounded time keeps
 * automatic port forwarding working when the gateway answers quickly, while a
 * silent gateway costs a couple of seconds instead of eleven. Configure with
 * {@code -Dpzcore.upnp.timeoutMs=N} (0 restores stock behaviour).
 */
public final class PzCoreUpnp {
    private static final long DEFAULT_TIMEOUT_MS = 1000L;

    private static volatile Method discover;
    private static volatile boolean resolved;

    private PzCoreUpnp() {}

    /** Drop-in replacement for {@code PortMapper.discover()}. */
    public static boolean discoverWithTimeout() {
        long timeout = Long.getLong("pzcore.upnp.timeoutMs", DEFAULT_TIMEOUT_MS);
        Method method = method();
        if (method == null) {
            return false;
        }
        if (timeout <= 0) {
            return invoke(method);
        }

        boolean[] result = new boolean[1];
        Thread worker = new Thread(
            () -> result[0] = invoke(method), "pzcore-upnp"
        );
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();

        try {
            worker.join(timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        if (worker.isAlive()) {
            PzCoreLog.warn(
                "UPnP discovery exceeded " + timeout
                    + "ms; continuing without automatic port mapping"
            );
            return false;
        }
        return result[0];
    }

    private static boolean invoke(Method method) {
        try {
            return Boolean.TRUE.equals(method.invoke(null));
        } catch (Throwable t) {
            return false;
        }
    }

    private static Method method() {
        if (resolved) {
            return discover;
        }
        resolved = true;
        try {
            Class<?> mapper = Class.forName("zombie.core.znet.PortMapper");
            discover = mapper.getMethod("discover");
        } catch (Throwable ignored) {
            // No PortMapper on this build; skip UPnP.
        }
        return discover;
    }
}
