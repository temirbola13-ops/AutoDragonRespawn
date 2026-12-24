package ru.temirbola.autodragon;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Display;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class AutoDragonRespawn extends JavaPlugin implements Listener, TabCompleter {
    private enum Mode { INTERVAL, SCHEDULE }
    private enum MenuType { MAIN, WORLDS, WORLD, SETTINGS, STATS }

    private static final String PREFIX = "&5&lDRAGON &8» ";
    private static final int MENU_SIZE = 54;

    private final Map<String, WorldState> states = new LinkedHashMap<>();
    private final Map<String, Integer> kills = new HashMap<>();
    private final Set<String> notifiedVaultMissing = new HashSet<>();

    private Mode mode = Mode.INTERVAL;
    private boolean enabled;
    private long intervalSeconds;
    private List<String> worldNames = new ArrayList<>();
    private File dataFile;
    private BukkitTask ticker;
    private NamespacedKey hologramKey;
    private NamespacedKey hologramWorldKey;

    private static final class WorldState {
        long deadline;
        boolean paused;
        long pausedRemaining;
    }

    private static final class MenuHolder implements InventoryHolder {
        private final MenuType type;
        private final String worldName;
        private Inventory inventory;

        private MenuHolder(MenuType type, String worldName) {
            this.type = type;
            this.worldName = worldName;
        }

        @Override public Inventory getInventory() {
            return inventory;
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        addConfigDefaults();
        loadSettings();

        hologramKey = new NamespacedKey(this, "dragon_hologram");
        hologramWorldKey = new NamespacedKey(this, "dragon_hologram_world");
        dataFile = new File(getDataFolder(), "data.yml");
        loadData();

        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("dragon") != null) {
            getCommand("dragon").setExecutor(this::onCommand);
            getCommand("dragon").setTabCompleter(this);
        }

        initializeWorlds();
        ticker = getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        updateHolograms();
        getLogger().info("AutoDragonRespawn v2.0.0 enabled for " + worldNames.size() + " End world(s).");
    }

    @Override
    public void onDisable() {
        if (ticker != null) ticker.cancel();
        saveData();
        removeHolograms();
    }

    private void addConfigDefaults() {
        var defaults = getConfig();
        defaults.addDefault("respawn.enabled", true);
        defaults.addDefault("respawn.mode", "INTERVAL");
        defaults.addDefault("respawn.interval-seconds", 3600);
        defaults.addDefault("respawn.worlds", Collections.singletonList("world_the_end"));
        defaults.addDefault("respawn.schedule", Arrays.asList("12:00", "18:00"));
        defaults.addDefault("dragon.max-health", 200.0);
        defaults.addDefault("dragon.attack-damage", 20.0);
        defaults.addDefault("dragon.custom-name", "&5&lЭндер-дракон");
        defaults.addDefault("hologram.enabled", true);
        defaults.addDefault("hologram.world", "world_the_end");
        defaults.addDefault("hologram.x", 0.5);
        defaults.addDefault("hologram.y", 80.0);
        defaults.addDefault("hologram.z", 0.5);
        defaults.addDefault("hologram.offset-x", 0.0);
        defaults.addDefault("hologram.offset-y", 5.0);
        defaults.addDefault("hologram.offset-z", 0.0);
        defaults.addDefault("hologram.text", "&5&lЭНДЕР-ДРАКОН\n&fМир: &d%world%\n&fВозрождение: &e%time%");
        defaults.addDefault("notifications.thresholds", Arrays.asList("3600", "1800", "600", "300", "60", "30", "10"));
        defaults.addDefault("messages.killed", PREFIX + "&dДракон в мире &f%world% &dпобеждён! Возрождение через &e%time%");
        defaults.addDefault("messages.countdown", PREFIX + "&dДракон в мире &f%world% &dпоявится через &e%time%");
        defaults.addDefault("messages.respawned", PREFIX + "&dЭндер-дракон возродился в мире &f%world%&d!");
        defaults.addDefault("rewards.per-kill", 100.0);
        defaults.options().copyDefaults(true);
        saveConfig();
    }

    private void loadSettings() {
        reloadConfig();
        enabled = getConfig().getBoolean("respawn.enabled", true);
        intervalSeconds = Math.max(60L, getConfig().getLong("respawn.interval-seconds", 3600L));

        try {
            mode = Mode.valueOf(getConfig().getString("respawn.mode", "INTERVAL").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            mode = Mode.INTERVAL;
            getLogger().warning("Unknown respawn.mode; using INTERVAL.");
        }

        worldNames = getConfig().getStringList("respawn.worlds").stream()
                .filter(name -> name != null && !name.isBlank())
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
        if (worldNames.isEmpty()) worldNames.add("world_the_end");
    }

    private void initializeWorlds() {
        for (String name : worldNames) {
            World world = Bukkit.getWorld(name);
            WorldState state = states.computeIfAbsent(name, ignored -> new WorldState());
            if (world == null) continue;
            if (hasAliveDragon(world)) {
                state.deadline = 0L;
                state.paused = false;
                state.pausedRemaining = 0L;
            } else if (state.deadline <= 0L && !state.paused) {
                state.deadline = nextDeadline();
            }
        }
        states.keySet().retainAll(worldNames);
        saveData();
    }

    private void loadData() {
        if (!dataFile.exists()) return;
        var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(dataFile);

        if (yaml.getConfigurationSection("worlds") != null) {
            for (String world : yaml.getConfigurationSection("worlds").getKeys(false)) {
                WorldState state = new WorldState();
                state.deadline = yaml.getLong("worlds." + world + ".deadline", 0L);
                state.paused = yaml.getBoolean("worlds." + world + ".paused", false);
                state.pausedRemaining = yaml.getLong("worlds." + world + ".paused-remaining", 0L);
                states.put(world, state);
            }
        }

        if (yaml.getConfigurationSection("kills") != null) {
            for (String player : yaml.getConfigurationSection("kills").getKeys(false)) {
                kills.put(player, yaml.getInt("kills." + player, 0));
            }
        }

        // Import a v1 timer so an upgrade does not discard the old countdown.
        if (states.isEmpty() && yaml.contains("deadline")) {
            WorldState state = new WorldState();
            state.deadline = yaml.getLong("deadline", 0L);
            state.paused = yaml.getBoolean("paused", false);
            state.pausedRemaining = yaml.getLong("paused-remaining", 0L);
            if (!worldNames.isEmpty()) states.put(worldNames.get(0), state);
        }
    }

    private void saveData() {
        if (dataFile == null) return;
        var yaml = new org.bukkit.configuration.file.YamlConfiguration();
        for (Map.Entry<String, WorldState> entry : states.entrySet()) {
            String path = "worlds." + entry.getKey();
            WorldState state = entry.getValue();
            yaml.set(path + ".deadline", state.deadline);
            yaml.set(path + ".paused", state.paused);
            yaml.set(path + ".paused-remaining", state.pausedRemaining);
        }
        kills.forEach((name, count) -> yaml.set("kills." + name, count));
        try {
            yaml.save(dataFile);
        } catch (Exception ex) {
            getLogger().warning("Could not save data.yml: " + ex.getMessage());
        }
    }

    private long nextDeadline() {
        if (mode == Mode.INTERVAL) return System.currentTimeMillis() + intervalSeconds * 1000L;

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime best = null;
        for (String value : getConfig().getStringList("respawn.schedule")) {
            try {
                LocalDateTime candidate = LocalDate.now().atTime(LocalTime.parse(value));
                if (!candidate.isAfter(now)) candidate = candidate.plusDays(1);
                if (best == null || candidate.isBefore(best)) best = candidate;
            } catch (DateTimeParseException ex) {
                getLogger().warning("Invalid respawn.schedule time: " + value);
            }
        }
        if (best == null) return System.currentTimeMillis() + intervalSeconds * 1000L;
        return best.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private long remaining(WorldState state) {
        if (state == null) return -1L;
        if (state.paused) return Math.max(0L, state.pausedRemaining);
        if (state.deadline <= 0L) return -1L;
        return Math.max(0L, (state.deadline - System.currentTimeMillis() + 999L) / 1000L);
    }

    private String formatTime(long seconds) {
        if (seconds < 0L) return "Дракон жив";
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long secs = seconds % 60L;
        return hours > 0L
                ? String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, secs)
                : String.format(Locale.ROOT, "%02d:%02d", minutes, secs);
    }

    private boolean hasAliveDragon(World world) {
        return world.getEntitiesByClass(EnderDragon.class).stream().anyMatch(entity -> entity.isValid() && !entity.isDead());
    }

    private void tick() {
        if (!enabled) {
            updateHolograms();
            return;
        }

        boolean changed = false;
        for (String worldName : worldNames) {
            World world = Bukkit.getWorld(worldName);
            if (world == null) continue;

            WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
            if (hasAliveDragon(world)) {
                if (state.deadline != 0L || state.paused) {
                    state.deadline = 0L;
                    state.paused = false;
                    state.pausedRemaining = 0L;
                    changed = true;
                }
                continue;
            }

            if (state.deadline <= 0L && !state.paused) {
                state.deadline = nextDeadline();
                changed = true;
            }

            if (state.paused) continue;

            long left = remaining(state);
            if (left <= 0L) {
                if (spawnDragon(world)) {
                    state.deadline = 0L;
                    state.paused = false;
                    state.pausedRemaining = 0L;
                    announce("respawned", world, "00:00");
                } else {
                    // Retry soon if the world temporarily refused the spawn.
                    state.deadline = System.currentTimeMillis() + 10_000L;
                }
                changed = true;
            } else {
                for (String threshold : getConfig().getStringList("notifications.thresholds")) {
                    try {
                        if (left == Long.parseLong(threshold)) {
                            announce("countdown", world, formatTime(left));
                        }
                    } catch (NumberFormatException ignored) {
                        // Ignore a malformed notification value.
                    }
                }
            }
        }

        if (changed) saveData();
        updateHolograms();
    }

    private void announce(String key, World world, String time) {
        String message = getConfig().getString("messages." + key, "");
        message = message.replace("%time%", time).replace("%world%", world.getName());
        if (!message.isBlank()) Bukkit.broadcastMessage(color(message));
        if ("respawned".equals(key)) {
            world.playSound(world.getSpawnLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1.0f, 1.0f);
        }
    }

    private boolean spawnDragon(World world) {
        if (hasAliveDragon(world)) return false;

        try {
            EnderDragon dragon = (EnderDragon) world.spawnEntity(world.getSpawnLocation(), EntityType.ENDER_DRAGON);
            applyDragonStats(dragon);
            String name = getConfig().getString("dragon.custom-name", "&5&lЭндер-дракон");
            if (name != null && !name.isBlank()) {
                dragon.setCustomName(color(name));
                dragon.setCustomNameVisible(true);
            }
            return true;
        } catch (Exception ex) {
            getLogger().warning("Could not spawn dragon in " + world.getName() + ": " + ex.getMessage());
            return false;
        }
    }

    private void spawnDragons(String requestedWorld, CommandSender sender) {
        int spawned = 0;
        int alreadyAlive = 0;
        for (String worldName : worldNames) {
            if (!"all".equalsIgnoreCase(requestedWorld) && !worldName.equalsIgnoreCase(requestedWorld)) continue;
            World world = Bukkit.getWorld(worldName);
            if (world == null) continue;
            if (hasAliveDragon(world)) {
                alreadyAlive++;
                continue;
            }
            if (spawnDragon(world)) {
                WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
                state.deadline = 0L;
                state.paused = false;
                state.pausedRemaining = 0L;
                spawned++;
            }
        }
        saveData();
        sender.sendMessage(color(PREFIX + "&aСоздано драконов: &f" + spawned + " &7| Уже живы: &f" + alreadyAlive));
    }

    private void applyDragonStats(EnderDragon dragon) {
        double maxHealth = Math.max(1.0, getConfig().getDouble("dragon.max-health", 200.0));
        double damage = Math.max(0.0, getConfig().getDouble("dragon.attack-damage", 20.0));

        var healthAttribute = dragon.getAttribute(Attribute.MAX_HEALTH);
        if (healthAttribute != null) {
            healthAttribute.setBaseValue(maxHealth);
            dragon.setHealth(Math.min(maxHealth, healthAttribute.getValue()));
        }

        var damageAttribute = dragon.getAttribute(Attribute.ATTACK_DAMAGE);
        if (damageAttribute != null) damageAttribute.setBaseValue(damage);
    }

    private void applyStatsToAllDragons() {
        for (String worldName : worldNames) {
            World world = Bukkit.getWorld(worldName);
            if (world == null) continue;
            for (EnderDragon dragon : world.getEntitiesByClass(EnderDragon.class)) {
                if (dragon.isValid() && !dragon.isDead()) applyDragonStats(dragon);
            }
        }
    }

    private void payKillReward(Player killer) {
        double amount = getConfig().getDouble("rewards.per-kill", 100.0);
        if (amount <= 0.0) return;

        if (!Bukkit.getPluginManager().isPluginEnabled("Vault")) {
            if (notifiedVaultMissing.add("missing")) {
                getLogger().warning("Vault is not installed/enabled. Dragon money rewards are disabled until Vault is available.");
            }
            return;
        }

        try {
            Class<?> economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> registration = getServer().getServicesManager().getRegistration(economyClass);
            if (registration == null) {
                getLogger().warning("Vault is enabled, but no economy provider is registered.");
                return;
            }

            Object economy = registration.getProvider();
            Method deposit = economyClass.getMethod("depositPlayer", OfflinePlayer.class, double.class);
            Object response = deposit.invoke(economy, killer, amount);
            boolean success = (Boolean) response.getClass().getMethod("transactionSuccess").invoke(response);

            if (success) {
                killer.sendMessage(color(PREFIX + "&aЗа убийство дракона начислено &e" + amount + " монет&a."));
            } else {
                getLogger().warning("Vault refused a dragon kill reward for " + killer.getName());
            }
        } catch (Exception ex) {
            getLogger().warning("Could not pay Vault reward: " + ex.getMessage());
        }
    }

    @EventHandler
    public void onDragonDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof EnderDragon dragon)) return;
        String worldName = dragon.getWorld().getName();
        if (!worldNames.contains(worldName)) return;

        Player killer = dragon.getKiller();
        if (killer != null) {
            kills.merge(killer.getName(), 1, Integer::sum);
            payKillReward(killer);
        }

        WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
        state.deadline = nextDeadline();
        state.paused = false;
        state.pausedRemaining = 0L;
        saveData();

        String message = getConfig().getString("messages.killed", "");
        message = message.replace("%time%", formatTime(remaining(state))).replace("%world%", worldName);
        if (!message.isBlank()) Bukkit.broadcastMessage(color(message));
        updateHolograms();
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    private ItemStack item(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(name));
            meta.setLore(Arrays.stream(lore).map(this::color).toList());
            meta.addItemFlags(ItemFlag.values());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void fill(Inventory inventory) {
        ItemStack pane = item(Material.PURPLE_STAINED_GLASS_PANE, "&8 ");
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            if (slot < 9 || slot >= inventory.getSize() - 9 || slot % 9 == 0 || slot % 9 == 8) {
                inventory.setItem(slot, pane);
            }
        }
    }

    private Inventory createMenu(MenuType type, String worldName, String title) {
        MenuHolder holder = new MenuHolder(type, worldName);
        Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, color(title));
        holder.inventory = inventory;
        fill(inventory);
        return inventory;
    }

    private void openMain(Player player) {
        Inventory inv = createMenu(MenuType.MAIN, null, "&5&lAUTO DRAGON &8| &0Главное меню");
        String firstWorld = worldNames.isEmpty() ? "world_the_end" : worldNames.get(0);
        WorldState firstState = states.get(firstWorld);

        inv.setItem(4, item(Material.DRAGON_EGG, "&d&lAUTO DRAGON RESPAWN",
                "&7Управление возрождением драконов",
                "&8Paper 1.21.11 | версия 2.0.0",
                "&7Миров Энда: &f" + worldNames.size()));

        inv.setItem(20, item(Material.ENDER_EYE, "&dМиры Энда",
                "&7Отдельный таймер для каждого мира",
                "&eНажми, чтобы открыть список миров"));
        inv.setItem(22, item(Material.DRAGON_HEAD, "&5Статистика убийств",
                "&7Таблица лучших охотников",
                "&eНажми, чтобы открыть топ"));
        inv.setItem(24, item(Material.COMPARATOR, "&bНастройки дракона",
                "&7Здоровье: &f" + getConfig().getDouble("dragon.max-health", 200.0) + " HP",
                "&7Урон: &f" + getConfig().getDouble("dragon.attack-damage", 20.0),
                "&eНажми, чтобы изменить параметры"));

        inv.setItem(31, item(Material.CLOCK, "&eБлижайший таймер",
                "&7Мир: &f" + firstWorld,
                "&7Статус: &f" + statusText(firstWorld, firstState),
                "&7Осталось: &e" + timerText(firstWorld, firstState)));

        inv.setItem(40, item(Material.LIME_DYE, "&aПризвать во всех мирах",
                "&7Создаст дракона только там, где",
                "&7его сейчас нет."));
        inv.setItem(49, item(Material.BARRIER, "&cЗакрыть"));
        player.openInventory(inv);
    }

    private void openWorlds(Player player) {
        Inventory inv = createMenu(MenuType.WORLDS, null, "&5&lAUTO DRAGON &8| &0Миры Энда");
        int[] slots = {10, 12, 14, 16, 19, 21, 23, 25, 28, 30, 32, 34};
        int index = 0;

        for (String worldName : worldNames) {
            if (index >= slots.length) break;
            World world = Bukkit.getWorld(worldName);
            WorldState state = states.get(worldName);
            boolean alive = world != null && hasAliveDragon(world);
            inv.setItem(slots[index++], item(alive ? Material.DRAGON_EGG : Material.CLOCK,
                    "&d&l" + worldName,
                    "&7Статус: " + (alive ? "&aДракон жив" : state != null && state.paused ? "&cПауза" : "&eОжидание"),
                    "&7Таймер: &f" + timerText(worldName, state),
                    "&eНажми для управления"));
        }

        inv.setItem(49, item(Material.ARROW, "&eНазад"));
        player.openInventory(inv);
    }

    private void openWorld(Player player, String worldName) {
        World world = Bukkit.getWorld(worldName);
        WorldState state = states.get(worldName);
        boolean alive = world != null && hasAliveDragon(world);

        Inventory inv = createMenu(MenuType.WORLD, worldName, "&5&lAUTO DRAGON &8| &0" + worldName);
        inv.setItem(13, item(alive ? Material.DRAGON_EGG : Material.CLOCK, "&d&l" + worldName,
                "&7Статус: " + (alive ? "&aДракон жив" : "&eДракон отсутствует"),
                "&7Таймер: &f" + timerText(worldName, state),
                "&7Режим: &f" + mode.name()));

        inv.setItem(20, item(state != null && state.paused ? Material.LIME_DYE : Material.RED_DYE,
                state != null && state.paused ? "&aПродолжить таймер" : "&cПауза таймера",
                "&7Приостанавливает только этот мир."));
        inv.setItem(22, item(Material.DRAGON_HEAD, "&dПризвать дракона",
                "&7Если дракон уже жив, второй",
                "&7создан не будет."));
        inv.setItem(24, item(Material.REPEATER, "&eСбросить таймер",
                "&7Запустить отсчёт заново на &f" + intervalSeconds + " сек."));
        inv.setItem(31, item(Material.BOOK, "&bСтатистика",
                "&7Всего убийств: &f" + totalKills()));
        inv.setItem(49, item(Material.ARROW, "&eНазад к мирам"));
        player.openInventory(inv);
    }

    private void openSettings(Player player) {
        double hp = getConfig().getDouble("dragon.max-health", 200.0);
        double damage = getConfig().getDouble("dragon.attack-damage", 20.0);

        Inventory inv = createMenu(MenuType.SETTINGS, null, "&5&lAUTO DRAGON &8| &0Настройки");
        inv.setItem(4, item(Material.ANVIL, "&b&lПараметры дракона",
                "&7Изменения применяются к живым",
                "&7драконам и следующим возрождениям."));
        inv.setItem(20, item(Material.RED_CONCRETE, "&c- 10 HP",
                "&7Текущее здоровье: &f" + hp,
                "&eНажми, чтобы уменьшить"));
        inv.setItem(22, item(Material.GOLDEN_APPLE, "&aЗдоровье дракона",
                "&f" + hp + " HP",
                "&7Обычный игрок: 20 HP"));
        inv.setItem(24, item(Material.LIME_CONCRETE, "&a+ 10 HP",
                "&7Текущее здоровье: &f" + hp,
                "&eНажми, чтобы увеличить"));

        inv.setItem(29, item(Material.REDSTONE, "&c- 1 урон",
                "&7Текущий урон: &f" + damage,
                "&eНажми, чтобы уменьшить"));
        inv.setItem(31, item(Material.IRON_SWORD, "&dУрон дракона",
                "&f" + damage,
                "&7Значение Attribute.ATTACK_DAMAGE"));
        inv.setItem(33, item(Material.EMERALD, "&a+ 1 урон",
                "&7Текущий урон: &f" + damage,
                "&eНажми, чтобы увеличить"));

        inv.setItem(40, item(Material.PAPER, "&eНаграда за убийство",
                "&7Vault: &f" + getConfig().getDouble("rewards.per-kill", 100.0) + " монет",
                "&7Изменяется в config.yml"));
        inv.setItem(49, item(Material.ARROW, "&eНазад"));
        player.openInventory(inv);
    }

    private void openStats(Player player) {
        Inventory inv = createMenu(MenuType.STATS, null, "&5&lAUTO DRAGON &8| &0Топ убийц");
        inv.setItem(4, item(Material.NETHER_STAR, "&d&lЛучшие охотники",
                "&7Всего убийств дракона: &f" + totalKills()));

        List<Map.Entry<String, Integer>> top = kills.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER)))
                .limit(10)
                .toList();

        Material[] medals = {Material.GOLD_INGOT, Material.IRON_INGOT, Material.COPPER_INGOT};
        int[] slots = {20, 21, 22, 23, 24, 29, 30, 31, 32, 33};

        for (int i = 0; i < top.size(); i++) {
            Map.Entry<String, Integer> entry = top.get(i);
            Material icon = i < medals.length ? medals[i] : Material.PLAYER_HEAD;
            inv.setItem(slots[i], item(icon, "&e#" + (i + 1) + " &f" + entry.getKey(),
                    "&7Убийств: &d" + entry.getValue()));
        }

        if (top.isEmpty()) {
            inv.setItem(22, item(Material.BARRIER, "&cПока нет статистики",
                    "&7Победите дракона, чтобы попасть в топ."));
        }
        inv.setItem(49, item(Material.ARROW, "&eНазад"));
        player.openInventory(inv);
    }

    private String statusText(String worldName, WorldState state) {
        World world = Bukkit.getWorld(worldName);
        if (world != null && hasAliveDragon(world)) return "&aДракон жив";
        if (state != null && state.paused) return "&cПауза";
        return "&eТаймер";
    }

    private String timerText(String worldName, WorldState state) {
        World world = Bukkit.getWorld(worldName);
        if (world != null && hasAliveDragon(world)) return "Дракон жив";
        if (state == null) return "—";
        return (state.paused ? "Пауза: " : "") + formatTime(remaining(state));
    }

    private int totalKills() {
        return kills.values().stream().mapToInt(Integer::intValue).sum();
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;

        int slot = event.getRawSlot();
        switch (holder.type) {
            case MAIN -> {
                if (slot == 20) openWorlds(player);
                else if (slot == 22) openStats(player);
                else if (slot == 24) {
                    if (player.hasPermission("autodragon.admin")) openSettings(player);
                    else player.sendMessage(color(PREFIX + "&cНастройки доступны только администраторам."));
                }
                else if (slot == 31) {
                    if (!worldNames.isEmpty()) openWorld(player, worldNames.get(0));
                } else if (slot == 40) {
                    if (player.hasPermission("autodragon.admin")) spawnDragons("all", player);
                    else player.sendMessage(color(PREFIX + "&cПризывать дракона могут только администраторы."));
                }
                else if (slot == 49) player.closeInventory();
            }
            case WORLDS -> {
                if (slot == 49) {
                    openMain(player);
                    return;
                }
                int[] slots = {10, 12, 14, 16, 19, 21, 23, 25, 28, 30, 32, 34};
                for (int i = 0; i < slots.length && i < worldNames.size(); i++) {
                    if (slots[i] == slot) {
                        openWorld(player, worldNames.get(i));
                        return;
                    }
                }
            }
            case WORLD -> {
                if (!player.hasPermission("autodragon.admin") && slot != 49 && slot != 31) {
                    player.sendMessage(color(PREFIX + "&cУправление мирами доступно только администраторам."));
                    return;
                }
                String worldName = holder.worldName;
                if (worldName == null) return;
                World world = Bukkit.getWorld(worldName);
                WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
                if (slot == 20) {
                    if (state.paused) {
                        state.deadline = System.currentTimeMillis() + state.pausedRemaining;
                        state.paused = false;
                        state.pausedRemaining = 0L;
                    } else if (state.deadline > 0L) {
                        state.pausedRemaining = Math.max(0L, state.deadline - System.currentTimeMillis());
                        state.paused = true;
                    }
                    saveData();
                    openWorld(player, worldName);
                } else if (slot == 22) {
                    if (world == null) {
                        player.sendMessage(color(PREFIX + "&cМир не загружен."));
                    } else if (hasAliveDragon(world)) {
                        player.sendMessage(color(PREFIX + "&eВ этом мире дракон уже жив."));
                    } else if (spawnDragon(world)) {
                        state.deadline = 0L;
                        state.paused = false;
                        player.sendMessage(color(PREFIX + "&aДракон призван."));
                    }
                    saveData();
                    openWorld(player, worldName);
                } else if (slot == 24) {
                    if (world == null || !hasAliveDragon(world)) {
                        state.deadline = nextDeadline();
                        state.paused = false;
                        state.pausedRemaining = 0L;
                    }
                    saveData();
                    openWorld(player, worldName);
                } else if (slot == 31) {
                    openStats(player);
                } else if (slot == 49) {
                    openWorlds(player);
                }
            }
            case SETTINGS -> {
                double hp = getConfig().getDouble("dragon.max-health", 200.0);
                double damage = getConfig().getDouble("dragon.attack-damage", 20.0);
                if (slot == 20) setDragonHealth(Math.max(20.0, hp - 10.0));
                else if (slot == 24) setDragonHealth(Math.min(5000.0, hp + 10.0));
                else if (slot == 29) setDragonDamage(Math.max(1.0, damage - 1.0));
                else if (slot == 33) setDragonDamage(Math.min(500.0, damage + 1.0));
                else if (slot == 49) {
                    openMain(player);
                    return;
                }
                openSettings(player);
            }
            case STATS -> {
                if (slot == 49) openMain(player);
            }
        }
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    private void setDragonHealth(double value) {
        getConfig().set("dragon.max-health", value);
        saveConfig();
        applyStatsToAllDragons();
    }

    private void setDragonDamage(double value) {
        getConfig().set("dragon.attack-damage", value);
        saveConfig();
        applyStatsToAllDragons();
    }

    private void setAllPaused(boolean pause) {
        long now = System.currentTimeMillis();
        for (String worldName : worldNames) {
            World world = Bukkit.getWorld(worldName);
            if (world != null && hasAliveDragon(world)) continue;
            WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
            if (pause && !state.paused && state.deadline > 0L) {
                state.pausedRemaining = Math.max(0L, state.deadline - now);
                state.paused = true;
            } else if (!pause && state.paused) {
                state.deadline = now + state.pausedRemaining;
                state.pausedRemaining = 0L;
                state.paused = false;
            }
        }
        saveData();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("menu")) {
            if (sender instanceof Player player) {
                if (!player.hasPermission("autodragon.info")) {
                    player.sendMessage(color(PREFIX + "&cНет прав."));
                    return true;
                }
                openMain(player);
            } else {
                sendAllTimes(sender);
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("time")) {
            if (args.length >= 2) {
                String name = args[1];
                WorldState state = states.get(name);
                sender.sendMessage(color(PREFIX + "&f" + name + "&7: &e" + timerText(name, state)));
            } else sendAllTimes(sender);
            return true;
        }

        if (sub.equals("top") || sub.equals("stats")) {
            if (sender instanceof Player player) openStats(player);
            else {
                sender.sendMessage(color("&dТоп убийц дракона:"));
                getTopEntries().forEach(entry -> sender.sendMessage(color("&7- &f" + entry.getKey() + ": &e" + entry.getValue())));
            }
            return true;
        }

        if (!sender.hasPermission("autodragon.admin")) {
            sender.sendMessage(color(PREFIX + "&cНет прав."));
            return true;
        }

        switch (sub) {
            case "respawn" -> spawnDragons(args.length >= 2 ? args[1] : "all", sender);
            case "reset" -> {
                String target = args.length >= 2 ? args[1] : "all";
                for (String worldName : worldNames) {
                    if (!"all".equalsIgnoreCase(target) && !worldName.equalsIgnoreCase(target)) continue;
                    World world = Bukkit.getWorld(worldName);
                    if (world != null && hasAliveDragon(world)) continue;
                    WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
                    state.deadline = nextDeadline();
                    state.paused = false;
                    state.pausedRemaining = 0L;
                }
                saveData();
                sender.sendMessage(color(PREFIX + "&aТаймер сброшен."));
            }
            case "pause" -> {
                setAllPaused(true);
                sender.sendMessage(color(PREFIX + "&eТаймеры остановлены."));
            }
            case "resume" -> {
                setAllPaused(false);
                sender.sendMessage(color(PREFIX + "&aТаймеры продолжены."));
            }
            case "settime" -> {
                if (args.length < 2) {
                    sender.sendMessage(color("&cИспользование: /dragon settime <секунды>"));
                    return true;
                }
                try {
                    intervalSeconds = Math.max(60L, Long.parseLong(args[1]));
                    getConfig().set("respawn.interval-seconds", intervalSeconds);
                    saveConfig();
                    for (String worldName : worldNames) {
                        World world = Bukkit.getWorld(worldName);
                        if (world != null && hasAliveDragon(world)) continue;
                        WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
                        if (!state.paused) state.deadline = nextDeadline();
                    }
                    saveData();
                    sender.sendMessage(color(PREFIX + "&aИнтервал установлен: &e" + intervalSeconds + " сек."));
                } catch (NumberFormatException ex) {
                    sender.sendMessage(color("&cВведите целое число секунд."));
                }
            }
            case "hp" -> {
                if (args.length < 2) {
                    sender.sendMessage(color("&cИспользование: /dragon hp <значение>"));
                    return true;
                }
                try {
                    setDragonHealth(Math.max(20.0, Math.min(5000.0, Double.parseDouble(args[1]))));
                    sender.sendMessage(color(PREFIX + "&aЗдоровье установлено: &e" + getConfig().getDouble("dragon.max-health")));
                } catch (NumberFormatException ex) {
                    sender.sendMessage(color("&cВведите число."));
                }
            }
            case "damage" -> {
                if (args.length < 2) {
                    sender.sendMessage(color("&cИспользование: /dragon damage <значение>"));
                    return true;
                }
                try {
                    setDragonDamage(Math.max(1.0, Math.min(500.0, Double.parseDouble(args[1]))));
                    sender.sendMessage(color(PREFIX + "&aУрон установлен: &e" + getConfig().getDouble("dragon.attack-damage")));
                } catch (NumberFormatException ex) {
                    sender.sendMessage(color("&cВведите число."));
                }
            }
            case "reload" -> {
                loadSettings();
                initializeWorlds();
                applyStatsToAllDragons();
                updateHolograms();
                sender.sendMessage(color(PREFIX + "&aКонфигурация перезагружена."));
            }
            case "kill" -> {
                String target = args.length >= 2 ? args[1] : "all";
                int removed = 0;
                for (String worldName : worldNames) {
                    if (!"all".equalsIgnoreCase(target) && !worldName.equalsIgnoreCase(target)) continue;
                    World world = Bukkit.getWorld(worldName);
                    if (world == null) continue;
                    for (EnderDragon dragon : world.getEntitiesByClass(EnderDragon.class)) {
                        dragon.remove();
                        removed++;
                    }
                    WorldState state = states.computeIfAbsent(worldName, ignored -> new WorldState());
                    state.deadline = nextDeadline();
                    state.paused = false;
                }
                saveData();
                sender.sendMessage(color(PREFIX + "&aУдалено драконов: &f" + removed));
            }
            default -> sender.sendMessage(color("&dКоманды: &f/dragon [menu|time|top|respawn|reset|pause|resume|settime|hp|damage|reload|kill]"));
        }
        return true;
    }

    private void sendAllTimes(CommandSender sender) {
        sender.sendMessage(color("&5&lТаймеры эндер-драконов:"));
        for (String worldName : worldNames) {
            sender.sendMessage(color("&7" + worldName + ": &e" + timerText(worldName, states.get(worldName))));
        }
    }

    private List<Map.Entry<String, Integer>> getTopEntries() {
        return kills.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER)))
                .limit(10)
                .toList();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> subs = Arrays.asList("menu", "time", "top", "stats", "respawn", "reset", "pause", "resume",
                "settime", "hp", "damage", "reload", "kill");
        if (args.length == 1) {
            return subs.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && Arrays.asList("time", "respawn", "reset", "kill").contains(args[0].toLowerCase(Locale.ROOT))) {
            List<String> options = new ArrayList<>(worldNames);
            options.add("all");
            return options.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && Arrays.asList("settime", "hp", "damage").contains(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("3600", "7200", "200", "20").stream()
                    .filter(s -> s.startsWith(args[1])).toList();
        }
        return Collections.emptyList();
    }

    private Location hologramLocation(World world) {
        String configuredWorld = getConfig().getString("hologram.world", "world_the_end");
        if (world.getName().equals(configuredWorld)) {
            return new Location(world,
                    getConfig().getDouble("hologram.x", 0.5),
                    getConfig().getDouble("hologram.y", 80.0),
                    getConfig().getDouble("hologram.z", 0.5));
        }
        Location spawn = world.getSpawnLocation();
        return spawn.add(
                getConfig().getDouble("hologram.offset-x", 0.0),
                getConfig().getDouble("hologram.offset-y", 5.0),
                getConfig().getDouble("hologram.offset-z", 0.0));
    }

    private void updateHolograms() {
        if (!getConfig().getBoolean("hologram.enabled", true)) {
            removeHolograms();
            return;
        }

        for (String worldName : worldNames) {
            World world = Bukkit.getWorld(worldName);
            if (world == null) continue;
            Location location = hologramLocation(world);
            if (!location.getChunk().isLoaded()) continue;

            TextDisplay display = null;
            for (Entity entity : location.getWorld().getEntities()) {
                if (entity instanceof TextDisplay text
                        && text.getPersistentDataContainer().has(hologramKey, PersistentDataType.BYTE)
                        && worldName.equals(text.getPersistentDataContainer().get(hologramWorldKey, PersistentDataType.STRING))) {
                    display = text;
                    break;
                }
            }

            if (display == null) {
                display = world.spawn(location, TextDisplay.class, text -> {
                    text.getPersistentDataContainer().set(hologramKey, PersistentDataType.BYTE, (byte) 1);
                    text.getPersistentDataContainer().set(hologramWorldKey, PersistentDataType.STRING, worldName);
                    text.setBillboard(Display.Billboard.CENTER);
                    text.setSeeThrough(true);
                    text.setShadowed(true);
                    text.setAlignment(TextDisplay.TextAlignment.CENTER);
                    text.setPersistent(true);
                });
            }

            WorldState state = states.get(worldName);
            String text = getConfig().getString("hologram.text",
                    "&5&lЭНДЕР-ДРАКОН\n&fМир: &d%world%\n&fВозрождение: &e%time%");
            text = text.replace("%world%", worldName).replace("%time%", timerText(worldName, state));
            display.text(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand().deserialize(text));
            display.teleport(location);
        }
    }

    private void removeHolograms() {
        if (hologramKey == null) return;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (entity instanceof TextDisplay text
                        && text.getPersistentDataContainer().has(hologramKey, PersistentDataType.BYTE)) {
                    text.remove();
                }
            }
        }
    }
}