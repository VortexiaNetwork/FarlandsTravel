package dev.farlandstravel;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Constructor;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class FarlandsTravel extends JavaPlugin implements Listener {

    private static final String BYPASS = "farlandstravel.bypass";
    // Hidden codes understood by Xaero's Minimap, sent as a normal chat message.
    private static final String XAERO_OFF = hidden("nominimap");
    private static final String XAERO_RESET = hidden("resetxaero");

    private static final class Stage {
        int at;
        String title = "";
        String subtitle = "";
        String chat = "";
    }

    private static final class BookDef {
        String id = "";
        int at;
        String title = "";
        String author = "";
        List<String> pages = new ArrayList<>();
    }

    // portal
    private boolean portalEnabled;
    private double portalLimit;
    private final Set<String> portalWorlds = new HashSet<>();

    // zone
    private boolean coordsEnabled;
    private double scrambleFrom;
    private int updateTicks;
    private boolean obfuscated;
    private final Set<String> coordWorlds = new HashSet<>();

    // protection
    private boolean hideDebug;
    private boolean disableXaero;
    private boolean playSound;
    private final Set<String> blockedCommands = new HashSet<>();
    private String blockedMessage = "";

    // travel lock
    private boolean lockEnabled;
    private double lockFrom;
    private String lockMessage = "";
    private final Set<String> lockCommands = new HashSet<>();
    private boolean restoreEnabled;
    private boolean blockTeleportOut;
    private boolean portalBlockEnabled;
    private double portalBlockFrom;
    private String portalBlockMessage = "";
    private boolean messagesOnce;
    private final Set<String> allowedCommands = new HashSet<>();
    private final Map<UUID, Long> allowTeleportUntil = new HashMap<>();

    private final List<Stage> stages = new ArrayList<>();
    private final List<BookDef> books = new ArrayList<>();
    private final Set<Material> junk = EnumSet.noneOf(Material.class);

    // per player state
    private final Set<UUID> inZone = new HashSet<>();
    private final Map<UUID, Integer> stageIndex = new HashMap<>();
    private final Map<UUID, Long> lastDebugSent = new HashMap<>();

    private boolean debugFailed = false;
    private BukkitTask task;

    private static String hidden(String word) {
        StringBuilder b = new StringBuilder();
        for (char c : word.toCharArray()) {
            b.append('\u00a7').append(c);
        }
        return b.toString();
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();
        getServer().getPluginManager().registerEvents(this, this);
        task = Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, updateTicks);
        if (portalBlockEnabled && portalEnabled && portalLimit >= portalBlockFrom) {
            getLogger().warning("portal.max-distance should be lower than farlands-portals.from, "
                    + "otherwise portals can drop players inside the Farlands.");
        }
    }

    @Override
    public void onDisable() {
        if (task != null) {
            task.cancel();
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (inZone.contains(player.getUniqueId())) {
                leave(player);
            }
        }
    }

    private void loadSettings() {
        reloadConfig();
        portalEnabled = getConfig().getBoolean("portal.enabled", true);
        portalLimit = getConfig().getDouble("portal.max-distance", 20950);
        portalWorlds.clear();
        portalWorlds.addAll(getConfig().getStringList("portal.worlds"));

        coordsEnabled = getConfig().getBoolean("coordinates.enabled", true);
        scrambleFrom = getConfig().getDouble("coordinates.scramble-from", 25500);
        updateTicks = Math.max(1, getConfig().getInt("coordinates.update-ticks", 2));
        obfuscated = getConfig().getBoolean("coordinates.obfuscated", true);
        coordWorlds.clear();
        coordWorlds.addAll(getConfig().getStringList("coordinates.worlds"));

        hideDebug = getConfig().getBoolean("protection.hide-debug-info", true);
        disableXaero = getConfig().getBoolean("protection.disable-xaero-minimap", true);
        playSound = getConfig().getBoolean("protection.sound", true);
        blockedCommands.clear();
        for (String c : getConfig().getStringList("protection.blocked-commands")) {
            blockedCommands.add(normalize(c));
        }
        blockedMessage = getConfig().getString("protection.blocked-command-message", "");

        lockEnabled = getConfig().getBoolean("travel-lock.enabled", true);
        lockFrom = getConfig().getDouble("travel-lock.from", 25000);
        lockMessage = getConfig().getString("travel-lock.message", "");
        lockCommands.clear();
        for (String c : getConfig().getStringList("travel-lock.blocked-commands")) {
            lockCommands.add(normalize(c));
        }
        restoreEnabled = getConfig().getBoolean("restore-position.enabled", false);
        portalBlockEnabled = getConfig().getBoolean("farlands-portals.enabled", true);
        portalBlockFrom = getConfig().getDouble("farlands-portals.from", 21000);
        portalBlockMessage = getConfig().getString("farlands-portals.message", "");
        messagesOnce = getConfig().getBoolean("messages-once", true);
        blockTeleportOut = getConfig().getBoolean("travel-lock.block-teleport-out", true);
        allowedCommands.clear();
        for (String c : getConfig().getStringList("travel-lock.allowed-commands")) {
            allowedCommands.add(normalize(c));
        }

        stages.clear();
        for (Map<?, ?> m : getConfig().getMapList("messages")) {
            Stage s = new Stage();
            s.at = number(m.get("at"));
            s.title = text(m.get("title"));
            s.subtitle = text(m.get("subtitle"));
            s.chat = text(m.get("chat"));
            stages.add(s);
        }
        stages.sort(Comparator.comparingInt(s -> s.at));

        books.clear();
        for (Map<?, ?> m : getConfig().getMapList("books")) {
            BookDef b = new BookDef();
            b.id = text(m.get("id"));
            b.at = number(m.get("at"));
            b.title = text(m.get("title"));
            b.author = text(m.get("author"));
            Object pages = m.get("pages");
            if (pages instanceof List<?>) {
                for (Object page : (List<?>) pages) {
                    b.pages.add(text(page));
                }
            }
            if (!b.id.isEmpty()) {
                books.add(b);
            }
        }

        junk.clear();
        for (String name : getConfig().getStringList("books-junk-items")) {
            Material material = Material.matchMaterial(name);
            if (material != null) {
                junk.add(material);
            }
        }
    }

    // Lower-cases a command, removes the slash and any plugin prefix (essentials:home -> home).
    private static String normalize(String raw) {
        String s = raw.trim();
        if (s.startsWith("/")) s = s.substring(1);
        String[] parts = s.toLowerCase().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return "";
        int colon = parts[0].lastIndexOf(':');
        if (colon >= 0) parts[0] = parts[0].substring(colon + 1);
        return String.join(" ", parts);
    }

    private static boolean matches(String command, Set<String> list) {
        for (String entry : list) {
            if (entry.isEmpty()) continue;
            if (command.equals(entry) || command.startsWith(entry + " ")) return true;
        }
        return false;
    }

    private static String text(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int number(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    // ---------------------------------------------------------------- portals

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        Player portalPlayer = event.getPlayer();
        if (portalBlockEnabled && !portalPlayer.hasPermission(BYPASS) && inPortalArea(event.getFrom())) {
            event.setCancelled(true);
            if (!portalBlockMessage.isEmpty()) {
                portalPlayer.sendMessage(Component.text(portalBlockMessage, NamedTextColor.DARK_RED)
                        .decorate(TextDecoration.ITALIC));
            }
            return;
        }
        if (!portalEnabled) return;
        Location to = event.getTo();
        World world = to.getWorld();
        if (world == null) return;
        if (world.getEnvironment() != World.Environment.NORMAL) return;
        if (!portalWorlds.contains(world.getName())) return;

        double x = clamp(to.getX());
        double z = clamp(to.getZ());
        if (x == to.getX() && z == to.getZ()) return;

        Location fixed = to.clone();
        fixed.setX(x);
        fixed.setZ(z);
        event.setTo(fixed);
    }

    private double clamp(double value) {
        return Math.max(-portalLimit, Math.min(portalLimit, value));
    }

    // ------------------------------------------------------------ the zone

    private void tick() {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            Location loc = player.getLocation();
            World world = loc.getWorld();
            boolean watched = world != null
                    && coordWorlds.contains(world.getName())
                    && !player.hasPermission(BYPASS);
            double distance = Math.max(Math.abs(loc.getX()), Math.abs(loc.getZ()));

            if (watched) {
                checkBooks(player, distance);
            }

            boolean was = inZone.contains(id);
            // 50 blocks of slack on the way out so walking along the edge does not flicker.
            boolean inside = coordsEnabled && watched
                    && (distance >= scrambleFrom || (was && distance >= scrambleFrom - 50));
            if (inside && !was) {
                enter(player);
            } else if (!inside && was) {
                leave(player);
            }
            if (!inside) continue;

            String line;
            if (obfuscated) {
                line = "XYZ: " + loc.getBlockX() + " / " + loc.getBlockY() + " / " + loc.getBlockZ();
            } else {
                line = "XYZ: " + rnd.nextInt(-60000, 60001) + " / " + rnd.nextInt(-64, 321)
                        + " / " + rnd.nextInt(-60000, 60001);
            }
            player.sendActionBar(Component.text(line, NamedTextColor.WHITE)
                    .decoration(TextDecoration.OBFUSCATED, obfuscated));

            int offset = (int) (distance - scrambleFrom);
            int reached = -1;
            for (int i = 0; i < stages.size(); i++) {
                if (stages.get(i).at <= offset) reached = i;
            }
            int current = stageIndex.getOrDefault(id, -1);
            if (reached > current) {
                stageIndex.put(id, reached);
                Stage toShow = null;
                for (int i = current + 1; i <= reached; i++) {
                    NamespacedKey key = messageKey(stages.get(i).at);
                    boolean seen = messagesOnce
                            && player.getPersistentDataContainer().has(key, PersistentDataType.BYTE);
                    if (!seen) {
                        player.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
                        toShow = stages.get(i);
                    }
                }
                if (toShow != null) {
                    show(player, toShow);
                }
            }

            if (hideDebug && now - lastDebugSent.getOrDefault(id, 0L) > 1000L) {
                setReducedDebug(player, true);
                lastDebugSent.put(id, now);
            }
        }
    }

    private void enter(Player player) {
        UUID id = player.getUniqueId();
        inZone.add(id);
        stageIndex.put(id, -1);
        if (hideDebug) {
            setReducedDebug(player, true);
            lastDebugSent.put(id, System.currentTimeMillis());
        }
        if (disableXaero) {
            player.sendMessage(Component.text(XAERO_OFF));
        }
    }

    private void leave(Player player) {
        UUID id = player.getUniqueId();
        inZone.remove(id);
        stageIndex.remove(id);
        lastDebugSent.remove(id);
        if (hideDebug) {
            setReducedDebug(player, false);
        }
        if (disableXaero) {
            player.sendMessage(Component.text(XAERO_RESET));
        }
    }

    private void show(Player player, Stage stage) {
        Title title = Title.title(
                Component.text(stage.title, NamedTextColor.DARK_RED),
                Component.text(stage.subtitle, NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(800), Duration.ofSeconds(6), Duration.ofMillis(1500)));
        player.showTitle(title);
        player.sendMessage(Component.text(stage.chat, NamedTextColor.DARK_RED)
                .decorate(TextDecoration.ITALIC));
        if (playSound) {
            player.playSound(player.getLocation(), Sound.AMBIENT_CAVE, 1.0f, 0.6f);
        }
    }

    // ---------------------------------------------------------------- books

    private NamespacedKey messageKey(int at) {
        return new NamespacedKey(this, "seen_msg_" + at);
    }

    private NamespacedKey bookKey(String id) {
        return new NamespacedKey(this, "given_" + id.toLowerCase());
    }

    private void checkBooks(Player player, double distance) {
        for (BookDef def : books) {
            if (distance < def.at) continue;
            NamespacedKey key = bookKey(def.id);
            if (player.getPersistentDataContainer().has(key, PersistentDataType.BYTE)) continue;
            player.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            giveBook(player, def);
        }
    }

    private void giveBook(Player player, BookDef def) {
        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) book.getItemMeta();
        meta.title(Component.text(def.title));
        meta.author(Component.text(def.author));
        for (String page : def.pages) {
            meta.addPages(Component.text(page));
        }
        book.setItemMeta(meta);

        PlayerInventory inventory = player.getInventory();
        if (inventory.addItem(book).isEmpty()) {
            return;
        }
        ItemStack[] contents = inventory.getStorageContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item != null && junk.contains(item.getType())) {
                inventory.setItem(i, book);
                return;
            }
        }
        player.getWorld().dropItem(player.getLocation(), book);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("farlandstravel.admin")) {
            sender.sendMessage("You don't have permission.");
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            loadSettings();
            sender.sendMessage("FarlandsTravel config reloaded.");
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("reset")) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage("That player is not online.");
                return true;
            }
            for (BookDef def : books) {
                target.getPersistentDataContainer().remove(bookKey(def.id));
            }
            for (Stage st : stages) {
                target.getPersistentDataContainer().remove(messageKey(st.at));
            }
            sender.sendMessage("Books and messages reset for " + target.getName() + ".");
            return true;
        }
        sender.sendMessage("Usage: /farlandstravel <reload | reset <player>>");
        return true;
    }

    // ---------------------------------------------------------- misc events

    private NamespacedKey positionKey() {
        return new NamespacedKey(this, "last_position");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        inZone.remove(id);
        stageIndex.remove(id);
        lastDebugSent.remove(id);
        allowTeleportUntil.remove(id);

        if (!restoreEnabled) return;
        Location loc = player.getLocation();
        World world = loc.getWorld();
        boolean far = world != null
                && coordWorlds.contains(world.getName())
                && !player.hasPermission(BYPASS)
                && Math.max(Math.abs(loc.getX()), Math.abs(loc.getZ())) >= lockFrom;
        if (far) {
            String saved = world.getName() + ";" + loc.getX() + ";" + loc.getY() + ";" + loc.getZ()
                    + ";" + loc.getYaw() + ";" + loc.getPitch();
            player.getPersistentDataContainer().set(positionKey(), PersistentDataType.STRING, saved);
        } else {
            player.getPersistentDataContainer().remove(positionKey());
        }
    }

    // Puts a player back exactly where they left, even if another plugin sends them to spawn.
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!restoreEnabled) return;
        Player player = event.getPlayer();
        String saved = player.getPersistentDataContainer().get(positionKey(), PersistentDataType.STRING);
        if (saved == null) return;
        player.getPersistentDataContainer().remove(positionKey());

        String[] p = saved.split(";");
        if (p.length != 6) return;
        World world = Bukkit.getWorld(p[0]);
        if (world == null) return;
        final Location target;
        try {
            target = new Location(world, Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                    Double.parseDouble(p[3]), Float.parseFloat(p[4]), Float.parseFloat(p[5]));
        } catch (NumberFormatException e) {
            return;
        }
        for (long delay : new long[] {10L, 60L}) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (!player.isOnline()) return;
                if (player.getWorld().equals(world) && player.getLocation().distanceSquared(target) < 1.0) return;
                player.teleportAsync(target);
            }, delay);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (player.hasPermission(BYPASS)) return;
        String command = normalize(event.getMessage());
        if (command.isEmpty()) return;

        // Allowed commands (like /lobby) may teleport the player for the next few seconds.
        if (matches(command, allowedCommands)) {
            allowTeleportUntil.put(player.getUniqueId(), System.currentTimeMillis() + 4000L);
            return;
        }

        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null || !coordWorlds.contains(world.getName())) return;
        double distance = Math.max(Math.abs(loc.getX()), Math.abs(loc.getZ()));

        String message;
        if (lockEnabled && distance >= lockFrom && matches(command, lockCommands)) {
            message = lockMessage;
        } else if (inZone.contains(player.getUniqueId()) && matches(command, blockedCommands)) {
            message = blockedMessage;
        } else {
            return;
        }
        event.setCancelled(true);
        if (!message.isEmpty()) {
            player.sendMessage(Component.text(message, NamedTextColor.DARK_RED)
                    .decorate(TextDecoration.ITALIC));
        }
    }

    // True for any place in the overworld at or beyond the Farlands start.
    private boolean inPortalArea(Location loc) {
        World world = loc.getWorld();
        if (world == null || !coordWorlds.contains(world.getName())) return false;
        return Math.max(Math.abs(loc.getX()), Math.abs(loc.getZ())) >= portalBlockFrom;
    }

    // Items, mobs and minecarts cannot use portals in the Farlands either.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityPortal(EntityPortalEvent event) {
        if (!portalBlockEnabled) return;
        if (inPortalArea(event.getFrom())) {
            event.setCancelled(true);
        }
    }

    // Portals cannot be built or lit in the Farlands.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortalCreate(PortalCreateEvent event) {
        if (!portalBlockEnabled) return;
        for (BlockState state : event.getBlocks()) {
            if (inPortalArea(state.getLocation())) {
                event.setCancelled(true);
                Entity entity = event.getEntity();
                if (entity instanceof Player player && !portalBlockMessage.isEmpty()) {
                    player.sendMessage(Component.text(portalBlockMessage, NamedTextColor.DARK_RED)
                            .decorate(TextDecoration.ITALIC));
                }
                return;
            }
        }
    }

    private boolean insideLock(Location loc) {
        World world = loc.getWorld();
        if (world == null || !coordWorlds.contains(world.getName())) return false;
        return Math.max(Math.abs(loc.getX()), Math.abs(loc.getZ())) >= lockFrom;
    }

    // Nobody can be teleported out of the lock area, even by accepting someone else's /tpahere.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!lockEnabled || !blockTeleportOut) return;
        Player player = event.getPlayer();
        if (player.hasPermission(BYPASS)) return;

        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause != PlayerTeleportEvent.TeleportCause.COMMAND
                && cause != PlayerTeleportEvent.TeleportCause.PLUGIN
                && cause != PlayerTeleportEvent.TeleportCause.UNKNOWN) {
            return;
        }
        Location to = event.getTo();
        if (to == null) return;
        if (!insideLock(event.getFrom())) return;
        if (insideLock(to)) return;

        long until = allowTeleportUntil.getOrDefault(player.getUniqueId(), 0L);
        if (System.currentTimeMillis() < until) return;

        event.setCancelled(true);
        if (!lockMessage.isEmpty()) {
            player.sendMessage(Component.text(lockMessage, NamedTextColor.DARK_RED)
                    .decorate(TextDecoration.ITALIC));
        }
    }

    // ------------------------------------------------- reduced debug info

    // Sends the "reduced debug info" entity event (22 = on, 23 = off) to one player.
    private void setReducedDebug(Player player, boolean on) {
        if (debugFailed) return;
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object connection = handle.getClass().getField("connection").get(handle);
            Class<?> entityClass = Class.forName("net.minecraft.world.entity.Entity");
            Class<?> packetBase = Class.forName("net.minecraft.network.protocol.Packet");
            Class<?> eventPacket = Class.forName("net.minecraft.network.protocol.game.ClientboundEntityEventPacket");
            Constructor<?> ctor = eventPacket.getConstructor(entityClass, byte.class);
            Object packet = ctor.newInstance(handle, (byte) (on ? 22 : 23));
            connection.getClass().getMethod("send", packetBase).invoke(connection, packet);
        } catch (Throwable t) {
            debugFailed = true;
            getLogger().warning("Could not toggle reduced debug info (F3 coordinates will stay visible): " + t);
        }
    }
}
