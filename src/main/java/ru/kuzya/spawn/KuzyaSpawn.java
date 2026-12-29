package ru.kuzya.spawn;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.plugin.java.JavaPlugin;

/** Спавн в отдельном мире + случайная телепортация в основной мир через портал в аду. */
public final class KuzyaSpawn extends JavaPlugin implements Listener, CommandExecutor {
    private static final LegacyComponentSerializer L = LegacyComponentSerializer.legacyAmpersand();
    private static final Set<Material> UNSAFE = Set.of(Material.LAVA, Material.WATER, Material.MAGMA_BLOCK,
            Material.CACTUS, Material.FIRE, Material.SOUL_FIRE, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.SWEET_BERRY_BUSH, Material.POWDER_SNOW, Material.WITHER_ROSE, Material.POINTED_DRIPSTONE,
            Material.BUBBLE_COLUMN, Material.KELP, Material.SEAGRASS, Material.TALL_SEAGRASS);

    private final Map<UUID, Long> cooldown = new HashMap<>();
    private final Random rnd = new Random();
    private final Map<UUID, Long> noFall = new HashMap<>();
    private NamespacedKey guideKey;
    private final List<String> zoneWorlds = new ArrayList<>();
    private final List<int[]> zones = new ArrayList<>();

    private static Component m(String s) {
        return L.deserialize(s);
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        loadZones();
        if (getCommand("rtp") != null) getCommand("rtp").setExecutor(this);
        if (getCommand("spawn") != null) getCommand("spawn").setExecutor(this);
        if (getCommand("setspawn") != null) getCommand("setspawn").setExecutor(this);
        for (String n : new String[] {"exit", "guides", "setguides"}) {
            if (getCommand(n) != null) getCommand(n).setExecutor(this);
        }
        guideKey = new NamespacedKey(this, "guide_npc");
        String gwName = getConfig().getString("guides-world", "guides");
        if (Bukkit.getWorld(gwName) == null && new java.io.File(Bukkit.getWorldContainer(), gwName).isDirectory()) {
            getLogger().info("Загружаю мир гайдов " + gwName + "...");
            Bukkit.createWorld(new WorldCreator(gwName));
        }
        World gw0 = guidesWorld();
        if (gw0 != null) {
            gw0.setStorm(false);
            gw0.setThundering(false);
            gw0.setGameRule(org.bukkit.GameRule.DO_WEATHER_CYCLE, false);
        }
        // Папка мира-спавна есть на диске, но сервер сам её не грузит — подгружаем сами.
        String swName = getConfig().getString("spawn-world", "spawn");
        if (Bukkit.getWorld(swName) == null && new java.io.File(Bukkit.getWorldContainer(), swName).isDirectory()) {
            getLogger().info("Загружаю мир " + swName + "...");
            Bukkit.createWorld(new WorldCreator(swName));
        }
        World sw0 = spawnWorld();
        if (sw0 != null && getConfig().getBoolean("protection.no-weather", true)) {
            sw0.setStorm(false);
            sw0.setThundering(false);
            sw0.setGameRule(org.bukkit.GameRule.DO_WEATHER_CYCLE, false);
        }
        getLogger().info("Защита лобби включена, версия " + getDescription().getVersion());
        World sw = spawnWorld();
        World tw = targetWorld();
        getLogger().info("Мир-спавн: " + getConfig().getString("spawn-world") + (sw == null ? " (НЕ НАЙДЕН!)" : " (ок)"));
        getLogger().info("Основной мир: " + getConfig().getString("target-world") + (tw == null ? " (НЕ НАЙДЕН!)" : " (ок)"));
    }

