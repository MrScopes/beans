package me.mrscopes.beans.disguise;

import ch.njol.skript.variables.Variables;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.Lock;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Wipes everything a deleted alt left behind: every Skript variable with its UUID in the name
 * ({money::<uuid>}, {groups::<uuid>::*}...) or holding it as a value (a clan's member list...), and
 * its vanilla files (inventory and position, stats, advancements).
 *
 * Skript has no public way to list its variables, so this reads its own map (Variables'
 * package-private getVariablesHashMap, every global variable by full name) under its read lock, off
 * the main thread. Writers don't wait on that: Skript queues a change it can't lock for. The deletes
 * are on the main thread (Skript's own save thread writes them to variables.csv), the files are
 * deleted off it.
 */
final class Wipe {

    /** What a wipe would remove. */
    record Found(UUID id, List<String> byName, List<String> byValue, List<Path> files) {
        int total() {
            return byName.size() + byValue.size() + files.size();
        }
    }

    private Wipe() {}

    /** Finds an alt's data, off the main thread; {@code done} runs on the main thread (null: Skript couldn't be read). */
    static void scan(Plugin plugin, UUID id, Consumer<Found> done) {
        List<Path> folders = playerFolders();
        CompletableFuture.supplyAsync(() -> find(plugin, id, folders))
                .thenAccept(found -> Bukkit.getScheduler().runTask(plugin, () -> done.accept(found)));
    }

    /** Deletes what {@link #scan} found: the variables now, the files off the main thread. */
    static void wipe(Plugin plugin, Found found, Runnable done) {
        for (String name : found.byName) Variables.setVariable(name, null, null, false);
        for (String name : found.byValue) Variables.setVariable(name, null, null, false);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            for (Path file : found.files) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException exception) {
                    plugin.getLogger().warning("Couldn't delete " + file + ": " + exception.getMessage());
                }
            }
            Bukkit.getScheduler().runTask(plugin, done);
        });
    }

    private static Found find(Plugin plugin, UUID id, List<Path> folders) {
        String key = id.toString().toLowerCase(Locale.ROOT);
        List<String> byName = new ArrayList<>();
        List<String> byValue = new ArrayList<>();
        try {
            Method mapMethod = Variables.class.getDeclaredMethod("getVariablesHashMap");
            Method lockMethod = Variables.class.getDeclaredMethod("getReadLock");
            mapMethod.setAccessible(true);
            lockMethod.setAccessible(true);
            Lock lock = (Lock) lockMethod.invoke(null);
            lock.lock();
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> all = (Map<String, Object>) mapMethod.invoke(null);
                for (Map.Entry<String, Object> entry : all.entrySet()) {
                    String name = entry.getKey();
                    if (name.toLowerCase(Locale.ROOT).contains(key)) byName.add(name);
                    else if (entry.getValue() instanceof OfflinePlayer player && id.equals(player.getUniqueId())) byValue.add(name);
                }
            } finally {
                lock.unlock();
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            plugin.getLogger().warning("Couldn't read Skript's variables to wipe " + id + ": " + exception);
            return null;
        }
        byName.sort(null);
        byValue.sort(null);

        List<Path> files = new ArrayList<>();
        for (Path folder : folders) {
            if (!Files.isDirectory(folder)) continue;
            try (Stream<Path> list = Files.list(folder)) {
                list.filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).startsWith(key)).forEach(files::add);
            } catch (IOException exception) {
                plugin.getLogger().warning("Couldn't list " + folder + ": " + exception.getMessage());
            }
        }
        return new Found(id, byName, byValue, files);
    }

    /** Where vanilla keeps per-player files (26.x: world/players/..., older: world/playerdata...). */
    private static List<Path> playerFolders() {
        List<Path> folders = new ArrayList<>();
        World main = Bukkit.getWorlds().getFirst();
        // the level folder (26.x's world folder may be one of its dimensions, under it)
        for (Path world : List.of(Bukkit.getWorldContainer().toPath().resolve(main.getName()), main.getWorldFolder().toPath())) {
            for (String folder : List.of("players/data", "players/stats", "players/advancements", "playerdata", "stats", "advancements")) {
                Path path = world.resolve(folder).normalize();
                if (!folders.contains(path)) folders.add(path);
            }
        }
        return folders;
    }
}
