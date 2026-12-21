package me.mrscopes.beans.disguise;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Staff alternate profiles, kept in plugins/beans/disguises.json (not Skript variables: the login
 * thread reads them, and Skript's variables are main thread only).
 *
 * Each staff account (their real UUID) owns a list of alts: a name, a UUID and maybe a skin. The
 * active one is who they log in as. An alt is a whole other player to the server: its UUID keys
 * the vanilla player data and every Skript variable, so it has its own money, items and levels.
 */
final class Profiles {

    static final class Alt {
        String name;
        String uuid;
        @Nullable String skinValue;
        @Nullable String skinSignature;
        @Nullable String skinFrom;
        /**
         * Only its group's permissions (no op), as a player of that rank would have. Otherwise
         * (staff mode) it works with its owner's permissions and op. Its group itself is a Skript
         * variable under its UUID, like anyone's.
         */
        boolean groupOnly;

        UUID id() {
            return UUID.fromString(uuid);
        }
    }

    static final class Owner {
        /** Their real name, as of their last login (for /disguises while they're away). */
        String name;
        /** The alt they log in as, or null for their own account. */
        @Nullable String active;
        List<Alt> alts = new ArrayList<>();

        @Nullable Alt alt(UUID id) {
            for (Alt alt : alts) if (alt.uuid.equals(id.toString())) return alt;
            return null;
        }

        @Nullable Alt alt(String name) {
            for (Alt alt : alts) if (alt.name.equalsIgnoreCase(name)) return alt;
            return null;
        }

        @Nullable Alt activeAlt() {
            return active == null ? null : alt(UUID.fromString(active));
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<UUID, Owner> OWNERS = new ConcurrentHashMap<>();
    /** alt uuid -> its owner's real uuid */
    private static final Map<UUID, UUID> ALT_OWNERS = new ConcurrentHashMap<>();
    private static Path file;

    private Profiles() {}

    static void load(Plugin plugin) {
        file = plugin.getDataFolder().toPath().resolve("disguises.json");
        OWNERS.clear();
        ALT_OWNERS.clear();
        if (!Files.exists(file)) return;
        try {
            Map<String, Owner> read = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    new TypeToken<Map<String, Owner>>() {}.getType());
            if (read == null) return;
            for (Map.Entry<String, Owner> entry : read.entrySet()) {
                UUID owner = UUID.fromString(entry.getKey());
                OWNERS.put(owner, entry.getValue());
                for (Alt alt : entry.getValue().alts) ALT_OWNERS.put(alt.id(), owner);
            }
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().warning("Couldn't read disguises.json: " + exception.getMessage());
        }
    }

    /** Writes the file (to a temp file first, so a crash mid-write can't lose it). */
    static synchronized void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Map<String, Owner> out = new java.util.TreeMap<>();
            for (Map.Entry<UUID, Owner> entry : OWNERS.entrySet()) out.put(entry.getKey().toString(), entry.getValue());
            Path temp = file.resolveSibling("disguises.json.tmp");
            Files.writeString(temp, GSON.toJson(out), StandardCharsets.UTF_8);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException exception) {
            org.bukkit.Bukkit.getLogger().warning("Couldn't save disguises.json: " + exception.getMessage());
        }
    }

    static @Nullable Owner owner(UUID real) {
        return OWNERS.get(real);
    }

    static Owner ownerOrNew(UUID real, String name) {
        Owner owner = OWNERS.computeIfAbsent(real, ignored -> new Owner());
        owner.name = name;
        return owner;
    }

    static Map<UUID, Owner> owners() {
        return OWNERS;
    }

    /** The real account an alt belongs to, or null when this UUID isn't an alt. */
    static @Nullable UUID ownerOf(UUID alt) {
        return ALT_OWNERS.get(alt);
    }

    static void addAlt(UUID real, Alt alt) {
        Owner owner = OWNERS.get(real);
        owner.alts.add(alt);
        ALT_OWNERS.put(alt.id(), real);
    }

    static void removeAlt(UUID real, Alt alt) {
        Owner owner = OWNERS.get(real);
        if (owner == null) return;
        owner.alts.remove(alt);
        ALT_OWNERS.remove(alt.id());
        if (alt.uuid.equals(owner.active)) owner.active = null;
    }

    /** Whether any staff member already has an alt with this name. */
    static boolean nameTaken(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (Owner owner : OWNERS.values()) {
            for (Alt alt : owner.alts) if (alt.name.toLowerCase(Locale.ROOT).equals(lower)) return true;
            if (owner.name != null && owner.name.toLowerCase(Locale.ROOT).equals(lower)) return true;
        }
        return false;
    }

    static boolean uuidTaken(UUID id) {
        return ALT_OWNERS.containsKey(id) || OWNERS.containsKey(id);
    }
}