    /** Точка спавна, выставленная /setspawn; если её нет — точка спавна мира-спавна. */
    private Location spawnPoint() {
        String w = getConfig().getString("spawn-point.world");
        if (w != null && Bukkit.getWorld(w) != null) {
            return new Location(Bukkit.getWorld(w), getConfig().getDouble("spawn-point.x"),
                    getConfig().getDouble("spawn-point.y"), getConfig().getDouble("spawn-point.z"),
                    (float) getConfig().getDouble("spawn-point.yaw"), (float) getConfig().getDouble("spawn-point.pitch"));
        }
        World sw = spawnWorld();
        return sw == null ? null : sw.getSpawnLocation();
    }

    private World spawnWorld() {
        return Bukkit.getWorld(getConfig().getString("spawn-world", "spawn"));
    }

    private World guidesWorld() {
        return Bukkit.getWorld(getConfig().getString("guides-world", "guides"));
    }

    /** Мир-спавн или мир гайдов: на оба действует защита лобби. */
    private boolean lobbyWorld(World w) {
        return w != null && (w.equals(spawnWorld()) || w.equals(guidesWorld()));
    }

    private Location guidesPoint() {
        String w = getConfig().getString("guides-point.world");
        if (w != null && Bukkit.getWorld(w) != null) {
            return new Location(Bukkit.getWorld(w), getConfig().getDouble("guides-point.x"),
                    getConfig().getDouble("guides-point.y"), getConfig().getDouble("guides-point.z"),
                    (float) getConfig().getDouble("guides-point.yaw"), (float) getConfig().getDouble("guides-point.pitch"));
        }
        World gw = guidesWorld();
        return gw == null ? null : gw.getSpawnLocation();
    }

    private World targetWorld() {
        return Bukkit.getWorld(getConfig().getString("target-world", "world"));
    }

    // ---------- Спавн игроков в мире-спавне ----------

    @EventHandler(priority = EventPriority.HIGH)
    public void onJoin(PlayerJoinEvent e) {
        String mode = getConfig().getString("join-mode", "first").toLowerCase();
        Location sp = spawnPoint();
        if (sp == null || mode.equals("never")) return;
        if (mode.equals("always") || !e.getPlayer().hasPlayedBefore()) {
            e.getPlayer().teleport(sp);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent e) {
        if (!getConfig().getBoolean("respawn.enabled", true)) return;
        Location sp = spawnPoint();
        if (sp == null) return;
        boolean bed = e.isBedSpawn() || e.isAnchorSpawn();
        if (bed && !getConfig().getBoolean("respawn.ignore-bed", false)) return;
        e.setRespawnLocation(sp);
    }

    // ---------- Портал ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent e) {
        if (e.getCause() != TeleportCause.NETHER_PORTAL) return;
        World sw = spawnWorld();
        World from = e.getFrom().getWorld();
        if (sw == null || from == null || !from.equals(sw)) return;
        e.setCancelled(true);
        randomTeleport(e.getPlayer());
    }

    // ---------- Защита мира-спавна ----------

    private boolean inSpawnWorld(org.bukkit.entity.Entity en) {
        return lobbyWorld(en.getWorld());
    }

    // ---------- Запрет строить и взаимодействовать (без сообщений) ----------

    private boolean locked(Player p) {
        return inSpawnWorld(p) && !p.hasPermission("kuzyaspawn.bypass");
    }

