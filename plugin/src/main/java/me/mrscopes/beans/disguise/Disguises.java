package me.mrscopes.beans.disguise;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.action.DialogActionCallback;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Staff alternate profiles (/disguise, /disguises). A staff member can keep several alts, each a
 * name and UUID (and maybe a copied skin), and log in as any of them: the switch reconnects them
 * (a transfer when the server accepts transfers, otherwise a kick they reconnect from), and on the
 * way in {@link AsyncPlayerPreLoginEvent#setPlayerProfile} swaps the login profile for the alt's.
 *
 * So an alt is a whole other player to the server: its UUID keys the vanilla player data (items,
 * position) and every Skript variable ({money::%player%} and so on), and it shows the default rank.
 * It does get its owner's permissions (groups/permissions.sk asks disguiseOwner) and op, so staff
 * tools keep working. Switching can show or hide the leave message of who they were and the join
 * message of who they become.
 *
 * Online-mode chat signing checks the client's key against the player's UUID, which an alt's isn't:
 * {@link AltChat} (packetevents) drops that key and sends an alt's chat through unsigned.
 */
public final class Disguises implements Listener {

    static final String PERMISSION = "beans.mod";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final ClickCallback.Options ONCE = ClickCallback.Options.builder()
            .uses(1).lifetime(Duration.ofMinutes(10)).build();
    private static final long FLAG_MILLIS = 5 * 60_000;

    private static Plugin plugin;
    /** real uuid -> whether their next join (the switch) shows a join message, and until when */
    private static final Map<UUID, long[]> JOIN_FLAGS = new ConcurrentHashMap<>();
    /** players whose next quit (the switch) hides its message -> who they're switching to (staff see it) */
    private static final Map<UUID, String> HIDE_QUIT = new ConcurrentHashMap<>();
    /** alts we opped because their owner is op: deopped when they leave */
    private static final Set<UUID> OPPED = ConcurrentHashMap.newKeySet();
    /** real uuid -> a message for them once they're in (a switch that couldn't happen) */
    private static final Map<UUID, String> NOTICES = new ConcurrentHashMap<>();

    private Disguises() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Profiles.load(owner);
        Bukkit.getPluginManager().registerEvents(new Disguises(), owner);
        if (Bukkit.getPluginManager().isPluginEnabled("packetevents")) {
            AltChat.register();
        } else {
            owner.getLogger().warning("packetevents isn't enabled: on an online mode server, alts get kicked for their chat key");
        }
    }

    // ---------- who is who ----------

    /** The real account behind a player: their owner when they're an alt, else themselves. */
    static UUID realOf(Player player) {
        UUID owner = Profiles.ownerOf(player.getUniqueId());
        return owner != null ? owner : player.getUniqueId();
    }

    /** The real account behind an alt, or null when the player isn't one. */
    public static @Nullable OfflinePlayer ownerOf(Player player) {
        UUID owner = Profiles.ownerOf(player.getUniqueId());
        return owner == null ? null : Bukkit.getOfflinePlayer(owner);
    }

    /** Whether an alt has only its group's permissions (false for anyone who isn't an alt). */
    public static boolean groupOnly(Player player) {
        Profiles.Alt alt = altOf(player);
        return alt != null && alt.groupOnly;
    }

    /** The alt a player is playing as, or null when they're on their own account. */
    static @Nullable Profiles.Alt altOf(Player player) {
        UUID owner = Profiles.ownerOf(player.getUniqueId());
        Profiles.Owner profiles = owner == null ? null : Profiles.owner(owner);
        return profiles == null ? null : profiles.alt(player.getUniqueId());
    }

    /** Who may use /disguise: staff, and anyone on an alt (whatever its group gives them). */
    static boolean canUse(CommandSender sender) {
        return sender.hasPermission(PERMISSION)
                || sender instanceof Player player && Profiles.ownerOf(player.getUniqueId()) != null;
    }

    private static String realName(UUID real) {
        Profiles.Owner owner = Profiles.owner(real);
        if (owner != null && owner.name != null) return owner.name;
        String name = Bukkit.getOfflinePlayer(real).getName();
        return name != null ? name : real.toString();
    }

    // ---------- logging in ----------

    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        UUID real = event.getUniqueId();
        Profiles.Owner owner = Profiles.owner(real);
        if (owner == null) return;
        owner.name = event.getName();
        Profiles.Alt alt = owner.activeAlt();
        if (alt == null) return;
        Player sameName = Bukkit.getPlayerExact(alt.name);
        if (sameName != null) {
            NOTICES.put(real, "&cSomeone named &f" + alt.name + " &cis online, so you joined as yourself.");
            return;
        }
        PlayerProfile profile = Bukkit.createProfile(alt.id(), alt.name);
        if (alt.skinValue != null) profile.setProperty(new ProfileProperty("textures", alt.skinValue, alt.skinSignature));
        event.setPlayerProfile(profile);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoinEarly(PlayerJoinEvent event) {
        // before the scripts' own join (permissions sync): op like their owner, in staff mode
        Profiles.Alt alt = altOf(event.getPlayer());
        if (alt == null) return;
        applyOp(event.getPlayer(), alt);
        // never above its owner's rank (they may have been demoted since): down to the highest it may be
        UUID real = Profiles.ownerOf(alt.id());
        List<String> allowed = groups(real);
        String group = groupOf(alt);
        if (allowed.stream().noneMatch(group::equalsIgnoreCase)) {
            SkriptBridge.call("disguiseSetGroup", Bukkit.getOfflinePlayer(alt.id()), allowed.getFirst());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID real = realOf(player);
        boolean onAlt = Profiles.ownerOf(player.getUniqueId()) != null;
        String notice = NOTICES.remove(real);
        if (notice != null) Bukkit.getScheduler().runTaskLater(plugin, () -> player.sendMessage(LEGACY.deserialize(notice)), 20);

        if (onAlt && !staff(real)) {
            // not staff anymore: back to their own account
            Profiles.Owner owner = Profiles.owner(real);
            if (owner != null) owner.active = null;
            saveLater();
            JOIN_FLAGS.remove(real);
            event.joinMessage(null);
            HIDE_QUIT.put(player.getUniqueId(), realName(real));
            Bukkit.getScheduler().runTask(plugin, () -> player.kick(LEGACY.deserialize(
                    "&cProfiles are for staff.\n\n&7Reconnect to play as yourself.")));
            return;
        }

        long[] flag = JOIN_FLAGS.remove(real);
        if (flag != null && flag[1] > System.currentTimeMillis() && flag[0] == 0) {
            // hidden from players; staff still see it, marked
            Component message = event.joinMessage();
            event.joinMessage(null);
            tellStaff(message, onAlt ? "&dalt of &f" + realName(real) : "&fback from an alt", null);
        }
        if (onAlt) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline()) player.sendMessage(LEGACY.deserialize("&8[&dProfile&8] &7You're playing as &d"
                        + player.getName() + "&7. &8(/disguise)"));
            }, 40);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        String switchingTo = HIDE_QUIT.remove(player.getUniqueId());
        if (switchingTo != null) {
            Component message = event.quitMessage();
            event.quitMessage(null);
            tellStaff(message, "&fswitching to &d" + switchingTo, player);
        }
        if (OPPED.remove(player.getUniqueId())) player.setOp(false);
    }

    /** Whether a real account is staff (by the scripts' groups and permissions, so it works while they're on an alt). */
    private static boolean staff(UUID real) {
        OfflinePlayer account = Bukkit.getOfflinePlayer(real);
        Object allowed = SkriptBridge.has("disguiseAllowed") ? SkriptBridge.callValue("disguiseAllowed", account) : null;
        if (allowed instanceof Boolean value) return value;
        Player online = account.getPlayer();
        return account.isOp() || online != null && online.hasPermission(PERMISSION);
    }

    /** A hidden join or leave line, shown to staff only: "[Disguise] <line> (why)". */
    private static void tellStaff(@Nullable Component message, String why, @Nullable Player except) {
        if (message == null || PLAIN.serialize(message).isBlank()) return;
        Component line = LEGACY.deserialize("&8[&dDisguise&8] ").append(message)
                .append(LEGACY.deserialize(" &8(hidden: " + why + "&8)"));
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online != except && canUse(online)) online.sendMessage(line);
        }
    }

    /** Ops an alt like its owner in staff mode; takes op away in group-only mode. */
    private static void applyOp(Player player, Profiles.Alt alt) {
        UUID owner = Profiles.ownerOf(player.getUniqueId());
        boolean op = !alt.groupOnly && owner != null && Bukkit.getOfflinePlayer(owner).isOp();
        if (op && !player.isOp()) {
            player.setOp(true);
            OPPED.add(player.getUniqueId());
        } else if (!op && player.isOp()) {
            // an alt is never op on its own
            player.setOp(false);
            OPPED.remove(player.getUniqueId());
        }
    }

    // ---------- rank ----------

    /** The group an alt shows as (its own Skript group), "default" when it has none. */
    static String groupOf(Profiles.Alt alt) {
        Object group = SkriptBridge.get("group::" + alt.uuid);
        return group == null ? "default" : String.valueOf(group);
    }

    /** The groups a staff member's alts may show as, highest first: none above their own (unless they're op). */
    static List<String> groups(UUID real) {
        List<String> groups = new ArrayList<>();
        for (Object group : SkriptBridge.callValues("disguiseGroups", Bukkit.getOfflinePlayer(real))) groups.add(String.valueOf(group));
        if (groups.isEmpty()) groups.add("default");
        return groups;
    }

    /**
     * Sets the group an alt shows as and/or its permission mode (null: unchanged). When someone is
     * playing as it, its rank, permissions and op change right away, no reconnect.
     */
    static void setRank(CommandSender sender, Profiles.Alt alt, @Nullable String group, @Nullable Boolean groupOnly) {
        if (group != null) {
            String found = null;
            UUID real = Profiles.ownerOf(alt.id());
            for (String known : real == null ? List.<String>of() : groups(real)) if (known.equalsIgnoreCase(group)) found = known;
            if (found == null) {
                send(sender, "&cYou can't show as &f" + group + "&c: no such group, or it's above your own.");
                return;
            }
            if (!found.equalsIgnoreCase(groupOf(alt))) {
                SkriptBridge.call("disguiseSetGroup", Bukkit.getOfflinePlayer(alt.id()), found);
            }
        }
        if (groupOnly != null && groupOnly != alt.groupOnly) {
            alt.groupOnly = groupOnly;
            saveLater();
        }
        Player playing = Bukkit.getPlayer(alt.id());
        if (playing != null) {
            applyOp(playing, alt);
            SkriptBridge.call("disguiseSync", playing);
        }
        send(sender, "&d" + alt.name + " &7shows as &f" + groupOf(alt) + " &7with "
                + (alt.groupOnly ? "&fonly that group's permissions" : "&fyour staff permissions") + "&7."
                + (alt.groupOnly ? " &8(/disguise still works)" : ""));
    }

    // ---------- switching ----------

    /** Logs them back in as {@code target} (null: their own account). */
    static void switchTo(Player player, @Nullable Profiles.Alt target, boolean showLeave, boolean showJoin) {
        UUID real = realOf(player);
        Profiles.Owner owner = Profiles.owner(real);
        if (owner == null) owner = Profiles.ownerOrNew(real, player.getName());
        String next = target == null ? null : target.uuid;
        if (next == null ? owner.active == null && Profiles.ownerOf(player.getUniqueId()) == null
                : next.equals(player.getUniqueId().toString())) {
            send(player, "&7You're already playing as &f" + player.getName() + "&7.");
            return;
        }
        if (target != null && Bukkit.getPlayerExact(target.name) != null) {
            send(player, "&cSomeone named &f" + target.name + " &cis online right now.");
            return;
        }
        owner.active = next;
        saveLater();
        JOIN_FLAGS.put(real, new long[]{showJoin ? 1 : 0, System.currentTimeMillis() + FLAG_MILLIS});
        String name = target == null ? realName(real) : target.name;
        if (!showLeave) HIDE_QUIT.put(player.getUniqueId(), name);

        // a tick later: a dialog that called this closes first
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            InetSocketAddress host = player.getVirtualHost();
            if (Bukkit.getServer().isAcceptingTransfers() && host != null) {
                player.transfer(host.getHostString(), host.getPort());
            } else {
                player.kick(LEGACY.deserialize("&dSwitching to &f" + name + "\n\n&7Reconnect to continue."));
            }
        });
    }

    private static void saveLater() {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, Profiles::save);
    }

    /** Checks and adds an alt; reports what's wrong (null when it was added). */
    static @Nullable String create(Player player, String name, @Nullable String uuidText, @Nullable String skinFrom) {
        UUID real = realOf(player);
        if (!NAME.matcher(name).matches()) return "Names are 3-16 letters, numbers or _.";
        if (Profiles.nameTaken(name)) return "A profile named " + name + " already exists.";
        // the server's name cache keeps every name it's seen, a deleted alt's too: only someone with
        // player data here counts (a wiped alt has none left)
        OfflinePlayer known = Bukkit.getOfflinePlayerIfCached(name);
        if (known != null && Profiles.ownerOf(known.getUniqueId()) == null && known.hasPlayedBefore()) {
            return name + " is a real player here.";
        }
        if (Bukkit.getPlayerExact(name) != null) return name + " is online.";

        UUID id;
        if (uuidText == null || uuidText.isBlank()) {
            do id = UUID.randomUUID(); while (Profiles.uuidTaken(id) || Bukkit.getOfflinePlayer(id).hasPlayedBefore());
        } else {
            try {
                id = UUID.fromString(uuidText.trim());
            } catch (IllegalArgumentException exception) {
                return "That isn't a UUID (like 123e4567-e89b-12d3-a456-426614174000).";
            }
            if (Profiles.uuidTaken(id)) return "That UUID is already a profile.";
            if (Bukkit.getOfflinePlayer(id).hasPlayedBefore()) return "That UUID belongs to a player who's played here.";
        }

        Profiles.Alt alt = new Profiles.Alt();
        alt.name = name;
        alt.uuid = id.toString();
        Profiles.Owner owner = Profiles.owner(real);
        if (owner == null) owner = Profiles.ownerOrNew(real, Profiles.ownerOf(player.getUniqueId()) == null ? player.getName() : realName(real));
        Profiles.addAlt(real, alt);
        saveLater();

        if (skinFrom != null && !skinFrom.isBlank()) copySkin(player, alt, skinFrom);
        return null;
    }

    /**
     * Gives an alt the skin of a real player (a Mojang lookup, off the main thread); a blank
     * username puts it back on the default skin. It shows from the alt's next login.
     */
    static void copySkin(Player player, Profiles.Alt alt, String username) {
        String from = username.trim();
        if (from.isEmpty()) {
            alt.skinFrom = alt.skinValue = alt.skinSignature = null;
            saveLater();
            send(player, "&d" + alt.name + " &7uses the default skin now." + nextLogin(player, alt));
            return;
        }
        if (!NAME.matcher(from).matches()) {
            send(player, "&f" + from + " &cisn't a username.");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            ProfileProperty textures = lookupSkin(from);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (textures == null) {
                    send(player, "&cCouldn't find a skin for &f" + from + "&c, so &f" + alt.name + " &ckeeps its skin.");
                    return;
                }
                alt.skinFrom = from;
                alt.skinValue = textures.getValue();
                alt.skinSignature = textures.getSignature();
                saveLater();
                send(player, "&7Copied &f" + from + "&7's skin to &d" + alt.name + "&7." + nextLogin(player, alt));
            });
        });
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /**
     * A real player's signed skin, straight from Mojang (Paper's own profile lookup doesn't ask
     * Mojang on an offline mode server). Null when there's no such player or Mojang can't be reached.
     * Blocking: call it off the main thread.
     */
    private static @Nullable ProfileProperty lookupSkin(String username) {
        try {
            JsonObject account = getJson("https://api.minecraftservices.com/minecraft/profile/lookup/name/" + username);
            if (account == null || !account.has("id")) return null;
            JsonObject profile = getJson("https://sessionserver.mojang.com/session/minecraft/profile/"
                    + account.get("id").getAsString() + "?unsigned=false");
            if (profile == null || !profile.has("properties")) return null;
            for (var element : profile.getAsJsonArray("properties")) {
                JsonObject property = element.getAsJsonObject();
                if (!"textures".equals(property.get("name").getAsString())) continue;
                return new ProfileProperty("textures", property.get("value").getAsString(),
                        property.has("signature") ? property.get("signature").getAsString() : null);
            }
        } catch (Exception exception) {
            plugin.getLogger().warning("Skin lookup for " + username + " failed: " + exception.getMessage());
        }
        return null;
    }

    private static @Nullable JsonObject getJson(String url) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(8)).header("User-Agent", "Java/21").GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) return null;
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String nextLogin(Player player, Profiles.Alt alt) {
        return alt.uuid.equals(player.getUniqueId().toString()) ? " &8(you'll see it after you reconnect)" : "";
    }

    // ---------- dialogs ----------

    static void openMain(Player player) {
        UUID real = realOf(player);
        Profiles.Owner owner = Profiles.owner(real);
        boolean onAlt = Profiles.ownerOf(player.getUniqueId()) != null;
        String realName = onAlt ? realName(real) : player.getName();

        List<ActionButton> buttons = new ArrayList<>();
        buttons.add(button((onAlt ? "" : "▶ ") + realName + " (you)",
                onAlt ? "Back to your own account" : "You're playing as this", (response, audience) -> {
                    if (onAlt) switchTo(player, null, flag(response, "leave"), flag(response, "join"));
                    else send(player, "&7You're already playing as yourself.");
                }));
        if (owner != null) {
            for (Profiles.Alt alt : owner.alts) {
                boolean current = alt.uuid.equals(player.getUniqueId().toString());
                String tip = (current ? "You're playing as this\n" : "Play as " + alt.name + "\n") + alt.uuid
                        + (alt.skinFrom != null ? "\nSkin: " + alt.skinFrom : "");
                buttons.add(button((current ? "▶ " : "") + alt.name, tip, (response, audience) -> {
                    if (current) send(player, "&7You're already playing as &d" + alt.name + "&7.");
                    else switchTo(player, alt, flag(response, "leave"), flag(response, "join"));
                }));
            }
        }
        buttons.add(button("+ New profile", "A new name and UUID", (response, audience) -> openCreate(player, "", "", "")));
        Profiles.Alt playing = altOf(player);
        if (playing != null) {
            buttons.add(button("Apply rank", "Show as the group picked below, with the permissions picked below\n(no reconnect)",
                    (response, audience) -> {
                        Profiles.Alt now = altOf(player);
                        if (now == null) return;
                        setRank(player, now, text(response, "group"), "group".equals(text(response, "perms")));
                        openMain(player);
                    }));
        }
        if (owner != null && !owner.alts.isEmpty()) {
            buttons.add(button("Change a skin", "Copy a real player's skin onto a profile", (response, audience) -> openSkin(player)));
            buttons.add(button("Delete a profile", "Remove one from this list", (response, audience) -> openDelete(player)));
        }

        String body = "&7Playing as &f" + player.getName() + (onAlt ? " &8(an alt of &7" + realName + "&8)" : " &8(your own account)")
                + "\n&7Switching reconnects you. Each profile is its own player:\n&7its own items, money and stats."
                + (playing != null ? "\n&7Rank: &f" + groupOf(playing) + " &8(" + (playing.groupOnly ? "only its permissions" : "your staff permissions") + ")" : "");
        List<DialogInput> inputs = new ArrayList<>(List.of(
                DialogInput.bool("leave", LEGACY.deserialize("&fShow a leave message for who you are now")).initial(true).build(),
                DialogInput.bool("join", LEGACY.deserialize("&fShow a join message for who you become")).initial(true).build()));
        if (playing != null) inputs.addAll(rankInputs(real, groupOf(playing), playing.groupOnly));
        player.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(LEGACY.deserialize("&d&lProfiles"))
                        .canCloseWithEscape(true)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(LEGACY.deserialize(body), 300)))
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(buttons).columns(2)
                        .exitAction(ActionButton.builder(Component.text("Close")).width(150).build())
                        .build())));
    }

    private static void openCreate(Player player, String name, String uuid, String skin) {
        List<ActionButton> buttons = List.of(
                button("Create and play as it", "Saves it, then switches to it", (response, audience) ->
                        createFromDialog(player, response, true)),
                button("Create", "Saves it for later", (response, audience) ->
                        createFromDialog(player, response, false)));
        List<DialogInput> inputs = new ArrayList<>(List.of(
                DialogInput.text("name", LEGACY.deserialize("&fName")).initial(name).maxLength(16).width(200).build(),
                DialogInput.text("uuid", LEGACY.deserialize("&fUUID &7(blank: random)")).initial(uuid).maxLength(36).width(300).build(),
                DialogInput.text("skin", LEGACY.deserialize("&fSkin username &7(blank: default skin)")).initial(skin).maxLength(16).width(200).build()));
        inputs.addAll(rankInputs(realOf(player), "default", false));
        inputs.add(DialogInput.bool("leave", LEGACY.deserialize("&fShow a leave message for who you are now")).initial(true).build());
        inputs.add(DialogInput.bool("join", LEGACY.deserialize("&fShow a join message for who you become")).initial(true).build());
        player.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(LEGACY.deserialize("&d&lNew Profile"))
                        .canCloseWithEscape(true)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(LEGACY.deserialize(
                                "&7A UUID left blank gets a random one.\n&7Skin username: a real player whose skin it wears."), 300)))
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(buttons).columns(2)
                        .exitAction(button("Back", "Back to your profiles", (response, audience) -> openMain(player)))
                        .build())));
    }

    private static void createFromDialog(Player player, DialogResponseView response, boolean play) {
        String name = text(response, "name");
        String uuid = text(response, "uuid");
        String skin = text(response, "skin");
        String problem = create(player, name, uuid, skin);
        if (problem != null) {
            send(player, "&c" + problem);
            openCreate(player, name, uuid, skin);
            return;
        }
        Profiles.Alt alt = Profiles.owner(realOf(player)).alt(name);
        send(player, "&7Made &d" + name + " &8(" + alt.uuid + ")&7.");
        setRank(player, alt, text(response, "group"), "group".equals(text(response, "perms")));
        if (play) {
            // a copied skin is still being looked up: switch once it's had a moment
            long delay = skin.isBlank() ? 0 : 40;
            boolean leave = flag(response, "leave"), join = flag(response, "join");
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline()) switchTo(player, alt, leave, join);
            }, delay);
        } else {
            openMain(player);
        }
    }

    private static void openSkin(Player player) {
        Profiles.Owner owner = Profiles.owner(realOf(player));
        if (owner == null || owner.alts.isEmpty()) {
            openMain(player);
            return;
        }
        List<OptionEntry> options = new ArrayList<>();
        boolean any = false;
        for (Profiles.Alt alt : owner.alts) {
            boolean current = alt.uuid.equals(player.getUniqueId().toString());
            options.add(OptionEntry.create(alt.uuid,
                    LEGACY.deserialize(alt.name + (alt.skinFrom != null ? " &7(" + alt.skinFrom + ")" : " &7(default)")), current));
            any |= current;
        }
        if (!any) {
            Profiles.Alt first = owner.alts.getFirst();
            options.set(0, OptionEntry.create(first.uuid,
                    options.getFirst().display(), true));
        }
        List<ActionButton> buttons = List.of(button("Save", "Copy that player's skin", (response, audience) -> {
            String id = text(response, "profile");
            Profiles.Owner now = Profiles.owner(realOf(player));
            Profiles.Alt alt = now == null ? null : now.alt(UUID.fromString(id));
            if (alt == null) send(player, "&cThat profile is gone.");
            else copySkin(player, alt, text(response, "skin"));
        }));
        player.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(LEGACY.deserialize("&d&lChange a Skin"))
                        .canCloseWithEscape(true)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(LEGACY.deserialize(
                                "&7The profile wears this player's skin from its next login.\n&7Leave it blank for the default skin."), 300)))
                        .inputs(List.of(
                                DialogInput.singleOption("profile", LEGACY.deserialize("&fProfile"), options).width(200).build(),
                                DialogInput.text("skin", LEGACY.deserialize("&fSkin username")).maxLength(16).width(200).build()))
                        .build())
                .type(DialogType.multiAction(buttons).columns(1)
                        .exitAction(button("Back", "Back to your profiles", (response, audience) -> openMain(player)))
                        .build())));
    }

    private static void openDelete(Player player) {
        Profiles.Owner owner = Profiles.owner(realOf(player));
        if (owner == null || owner.alts.isEmpty()) {
            openMain(player);
            return;
        }
        List<ActionButton> buttons = new ArrayList<>();
        for (Profiles.Alt alt : List.copyOf(owner.alts)) {
            boolean current = alt.uuid.equals(player.getUniqueId().toString());
            buttons.add(button("✖ " + alt.name, current ? "You're playing as this one" : "Delete " + alt.name + "\n(shows what it wipes first)",
                    (response, audience) -> confirmDelete(player, alt)));
        }
        player.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(LEGACY.deserialize("&c&lDelete a Profile"))
                        .canCloseWithEscape(true)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(LEGACY.deserialize(
                                "&7Pick one: you'll see everything it would wipe\n&7(its variables, items and stats) before anything goes."), 300)))
                        .build())
                .type(DialogType.multiAction(buttons).columns(2)
                        .exitAction(button("Back", "Back to your profiles", (response, audience) -> openMain(player)))
                        .build())));
    }

    /** The group to show as, and whose permissions to have. */
    private static List<DialogInput> rankInputs(UUID real, String group, boolean groupOnly) {
        List<OptionEntry> groups = new ArrayList<>();
        boolean any = false;
        for (String known : groups(real)) {
            boolean current = known.equalsIgnoreCase(group);
            any |= current;
            groups.add(OptionEntry.create(known, Component.text(known), current));
        }
        if (!any) groups.set(groups.size() - 1, OptionEntry.create(groups.getLast().id(), groups.getLast().display(), true));
        return List.of(
                DialogInput.singleOption("group", LEGACY.deserialize("&fShow as group"), groups).width(250).build(),
                DialogInput.singleOption("perms", LEGACY.deserialize("&fPermissions"), List.of(
                        OptionEntry.create("staff", LEGACY.deserialize("&dYour staff permissions"), !groupOnly),
                        OptionEntry.create("group", LEGACY.deserialize("&fOnly that group's"), groupOnly))).width(250).build());
    }

    // ---------- deleting ----------

    /** Finds what deleting an alt would wipe (off the main thread), then asks. */
    static void confirmDelete(Player player, Profiles.Alt alt) {
        if (!canDelete(player, alt)) return;
        send(player, "&7Looking for &f" + alt.name + "&7's data...");
        Wipe.scan(plugin, alt.id(), found -> {
            if (!player.isOnline()) return;
            if (found == null) {
                send(player, "&cCouldn't read Skript's variables, so nothing was deleted. &7(the console says why)");
                return;
            }
            StringBuilder body = new StringBuilder("&7Deleting &f" + alt.name + " &8(" + alt.uuid + ")&7 wipes:\n")
                    .append("&f").append(found.byName().size()).append(" &7variables under its UUID\n")
                    .append("&f").append(found.byValue().size()).append(" &7entries elsewhere that point at it\n")
                    .append("&f").append(found.files().size()).append(" &7player files &8(items, position, stats)");
            List<String> sample = new ArrayList<>(found.byName());
            sample.addAll(found.byValue());
            if (!sample.isEmpty()) body.append("\n");
            for (int i = 0; i < Math.min(8, sample.size()); i++) body.append("\n&8{").append(sample.get(i)).append("}");
            if (sample.size() > 8) body.append("\n&8...and ").append(sample.size() - 8).append(" more");
            body.append("\n\n&cThis can't be undone.");

            List<ActionButton> buttons = List.of(
                    button("&cDelete and wipe", "Takes it off your list and deletes all of the above",
                            (response, audience) -> delete(player, alt, true)),
                    button("Only take it off my list", "Its data stays saved under its UUID",
                            (response, audience) -> delete(player, alt, false)));
            player.showDialog(Dialog.create(builder -> builder.empty()
                    .base(DialogBase.builder(LEGACY.deserialize("&c&lDelete " + alt.name + "?"))
                            .canCloseWithEscape(true)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(List.of(DialogBody.plainMessage(LEGACY.deserialize(body.toString()), 320)))
                            .build())
                    .type(DialogType.multiAction(buttons).columns(1)
                            .exitAction(button("Back", "Keep it", (response, audience) -> openDelete(player)))
                            .build())));
        });
    }

    /**
     * Takes an alt off its owner's list and, with {@code wipe}, deletes everything it left behind
     * (looked up again now, so nothing made since the confirm is missed).
     */
    static void delete(Player player, Profiles.Alt alt, boolean wipe) {
        if (!canDelete(player, alt)) return;
        Profiles.removeAlt(realOf(player), alt);
        saveLater();
        if (!wipe) {
            send(player, "&7Took &f" + alt.name + " &7off your list. Its data stays under &8" + alt.uuid + "&7.");
            return;
        }
        Wipe.scan(plugin, alt.id(), found -> {
            if (found == null) {
                send(player, "&cTook &f" + alt.name + " &coff your list, but couldn't read Skript's variables to wipe it.");
                return;
            }
            Wipe.wipe(plugin, found, () -> send(player, "&7Deleted &f" + alt.name + " &7and wiped &f"
                    + (found.byName().size() + found.byValue().size()) + " &7variables and &f" + found.files().size() + " &7files."));
        });
    }

    private static boolean canDelete(Player player, Profiles.Alt alt) {
        Profiles.Owner owner = Profiles.owner(realOf(player));
        if (owner == null || !owner.alts.contains(alt)) {
            send(player, "&cThat profile is already gone.");
            return false;
        }
        if (alt.uuid.equals(player.getUniqueId().toString())) {
            send(player, "&cSwitch to another profile before deleting this one.");
            return false;
        }
        if (Bukkit.getPlayer(alt.id()) != null) {
            // its files would be saved again as it leaves
            send(player, "&f" + alt.name + " &cis online right now.");
            return false;
        }
        return true;
    }

    private static ActionButton button(String label, String tooltip, DialogActionCallback callback) {
        return ActionButton.builder(LEGACY.deserialize(label))
                .tooltip(LEGACY.deserialize(tooltip))
                .width(150)
                .action(DialogAction.customClick((response, audience) -> {
                    if (Bukkit.isPrimaryThread()) callback.accept(response, audience);
                    else Bukkit.getScheduler().runTask(plugin, () -> callback.accept(response, audience));
                }, ONCE))
                .build();
    }

    private static boolean flag(DialogResponseView response, String key) {
        Boolean value = response.getBoolean(key);
        return value == null || value;
    }

    private static String text(DialogResponseView response, String key) {
        String value = response.getText(key);
        return value == null ? "" : value.trim();
    }

    static void send(CommandSender sender, String message) {
        sender.sendMessage(LEGACY.deserialize("&8[&dProfile&8] " + message));
    }

    // ---------- /disguises ----------

    static void sendList(CommandSender sender) {
        sender.sendMessage(LEGACY.deserialize("&d&lDISGUISES"));
        int shown = 0;
        for (Map.Entry<UUID, Profiles.Owner> entry : Profiles.owners().entrySet()) {
            Profiles.Owner owner = entry.getValue();
            Profiles.Alt alt = owner.activeAlt();
            if (alt == null) continue;
            shown++;
            Player online = Bukkit.getPlayer(alt.id());
            Component line = LEGACY.deserialize(" &8• &d" + alt.name + " &8← &f" + realName(entry.getKey())
                    + (online != null ? " &a(online)" : " &7(offline)"))
                    .hoverEvent(HoverEvent.showText(LEGACY.deserialize("&7Alt UUID &f" + alt.uuid
                            + "\n&7Real UUID &f" + entry.getKey()
                            + "\n&7Shows as &f" + groupOf(alt) + (alt.groupOnly ? " &7(only its permissions)" : " &7(staff permissions)")
                            + "\n&7" + owner.alts.size() + " profile" + (owner.alts.size() == 1 ? "" : "s"))));
            sender.sendMessage(line);
        }
        if (shown == 0) sender.sendMessage(LEGACY.deserialize(" &7Nobody is disguised."));
    }
}
