package ru.temirbola.autodragon;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import java.io.File;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;

public final class AutoDragonRespawn extends JavaPlugin implements Listener {
    private enum Mode { INTERVAL, SCHEDULE }
    private long deadline;
    private long interval;
    private boolean paused;
    private long pausedRemaining;
    private boolean enabled;
    private Mode mode;
    private BukkitTask ticker;
    private final Set<String> worlds = new HashSet<>();
    private final Map<String,Integer> kills = new HashMap<>();
    private File dataFile;
    private NamespacedKey hologramKey;
    private static final String MENU_TITLE = "§5§lУправление драконом";

    @Override public void onEnable() {
        saveDefaultConfig();
        hologramKey = new NamespacedKey(this, "dragon_hologram");
        loadSettings();
        dataFile = new File(getDataFolder(), "data.yml");
        loadData();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("dragon") != null) getCommand("dragon").setExecutor(this);
        if (deadline <= 0 && enabled) deadline = nextDeadline();
        ticker = getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        updateHologram();
        getLogger().info("AutoDragonRespawn enabled.");
    }

    @Override public void onDisable() {
        if (ticker != null) ticker.cancel();
        saveData();
        removeHolograms();
    }

    private void loadSettings() {
        reloadConfig();
        enabled = getConfig().getBoolean("respawn.enabled", true);
        interval = Math.max(60, getConfig().getLong("respawn.interval-seconds", 3600));
        try { mode = Mode.valueOf(getConfig().getString("respawn.mode", "INTERVAL").toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ex) { mode = Mode.INTERVAL; }
        worlds.clear();
        worlds.addAll(getConfig().getStringList("respawn.worlds"));
        if (worlds.isEmpty()) worlds.add("world_the_end");
    }

    private void loadData() {
        if (!dataFile.exists()) { deadline = 0; return; }
        var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(dataFile);
        deadline = yaml.getLong("deadline", 0);
        paused = yaml.getBoolean("paused", false);
        pausedRemaining = yaml.getLong("paused-remaining", 0);
        for (String key : yaml.getConfigurationSection("kills") == null ? Collections.<String>emptySet() : yaml.getConfigurationSection("kills").getKeys(false))
            kills.put(key, yaml.getInt("kills." + key));
    }

    private void saveData() {
        if (dataFile == null) return;
        var yaml = new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("deadline", deadline);
        yaml.set("paused", paused);
        yaml.set("paused-remaining", pausedRemaining);
        kills.forEach((k,v) -> yaml.set("kills." + k, v));
        try { yaml.save(dataFile); } catch (Exception ex) { getLogger().warning("Could not save data.yml: " + ex.getMessage()); }
    }

    private long nextDeadline() {
        if (mode == Mode.INTERVAL) return System.currentTimeMillis() + interval * 1000L;
        List<String> times = getConfig().getStringList("respawn.schedule");
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime best = null;
        for (String value : times) {
            try {
                LocalTime t = LocalTime.parse(value);
                LocalDateTime candidate = LocalDate.now().atTime(t);
                if (!candidate.isAfter(now)) candidate = candidate.plusDays(1);
                if (best == null || candidate.isBefore(best)) best = candidate;
            } catch (DateTimeParseException ex) { getLogger().warning("Invalid schedule time: " + value); }
        }
        if (best == null) best = now.plusSeconds(interval);
        return best.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private long remaining() {
        return paused ? Math.max(0, pausedRemaining) : Math.max(0, (deadline - System.currentTimeMillis() + 999) / 1000);
    }

    private String time(long seconds) {
        long h=seconds/3600, m=(seconds%3600)/60, s=seconds%60;
        return h>0 ? String.format("%02d:%02d:%02d",h,m,s) : String.format("%02d:%02d",m,s);
    }

    private void tick() {
        if (!enabled) return;
        long left = remaining();
        if (!paused && left <= 0) {
            spawnDragons();
            deadline = nextDeadline();
            saveData();
            announce("respawned", Map.of("%time%", time(remaining())));
        } else {
            for (String threshold : getConfig().getStringList("notifications.thresholds")) {
                try {
                    long seconds = Long.parseLong(threshold);
                    if (left == seconds) announce("countdown", Map.of("%time%", time(left)));
                } catch (NumberFormatException ignored) {}
            }
        }
        updateHologram();
    }

    private void announce(String key, Map<String,String> replacements) {
        String message = getConfig().getString("messages." + key, "");
        for (var entry : replacements.entrySet()) message = message.replace(entry.getKey(), entry.getValue());
        if (!message.isBlank()) Bukkit.broadcastMessage(color(message));
        if (key.equals("respawned")) {
            for (World w : Bukkit.getWorlds()) if (worlds.contains(w.getName()))
                w.playSound(w.getSpawnLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1f, 1f);
        }
    }

    private String color(String s) { return ChatColor.translateAlternateColorCodes('&', s); }

    private void spawnDragons() {
        int spawned = 0;
        for (World world : Bukkit.getWorlds()) {
            if (!worlds.contains(world.getName())) continue;
            boolean alive = world.getEntitiesByClass(EnderDragon.class).stream().anyMatch(Entity::isValid);
            if (!alive) {
                world.spawnEntity(world.getSpawnLocation(), EntityType.ENDER_DRAGON);
                spawned++;
            }
        }
        if (spawned == 0) getLogger().info("Dragon already exists in all configured worlds.");
    }

    @EventHandler public void onDragonDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof EnderDragon dragon)) return;
        if (!worlds.contains(dragon.getWorld().getName())) return;
        Player killer = dragon.getKiller();
        if (killer != null) {
            kills.merge(killer.getName(), 1, Integer::sum);
            saveData();
        }
        if (enabled) {
            deadline = nextDeadline();
            paused = false;
            saveData();
            announce("killed", Map.of("%time%", time(remaining())));
        }
    }

    private Location hologramLocation() {
        String worldName = getConfig().getString("hologram.world", worlds.iterator().next());
        World world = Bukkit.getWorld(worldName);
        if (world == null) return null;
        return new Location(world, getConfig().getDouble("hologram.x"), getConfig().getDouble("hologram.y"), getConfig().getDouble("hologram.z"));
    }

    private void updateHologram() {
        if (!getConfig().getBoolean("hologram.enabled", true)) { removeHolograms(); return; }
        Location loc = hologramLocation();
        if (loc == null || !loc.getChunk().isLoaded()) return;
        TextDisplay display = null;
        for (Entity entity : loc.getWorld().getEntities()) {
            if (entity instanceof TextDisplay td && td.getPersistentDataContainer().has(hologramKey, PersistentDataType.BYTE)) { display = td; break; }
        }
        if (display == null) {
            display = loc.getWorld().spawn(loc, TextDisplay.class, td -> {
                td.getPersistentDataContainer().set(hologramKey, PersistentDataType.BYTE, (byte)1);
                td.setBillboard(Display.Billboard.CENTER);
                td.setSeeThrough(true);
                td.setShadowed(true);
                td.setAlignment(TextDisplay.TextAlignment.CENTER);
                td.setPersistent(true);
            });
        }
        String text = getConfig().getString("hologram.text", "&5&lЭНДЕР-ДРАКОН\n&fВозрождение через: &e%time%");
        display.text(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand().deserialize(text.replace("%time%", time(remaining()))));
        display.teleport(loc);
    }

    private void removeHolograms() {
        if (hologramKey == null) return;
        for (World world : Bukkit.getWorlds())
            for (Entity entity : world.getEntities())
                if (entity instanceof TextDisplay && entity.getPersistentDataContainer().has(hologramKey, PersistentDataType.BYTE)) entity.remove();
    }

    private ItemStack item(Material material, String name, String lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName(color(name));
        meta.setLore(Arrays.stream(lore.split("\\n")).map(this::color).toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private void openMenu(Player player) {
        Inventory inv = Bukkit.createInventory(null, 27, MENU_TITLE);
        inv.setItem(10, item(Material.CLOCK, "&eТаймер", "&7Осталось: &f" + time(remaining())));
        inv.setItem(12, item(paused ? Material.LIME_DYE : Material.RED_DYE, paused ? "&aПродолжить" : "&cПауза", "&7Нажми, чтобы переключить"));
        inv.setItem(14, item(Material.DRAGON_EGG, "&dПризвать дракона", "&7Создать дракона в настроенных мирах"));
        inv.setItem(16, item(Material.COMPARATOR, "&bСбросить таймер", "&7Запустить отсчёт заново"));
        inv.setItem(22, item(Material.BARRIER, "&cЗакрыть", "&7Закрыть меню"));
        player.openInventory(inv);
    }

    @EventHandler public void onMenuClick(InventoryClickEvent event) {
        if (!MENU_TITLE.equals(event.getView().getTitle())) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getCurrentItem() == null) return;
        switch (event.getRawSlot()) {
            case 12 -> { if (paused) { deadline = System.currentTimeMillis() + pausedRemaining; paused = false; } else { pausedRemaining = Math.max(0, deadline-System.currentTimeMillis()); paused = true; } saveData(); openMenu(player); }
            case 14 -> { spawnDragons(); player.sendMessage(color("&aПопытка призвать дракона выполнена.")); player.closeInventory(); }
            case 16 -> { deadline = nextDeadline(); paused = false; saveData(); openMenu(player); }
            case 22 -> player.closeInventory();
            default -> {}
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("time")) {
            sender.sendMessage(color("&5До возрождения дракона: &e" + time(remaining())));
            return true;
        }
        if (args[0].equalsIgnoreCase("top")) {
            sender.sendMessage(color("&dТоп убийц дракона:"));
            kills.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(10)
                .forEach(e -> sender.sendMessage(color("&7- &f" + e.getKey() + ": &e" + e.getValue())));
            return true;
        }
        if (!sender.hasPermission("autodragon.admin")) { sender.sendMessage(color("&cНет прав.")); return true; }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "menu" -> { if (sender instanceof Player p) openMenu(p); else sender.sendMessage("Only players."); }
            case "respawn" -> { spawnDragons(); deadline = nextDeadline(); paused=false; saveData(); sender.sendMessage(color("&aВыполнена попытка респауна.")); }
            case "reset" -> { deadline=nextDeadline(); paused=false; saveData(); sender.sendMessage(color("&aТаймер сброшен.")); }
            case "pause" -> { if (!paused) { pausedRemaining=Math.max(0,deadline-System.currentTimeMillis()); paused=true; saveData(); } sender.sendMessage(color("&eТаймер остановлен.")); }
            case "resume" -> { if (paused) { deadline=System.currentTimeMillis()+pausedRemaining; paused=false; saveData(); } sender.sendMessage(color("&aТаймер продолжен.")); }
            case "settime" -> {
                if (args.length < 2) { sender.sendMessage("/dragon settime <seconds>"); break; }
                try { interval=Math.max(60,Long.parseLong(args[1])); getConfig().set("respawn.interval-seconds",interval); saveConfig(); deadline=nextDeadline(); paused=false; saveData(); sender.sendMessage(color("&aИнтервал установлен.")); }
                catch (NumberFormatException ex) { sender.sendMessage(color("&cВведите число секунд.")); }
            }
            case "reload" -> { loadSettings(); if (deadline <= 0 && enabled) deadline=nextDeadline(); updateHologram(); sender.sendMessage(color("&aКонфигурация перезагружена.")); }
            case "kill" -> { for (World w:Bukkit.getWorlds()) if (worlds.contains(w.getName())) for (EnderDragon d:w.getEntitiesByClass(EnderDragon.class)) d.remove(); sender.sendMessage(color("&aДраконы удалены.")); }
            default -> sender.sendMessage(color("&d/dragon &f[time|menu|top|respawn|reset|pause|resume|settime|reload|kill]"));
        }
        return true;
    }
}