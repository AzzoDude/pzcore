package io.pzcore.meta;


import io.pzcore.agent.PzCoreLog;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parallel replacement for IsoMetaGrid.loadCells.
 *
 * Every save has ~4,000 one-byte metacell_*.bin files. The stock loader opens
 * and reads them one at a time under the shared SliceY buffer lock. The cells
 * are independent, so this reads and applies them on a small pool.
 */
public final class PzCoreMetaGrid {
    private PzCoreMetaGrid() {}

    public static boolean loadCellsFast(
        Object grid,
        String path,
        String filter,
        Object loadMethod
    ) {
        try {
            Class<?> fsClass = Class.forName("zombie.ZomboidFileSystem");
            Object fs = fsClass.getField("instance").get(null);
            String directoryName = (String) fsClass
                .getMethod("getFileNameInCurrentSave", String.class)
                .invoke(fs, path);

            File directory = new File(directoryName);
            Pattern pattern = Pattern.compile(filter);
            String[] files = directory.list(
                (dir, name) -> pattern.matcher(name).matches()
            );
            if (files == null) {
                return false;
            }

            Field minXField = grid.getClass().getField("minX");
            Field minYField = grid.getClass().getField("minY");
            int minX = minXField.getInt(grid);
            int minY = minYField.getInt(grid);

            Method getCellOrCreate = grid.getClass().getMethod(
                "getCellOrCreate", int.class, int.class
            );
            Method accept = loadMethod.getClass().getMethod(
                "accept", Object.class, Object.class, Object.class, Object.class
            );
            accept.setAccessible(true);

            int cores = Runtime.getRuntime().availableProcessors();
            int threads = Math.max(2, Math.min(cores - 2, 8));
            ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
                Thread thread = new Thread(r, "pzcore-metacells");
                thread.setDaemon(true);
                return thread;
            });

            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>(files.length);
            for (String name : files) {
                futures.add(pool.submit(() -> {
                    try {
                        Matcher matcher = pattern.matcher(name);
                        if (!matcher.matches() || matcher.groupCount() < 2) {
                            return;
                        }
                        int cellX = Integer.parseInt(matcher.group(1));
                        int cellY = Integer.parseInt(matcher.group(2));
                        byte[] bytes = Files.readAllBytes(
                            new File(directory, name).toPath()
                        );
                        Object cell = getCellOrCreate.invoke(
                            grid, cellX - minX, cellY - minY
                        );
                        accept.invoke(
                            loadMethod,
                            cell,
                            grid,
                            ByteBuffer.wrap(bytes),
                            Integer.valueOf(-1)
                        );
                    } catch (Throwable ignored) {
                        // Stock skips a file it cannot read; do the same.
                    }
                }));
            }

            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (Throwable ignored) {
                    // A single cell failure does not fail the load.
                }
            }
            pool.shutdownNow();

            PzCoreLog.info(
                "metaCells parallel files=" + files.length
                    + " threads=" + threads
                    + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
            );
            return true;
        } catch (Throwable t) {
            PzCoreLog.warn("parallel loadCells disabled: " + t);
            return false;
        }
    }
}