    private boolean noBuild() {
        return getConfig().getBoolean("protection.no-build", true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (noBuild() && locked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (noBuild() && locked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        if (noBuild() && locked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (noBuild() && locked(e.getPlayer())) e.setCancelled(true);
    }

    /** Люки, двери, кнопки, рычаги, сундуки, грядки (топтание) и т.д. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (!getConfig().getBoolean("protection.no-interact", true)) return;
        if (e.getClickedBlock() == null || !locked(e.getPlayer())) return;
        e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        e.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        if (!getConfig().getBoolean("protection.no-interact", true) || !locked(e.getPlayer())) return;
        org.bukkit.entity.EntityType t = e.getRightClicked().getType();
        // игроков и NPC (villager и т.п.) не трогаем, блокируем рамки, стойки, лодки, вагонетки
        if (t == org.bukkit.entity.EntityType.ITEM_FRAME || t == org.bukkit.entity.EntityType.GLOW_ITEM_FRAME
                || t == org.bukkit.entity.EntityType.ARMOR_STAND || t == org.bukkit.entity.EntityType.PAINTING)
            e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent e) {
        if (locked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHanging(HangingBreakByEntityEvent e) {
        if (noBuild() && e.getRemover() instanceof Player p && locked(p)) e.setCancelled(true);
    }

    /** Взрывы, огонь, топтание грядок мобами. */
    @EventHandler(ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) {
        if (noBuild() && inSpawnWorld(e.getEntity())) e.blockList().clear();
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        if (noBuild() && lobbyWorld(e.getBlock().getWorld())) e.blockList().clear();
    }

    @EventHandler(ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        if (noBuild() && lobbyWorld(e.getBlock().getWorld())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        if (noBuild() && lobbyWorld(e.getBlock().getWorld())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        if (noBuild() && inSpawnWorld(e.getEntity())) e.setCancelled(true);
    }

    /** Нет дождя и грозы. */
    @EventHandler(ignoreCancelled = true)
    public void onWeather(WeatherChangeEvent e) {
        if (e.toWeatherState() && getConfig().getBoolean("protection.no-weather", true)
                && lobbyWorld(e.getWorld())) e.setCancelled(true);
    }

    /** Нет голода. */
    @EventHandler(ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent e) {
        if (getConfig().getBoolean("protection.no-hunger", true) && inSpawnWorld(e.getEntity())) {
            e.setCancelled(true);
            if (e.getEntity() instanceof Player p) {
                p.setFoodLevel(20);
                p.setSaturation(20f);
            }
        }
    }

    /** Нет мобов (любых). */
    @EventHandler(ignoreCancelled = true)
    public void onMobSpawn(CreatureSpawnEvent e) {
        // NPC и мобы, созданные плагинами или командой (аукционист, продавец и т.д.), пропускаем
        CreatureSpawnEvent.SpawnReason r = e.getSpawnReason();
        if (r == CreatureSpawnEvent.SpawnReason.CUSTOM || r == CreatureSpawnEvent.SpawnReason.COMMAND) return;
        if (getConfig().getBoolean("protection.no-mobs", true) && inSpawnWorld(e.getEntity())) e.setCancelled(true);
    }

    /** Нет никакого урона игрокам (падение, огонь, пустота, мобы, игроки...). */
    /** После телепорта в регион и выхода из мира гайдов падение не наносит урон. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFallProtect(EntityDamageEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.FALL || !(e.getEntity() instanceof Player p)) return;
        Long until = noFall.get(p.getUniqueId());
        if (until == null) return;
        if (System.currentTimeMillis() > until) {
            noFall.remove(p.getUniqueId());
            return;
        }
        e.setCancelled(true);
    }

    private void protectFall(Player p, int seconds) {
        noFall.put(p.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!getConfig().getBoolean("protection.no-damage", true)) return;
        if (e.getEntity() instanceof Player p && inSpawnWorld(p)) {
            e.setCancelled(true);
            if (e.getCause() == EntityDamageEvent.DamageCause.VOID) toSpawn(p);
        }
    }

    /** На всякий случай: если игрок всё же погиб — вещи и опыт не выпадают. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent e) {
        if (!inSpawnWorld(e.getEntity())) return;
        e.setKeepInventory(true);
        e.setKeepLevel(true);
        e.setShouldDropExperience(false);
        e.getDrops().clear();
        e.setDroppedExp(0);
    }

    /** Упал в бездну — возвращаем на спавн. */
    @EventHandler(ignoreCancelled = true)
    public void onVoid(PlayerMoveEvent e) {
        Location t = e.getTo();
        if (t == null || !inSpawnWorld(e.getPlayer())) return;
        double voidY = t.getWorld().equals(spawnWorld())
                ? getConfig().getDouble("protection.void-y", t.getWorld().getMinHeight())
                : t.getWorld().getMinHeight() - 8;
        if (t.getY() < voidY) toSpawn(e.getPlayer());
    }

    private void toSpawn(Player p) {
        Location sp = p.getWorld().equals(guidesWorld()) ? guidesPoint() : spawnPoint();
        if (sp == null) return;
        p.setFallDistance(0f);
        p.setFireTicks(0);
        p.teleportAsync(sp).thenAccept(ok -> {
            if (ok) Bukkit.getScheduler().runTask(this, () -> p.setFallDistance(0f));
        });
    }

    /** Мгновенный вход: достаточно коснуться фиолетового блока портала или зайти в заданную зону. */
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (!getConfig().getBoolean("portal.instant", true)) return;
        Location f = e.getFrom();
        Location t = e.getTo();
        if (t == null || t.getWorld() == null) return;
        if (f.getBlockX() == t.getBlockX() && f.getBlockY() == t.getBlockY() && f.getBlockZ() == t.getBlockZ()) return;
        World sw = spawnWorld();
        if (sw == null || !t.getWorld().equals(sw)) return;
        Block b = t.getBlock();
        boolean hit = b.getType() == Material.NETHER_PORTAL
                || b.getRelative(0, 1, 0).getType() == Material.NETHER_PORTAL
                || inZone(t);
        if (hit) randomTeleport(e.getPlayer());
    }

    // ---------- Зоны (для рамок без фиолетовых блоков) ----------

    private void loadZones() {
        zones.clear();
        zoneWorlds.clear();
        for (String z : getConfig().getStringList("zones")) {
            String[] a = z.split(";");
            if (a.length != 7) continue;
            try {
                int[] v = new int[] {Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]),
                    Integer.parseInt(a[4]), Integer.parseInt(a[5]), Integer.parseInt(a[6])};
                zoneWorlds.add(a[0]);
                zones.add(v);
            } catch (NumberFormatException ex) {
                getLogger().warning("Неверная зона: " + z);
            }
        }
    }

    private boolean inZone(Location l) {
        String w = l.getWorld().getName();
        for (int i = 0; i < zones.size(); i++) {
            if (!zoneWorlds.get(i).equals(w)) continue;
            int[] z = zones.get(i);
            if (l.getBlockX() >= z[0] && l.getBlockX() <= z[3] && l.getBlockY() >= z[1] && l.getBlockY() <= z[4]
                    && l.getBlockZ() >= z[2] && l.getBlockZ() <= z[5]) return true;
        }
        return false;
    }

    private void zone(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) {
            s.sendMessage(m("&cТолько для игроков."));
            return;
        }
        String sub = a.length > 1 ? a[1].toLowerCase() : "";
        List<String> list = new ArrayList<>(getConfig().getStringList("zones"));
        if (sub.equals("add")) {
            int r = 1;
            if (a.length > 2) {
                try {
                    r = Math.max(0, Math.min(10, Integer.parseInt(a[2])));
                } catch (NumberFormatException ex) {
                    s.sendMessage(m("&cРадиус — число от 0 до 10."));
                    return;
                }
            }
            Location l = p.getLocation();
            list.add(l.getWorld().getName() + ";" + (l.getBlockX() - r) + ";" + (l.getBlockY() - 1) + ";"
                    + (l.getBlockZ() - r) + ";" + (l.getBlockX() + r) + ";" + (l.getBlockY() + 2) + ";"
                    + (l.getBlockZ() + r));
            getConfig().set("zones", list);
            saveConfig();
            loadZones();
            s.sendMessage(m("&aЗона портала добавлена (радиус " + r + "). Всего зон: " + list.size()));
        } else if (sub.equals("clear")) {
            getConfig().set("zones", new ArrayList<String>());
            saveConfig();
            loadZones();
            s.sendMessage(m("&aВсе зоны удалены."));
        } else if (sub.equals("list")) {
            s.sendMessage(m("&eЗон портала: &f" + list.size()));
            for (String z : list) s.sendMessage(m("&7 • " + z));
        } else {
            s.sendMessage(m("&eИспользуй: &f/rtp zone add [радиус] &7— встань внутрь рамки | &f/rtp zone list | /rtp zone clear"));
        }
    }

    /** Предметы и мобы не должны улетать из портала спавна в Незер. */
    @EventHandler(ignoreCancelled = true)
    public void onEntityPortal(EntityPortalEvent e) {
        World sw = spawnWorld();
        if (sw != null && e.getFrom().getWorld() != null && e.getFrom().getWorld().equals(sw)) e.setCancelled(true);
    }

    // ---------- Случайная телепортация ----------

    /** Личный регион игрока (центр) из KuzyaRegions или null. */
    private Location home(Player p) {
        if (!getConfig().getBoolean("portal.to-region", true)) return null;
        try {
            Plugin r = Bukkit.getPluginManager().getPlugin("KuzyaRegions");
            if (r == null || !r.isEnabled()) return null;
            Object o = r.getClass().getMethod("homeLocation", UUID.class).invoke(r, p.getUniqueId());
            return o instanceof Location l ? l : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    /** Безопасная точка у центра региона: если засыпано или лава — поднимаемся выше. */
    private Location safeHome(Location c) {
        World w = c.getWorld();
        int[][] offs = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}, {1, -1}, {-1, 1}, {2, 0}, {-2, 0}, {0, 2}, {0, -2}};
        int maxY = w.getMaxHeight() - 2;
        for (int[] o : offs) {
            int x = c.getBlockX() + o[0];
            int z = c.getBlockZ() + o[1];
            for (int y = c.getBlockY() + 1; y < maxY; y++) {
                Block feet = w.getBlockAt(x, y, z);
                Block head = w.getBlockAt(x, y + 1, z);
                Block below = w.getBlockAt(x, y - 1, z);
                if (!feet.isPassable() || feet.isLiquid() || UNSAFE.contains(feet.getType())) continue;
                if (!head.isPassable() || head.isLiquid() || UNSAFE.contains(head.getType())) continue;
                if (below.isPassable() || below.isLiquid() || UNSAFE.contains(below.getType())) continue;
                return new Location(w, x + 0.5, y, z + 0.5, rnd.nextFloat() * 360f, 0f);
            }
        }
        Block top = w.getHighestBlockAt(c.getBlockX(), c.getBlockZ(), HeightMap.MOTION_BLOCKING_NO_LEAVES);
        return top.getLocation().add(0.5, 1, 0.5);
    }

    private void goHome(Player p, Location c) {
        final World w = c.getWorld();
        w.getChunkAtAsync(c.getBlockX() >> 4, c.getBlockZ() >> 4).thenAccept(ch -> Bukkit.getScheduler().runTask(this, () -> {
            if (!p.isOnline()) return;
            Location l = safeHome(c);
            protectFall(p, 10);
            p.setFallDistance(0f);
            p.teleportAsync(l).thenAccept(ok -> {
                if (!ok) return;
                Bukkit.getScheduler().runTask(this, () -> {
                    p.setFallDistance(0f);
                    p.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
                    p.showTitle(Title.title(m("&a&lДомой!"), m("&7Ты в своём регионе")));
                });
            });
        }));
    }

    public void randomTeleport(Player p) {
        randomTeleport(p, true);
    }

    public void randomTeleport(Player p, boolean allowHome) {
        if (allowHome) {
            Location h = home(p);
            if (h != null && h.getWorld() != null) {
                long now0 = System.currentTimeMillis();
                long cd0 = getConfig().getLong("random-teleport.cooldown-seconds", 5) * 1000L;
                Long last0 = cooldown.get(p.getUniqueId());
                if (last0 != null && now0 - last0 < cd0) return;
                cooldown.put(p.getUniqueId(), now0);
                goHome(p, h);
                return;
            }
        }
        World tw = targetWorld();
        if (tw == null) {
            p.sendMessage(m("&cОсновной мир не найден. Сообщи администратору."));
            return;
        }
        long now = System.currentTimeMillis();
        long cd = getConfig().getLong("random-teleport.cooldown-seconds", 5) * 1000L;
        Long last = cooldown.get(p.getUniqueId());
        if (last != null && now - last < cd) return;
        cooldown.put(p.getUniqueId(), now);
        p.sendActionBar(m("&eИщу безопасное место..."));
        attempt(p, tw, 0);
    }

    private void attempt(Player p, World w, int n) {
        if (!p.isOnline()) return;
        int max = getConfig().getInt("random-teleport.max-attempts", 40);
        if (n >= max) {
            p.sendMessage(m("&cНе удалось найти безопасное место. Попробуй ещё раз."));
            cooldown.remove(p.getUniqueId());
            return;
        }
        int r = Math.max(1, getConfig().getInt("random-teleport.range", 500));
        final int x = getConfig().getInt("random-teleport.center-x", 0) + rnd.nextInt(r * 2 + 1) - r;
        final int z = getConfig().getInt("random-teleport.center-z", 0) + rnd.nextInt(r * 2 + 1) - r;
        w.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> Bukkit.getScheduler().runTask(this, () -> {
            Location l = safe(w, x, z);
            if (l == null) {
                attempt(p, w, n + 1);
                return;
            }
            p.teleportAsync(l).thenAccept(ok -> {
                if (!ok) return;
                Bukkit.getScheduler().runTask(this, () -> {
                    p.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
                    p.showTitle(Title.title(m("&a&lУдачи!"),
                            m("&7Ты в мире: &fX " + l.getBlockX() + " Z " + l.getBlockZ())));
                });
            });
        }));
    }

    /** Безопасная точка на поверхности или null. */
    private Location safe(World w, int x, int z) {
        Block top = w.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        Material t = top.getType();
        if (t.isAir() || top.isLiquid() || UNSAFE.contains(t)) return null;
        Block a1 = top.getRelative(0, 1, 0);
        Block a2 = top.getRelative(0, 2, 0);
        if (!a1.isPassable() || a1.isLiquid() || !a2.isPassable() || a2.isLiquid()) return null;
        Location l = top.getLocation().add(0.5, 1, 0.5);
        if (!w.getWorldBorder().isInside(l)) return null;
        l.setYaw(rnd.nextFloat() * 360f);
        return l;
    }

    // ---------- Команда /rtp [ник] ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        String cn = cmd.getName().toLowerCase();
        if (cn.equals("exit")) {
            if (!(s instanceof Player p)) {
                s.sendMessage(m("&cТолько для игроков."));
                return true;
            }
            if (!p.getWorld().equals(guidesWorld())) {
                p.sendMessage(m("&cЭта команда работает только в мире гайдов."));
                return true;
            }
            openExit(p);
            return true;
        }
        if (cn.equals("guides")) {
            guidesCommand(s, a);
            return true;
        }
        if (cn.equals("setguides")) {
            if (!s.hasPermission("kuzyaspawn.admin") || !(s instanceof Player p)) {
                s.sendMessage(m("&cУ тебя нет прав на это."));
                return true;
            }
            setGuidesPoint(p);
            return true;
        }
        if (cn.equals("spawn")) {
            if (!(s instanceof Player p)) {
                s.sendMessage(m("&cТолько для игроков."));
                return true;
            }
            Location sp = spawnPoint();
            if (sp == null) {
                s.sendMessage(m("&cСпавн не настроен. Админ: встань на место и напиши /setspawn"));
                return true;
            }
            p.teleportAsync(sp).thenAccept(ok -> {
                if (ok) Bukkit.getScheduler().runTask(this, () -> p.sendMessage(m("&aТы на спавне.")));
            });
            return true;
        }
        if (cn.equals("setspawn")) {
            if (!s.hasPermission("kuzyaspawn.admin")) {
                s.sendMessage(m("&cУ тебя нет прав на это."));
                return true;
            }
            if (!(s instanceof Player p)) {
                s.sendMessage(m("&cТолько для игроков."));
                return true;
            }
            Location l = p.getLocation();
            getConfig().set("spawn-point.world", l.getWorld().getName());
            getConfig().set("spawn-point.x", l.getX());
            getConfig().set("spawn-point.y", l.getY());
            getConfig().set("spawn-point.z", l.getZ());
            getConfig().set("spawn-point.yaw", (double) l.getYaw());
            getConfig().set("spawn-point.pitch", (double) l.getPitch());
            saveConfig();
            s.sendMessage(m("&aТочка спавна сохранена: мир &f" + l.getWorld().getName() + "&a, X " + l.getBlockX()
                    + " Y " + l.getBlockY() + " Z " + l.getBlockZ()));
            return true;
        }
        if (!s.hasPermission("kuzyaspawn.admin")) {
            s.sendMessage(m("&cУ тебя нет прав на это."));
            return true;
        }
        if (a.length > 0 && a[0].equalsIgnoreCase("zone")) {
            zone(s, a);
            return true;
        }
        Player t = a.length > 0 ? Bukkit.getPlayerExact(a[0]) : (s instanceof Player p ? p : null);
        if (t == null) {
            s.sendMessage(m("&cИгрок не найден. Использование: /rtp [ник]"));
            return true;
        }
        cooldown.remove(t.getUniqueId());
        randomTeleport(t, false);
        return true;
    }

    // ---------- Мир гайдов, NPC, /exit ----------

    private boolean isGuideNpc(org.bukkit.entity.Entity en) {
        return en.getPersistentDataContainer().has(guideKey, PersistentDataType.BYTE);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onNpcClick(PlayerInteractEntityEvent e) {
        if (!isGuideNpc(e.getRightClicked())) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        toGuides(e.getPlayer());
    }

    private void toGuides(Player p) {
        Location g = guidesPoint();
        if (g == null) {
            p.sendMessage(m("&cМир гайдов не настроен. Админ: встань на место в мире guides и напиши /setguides"));
            return;
        }
        p.teleportAsync(g).thenAccept(ok -> {
            if (ok) Bukkit.getScheduler().runTask(this, () -> p.sendMessage(m("&aТы в мире гайдов. Выйти: &f/exit")));
        });
    }

    /** В мире гайдов у всех есть полёт. */
    private void fixFlight(Player p) {
        if (p.getWorld().equals(guidesWorld())) {
            p.setAllowFlight(true);
        }
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        World gw = guidesWorld();
        if (gw == null) return;
        if (p.getWorld().equals(gw)) {
            p.setAllowFlight(true);
        } else if (e.getFrom().equals(gw)) {
            org.bukkit.GameMode gm = p.getGameMode();
            if (gm == org.bukkit.GameMode.SURVIVAL || gm == org.bukkit.GameMode.ADVENTURE) {
                p.setFlying(false);
                p.setAllowFlight(false);
                protectFall(p, 10);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoinGuides(PlayerJoinEvent e) {
        final Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (p.isOnline()) fixFlight(p);
        }, 5L);
    }

    private static final class ExitHolder implements InventoryHolder {
        Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private ItemStack icon(Material mat, String name, String... lore) {
        ItemStack i = new ItemStack(mat);
        ItemMeta mt = i.getItemMeta();
        mt.displayName(m(name).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        List<Component> l = new ArrayList<>();
        for (String x : lore) l.add(m(x).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        mt.lore(l);
        i.setItemMeta(mt);
        return i;
    }

    private void openExit(Player p) {
        ExitHolder h = new ExitHolder();
        Inventory inv = Bukkit.createInventory(h, 27, m("&8Выход из мира гайдов"));
        h.inv = inv;
        for (int i = 0; i < 27; i++) inv.setItem(i, icon(Material.GRAY_STAINED_GLASS_PANE, " "));
        inv.setItem(11, icon(Material.GRASS_BLOCK, "&aВ свой регион", "&7Телепорт к твоей базе.", "&7Если региона нет — как через портал", "&7в случайное место мира.", "", "&eКлик"));
        inv.setItem(15, icon(Material.COMPASS, "&bНа спавн", "&7Телепорт на главный спавн.", "", "&eКлик"));
        p.openInventory(inv);
    }

    @EventHandler
    public void onExitClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof ExitHolder)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() != e.getView().getTopInventory()) return;
        int s = e.getRawSlot();
        if (s == 11) {
            p.closeInventory();
            Location h = home(p);
            if (h == null || h.getWorld() == null) {
                p.sendMessage(m("&cУ вас нет региона. Отправляю как через портал — в случайное место мира."));
                cooldown.remove(p.getUniqueId());
                randomTeleport(p, false);
            } else {
                cooldown.remove(p.getUniqueId());
                randomTeleport(p, true);
            }
        } else if (s == 15) {
            p.closeInventory();
            Location sp = spawnPoint();
            if (sp != null) {
                p.teleportAsync(sp);
            }
        }
    }

    private void guidesCommand(CommandSender s, String[] a) {
        if (a.length == 0) {
            if (s instanceof Player p) toGuides(p);
            else s.sendMessage(m("&cТолько для игроков."));
            return;
        }
        if (!s.hasPermission("kuzyaspawn.admin")) {
            s.sendMessage(m("&cУ тебя нет прав на это."));
            return;
        }
        if (!(s instanceof Player p)) {
            s.sendMessage(m("&cТолько для игроков."));
            return;
        }
        if (a[0].equalsIgnoreCase("set")) {
            setGuidesPoint(p);
        } else if (a[0].equalsIgnoreCase("npc") && a.length > 1 && a[1].equalsIgnoreCase("create")) {
            Location loc = p.getLocation();
            Villager v = (Villager) p.getWorld().spawnEntity(loc, EntityType.VILLAGER);
            v.setAI(false);
            v.setInvulnerable(true);
            v.setSilent(true);
            v.setPersistent(true);
            v.setRemoveWhenFarAway(false);
            v.customName(m("&a&lГайды &7(клик)"));
            v.setCustomNameVisible(true);
            v.getPersistentDataContainer().set(guideKey, PersistentDataType.BYTE, (byte) 1);
            s.sendMessage(m("&aNPC гайдов создан. Клик по нему телепортирует в мир гайдов."));
        } else if (a[0].equalsIgnoreCase("npc") && a.length > 1 && a[1].equalsIgnoreCase("remove")) {
            org.bukkit.entity.Entity best = null;
            double bd = 25;
            for (org.bukkit.entity.Entity en : p.getNearbyEntities(5, 5, 5)) {
                if (!isGuideNpc(en)) continue;
                double d = en.getLocation().distanceSquared(p.getLocation());
                if (d < bd) {
                    bd = d;
                    best = en;
                }
            }
            if (best == null) s.sendMessage(m("&cРядом (до 5 блоков) нет NPC гайдов."));
            else {
                best.remove();
                s.sendMessage(m("&aNPC удалён."));
            }
        } else {
            s.sendMessage(m("&e/guides &7— в мир гайдов | &e/guides set &7— точка входа | &e/guides npc create|remove"));
        }
    }

    private void setGuidesPoint(Player p) {
        Location l = p.getLocation();
        getConfig().set("guides-point.world", l.getWorld().getName());
        getConfig().set("guides-point.x", l.getX());
        getConfig().set("guides-point.y", l.getY());
        getConfig().set("guides-point.z", l.getZ());
        getConfig().set("guides-point.yaw", (double) l.getYaw());
        getConfig().set("guides-point.pitch", (double) l.getPitch());
        saveConfig();
        p.sendMessage(m("&aТочка входа в мир гайдов сохранена."));
    }
}
