package ru.trapbuilder;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.io.IOException;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

public class TrapBuilder extends JavaPlugin implements Listener, TabExecutor {

    private static final int MAX_BLOCKS = 20000;
    private NamespacedKey wandKey;
    private NamespacedKey trapKey;
    private final Map<UUID, Location> pos1 = new HashMap<>();
    private final Map<UUID, Location> pos2 = new HashMap<>();
    private final Map<UUID, List<BlockState>> history = new HashMap<>();
    private static class ActiveTrap {
        UUID owner;
        String name;
        long end;
        List<BlockState> backup;
    }
    private final List<ActiveTrap> activeTraps = new ArrayList<>();
    private File templatesFile;
    private YamlConfiguration templates;

    @Override
    public void onEnable() {
        wandKey = new NamespacedKey(this, "wand");
        trapKey = new NamespacedKey(this, "trap");
        getConfig().addDefault("timer", 45);
        getConfig().options().copyDefaults(true);
        saveConfig();
        startTrapTicker();
        getDataFolder().mkdirs();
        templatesFile = new File(getDataFolder(), "templates.yml");
        templates = YamlConfiguration.loadConfiguration(templatesFile);
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("trap")).setExecutor(this);
        Objects.requireNonNull(getCommand("trap")).setTabCompleter(this);
        getLogger().info("TrapBuilder включён!");
    }

    @Override
    public void onDisable() {
        for (ActiveTrap t : activeTraps) for (BlockState st : t.backup) st.update(true, false);
        activeTraps.clear();
        getLogger().info("TrapBuilder выключен.");
    }

    private void msg(CommandSender s, String text, NamedTextColor color) {
        s.sendMessage(Component.text("[Ловушка] ", NamedTextColor.GOLD)
                .append(Component.text(text, color)));
    }

    private ItemStack createWand() {
        ItemStack item = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Жезл ловушек", NamedTextColor.GOLD)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                Component.text("ЛКМ по блоку — позиция 1", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("ПКМ по блоку — позиция 2", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)));
        meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isWand(ItemStack item) {
        if (item == null || item.getType() != Material.BLAZE_ROD || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(wandKey, PersistentDataType.BYTE);
    }

    // Ловушка ставится там, где стоит игрок: по центру на его координатах, нижний слой — на уровне его ног
    private Location originUnderPlayer(Player p, String name) {
        int sx = 1, sy = 1, sz = 1;
        String size = templates.getString(name.toLowerCase() + ".size", "1x1x1");
        try {
            String[] parts = size.split("x");
            sx = Integer.parseInt(parts[0]);
            sy = Integer.parseInt(parts[1]);
            sz = Integer.parseInt(parts[2]);
        } catch (Exception ignored) {
        }
        Location loc = p.getLocation();
        int ox = loc.getBlockX() - sx / 2;
        int oz = loc.getBlockZ() - sz / 2;
        int oy = loc.getBlockY();
        return new Location(loc.getWorld(), ox, oy, oz);
    }

    private ItemStack createTrapItem(String name, int amount) {
        ItemStack item = new ItemStack(Material.NETHERITE_SCRAP, amount);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Ловушка: " + name, NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                Component.text("ПКМ — мгновенно поставить ловушку там, где стоишь", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Предмет расходуется при установке", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false)));
        meta.getPersistentDataContainer().set(trapKey, PersistentDataType.STRING, name);
        item.setItemMeta(meta);
        return item;
    }

    private String getTrapName(ItemStack item) {
        if (item == null || item.getType() != Material.NETHERITE_SCRAP || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(trapKey, PersistentDataType.STRING);
    }

    private String fmt(Location l) {
        return l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ();
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        ItemStack inHand = p.getInventory().getItemInMainHand();

        String trapName = getTrapName(inHand);
        if (trapName != null) {
            if (e.getAction() == Action.RIGHT_CLICK_BLOCK || e.getAction() == Action.RIGHT_CLICK_AIR) {
                e.setCancelled(true);
                Location origin = originUnderPlayer(p, trapName);
                if (pasteAt(p, trapName, origin) && p.getGameMode() != org.bukkit.GameMode.CREATIVE) {
                    inHand.setAmount(inHand.getAmount() - 1);
                }
            }
            return;
        }

        if (!isWand(inHand)) return;
        if (e.getClickedBlock() == null) return;
        if (!p.hasPermission("trapbuilder.use")) return;

        Action a = e.getAction();
        Location loc = e.getClickedBlock().getLocation();
        if (a == Action.LEFT_CLICK_BLOCK) {
            e.setCancelled(true);
            pos1.put(p.getUniqueId(), loc);
            msg(p, "Позиция 1 установлена: " + fmt(loc), NamedTextColor.GREEN);
        } else if (a == Action.RIGHT_CLICK_BLOCK) {
            e.setCancelled(true);
            pos2.put(p.getUniqueId(), loc);
            msg(p, "Позиция 2 установлена: " + fmt(loc), NamedTextColor.AQUA);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        pos1.remove(id);
        pos2.remove(id);
        history.remove(id);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            msg(sender, "Эта команда доступна только игрокам.", NamedTextColor.RED);
            return true;
        }
        if (!p.hasPermission("trapbuilder.use")) {
            msg(p, "У вас нет прав для использования этой команды.", NamedTextColor.RED);
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            help(p);
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "wand" -> {
                p.getInventory().addItem(createWand());
                msg(p, "Вы получили Жезл ловушек! ЛКМ — позиция 1, ПКМ — позиция 2.", NamedTextColor.GREEN);
            }
            case "pos1" -> {
                pos1.put(p.getUniqueId(), p.getLocation().getBlock().getLocation());
                msg(p, "Позиция 1 установлена: " + fmt(pos1.get(p.getUniqueId())), NamedTextColor.GREEN);
            }
            case "pos2" -> {
                pos2.put(p.getUniqueId(), p.getLocation().getBlock().getLocation());
                msg(p, "Позиция 2 установлена: " + fmt(pos2.get(p.getUniqueId())), NamedTextColor.AQUA);
            }
            case "create" -> create(p, args);
            case "save" -> saveTemplate(p, args);
            case "delete" -> deleteTemplate(p, args);
            case "list" -> listTemplates(p);
            case "give" -> giveTrap(p, args);
            case "timer" -> timerCommand(p, args);
            case "undo" -> undo(p);
            default -> help(p);
        }
        return true;
    }

    private void help(Player p) {
        msg(p, "Команды конструктора ловушек:", NamedTextColor.YELLOW);
        p.sendMessage(Component.text("/trap wand — получить жезл выделения", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap pos1 | pos2 — задать позицию на своих координатах", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap create <яма|клетка|паутина|лава> — создать ловушку", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap save <название> — сохранить выделенную постройку как свою ловушку", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap create <название> — поставить свою ловушку (смотри на блок, куда ставить)", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap give <название> [игрок] [кол-во] — выдать ловушку предметом", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap timer [название] <секунды> — через сколько секунд ловушка исчезнет (0 = не исчезает)", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap list — список своих ловушек", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap delete <название> — удалить свою ловушку", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/trap undo — отменить последнюю ловушку", NamedTextColor.GRAY));
    }

    private void create(Player p, String[] args) {
        if (args.length < 2) {
            msg(p, "Укажите тип (яма, клетка, паутина, лава) или название своей ловушки.", NamedTextColor.RED);
            return;
        }
        String typeCheck = args[1].toLowerCase();
        if (!List.of("яма", "yama", "pit", "лава", "lava", "паутина", "web", "клетка", "cage").contains(typeCheck)) {
            boolean exists = templates.contains(typeCheck + ".blocks");
            boolean selected = pos1.containsKey(p.getUniqueId()) && pos2.containsKey(p.getUniqueId());
            if (!exists && selected) {
                // Такой ловушки ещё нет, но область выделена — сохраняем автоматически
                saveTemplate(p, new String[]{"save", args[1]});
                msg(p, "Теперь получите её предметом: /trap give " + typeCheck, NamedTextColor.YELLOW);
            } else {
                pasteTemplate(p, args[1]);
            }
            return;
        }
        Location a = pos1.get(p.getUniqueId());
        Location b = pos2.get(p.getUniqueId());
        if (a == null || b == null) {
            msg(p, "Сначала выделите две позиции (жезлом или /trap pos1 и /trap pos2).", NamedTextColor.RED);
            return;
        }
        if (!Objects.equals(a.getWorld(), b.getWorld())) {
            msg(p, "Позиции находятся в разных мирах!", NamedTextColor.RED);
            return;
        }

        int minX = Math.min(a.getBlockX(), b.getBlockX()), maxX = Math.max(a.getBlockX(), b.getBlockX());
        int minY = Math.min(a.getBlockY(), b.getBlockY()), maxY = Math.max(a.getBlockY(), b.getBlockY());
        int minZ = Math.min(a.getBlockZ(), b.getBlockZ()), maxZ = Math.max(a.getBlockZ(), b.getBlockZ());
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        if (volume > MAX_BLOCKS) {
            msg(p, "Область слишком большая (" + volume + "). Максимум: " + MAX_BLOCKS + " блоков.", NamedTextColor.RED);
            return;
        }

        String type = args[1].toLowerCase();
        if (!List.of("яма", "yama", "pit", "лава", "lava", "паутина", "web", "клетка", "cage").contains(type)) {
            pasteTemplate(p, args[1]);
            return;
        }
        List<BlockState> backup = new ArrayList<>();
        int changed = 0;

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    Block block = a.getWorld().getBlockAt(x, y, z);
                    boolean wall = x == minX || x == maxX || z == minZ || z == maxZ;
                    boolean bottom = y == minY;
                    boolean top = y == maxY;
                    Material m = switch (type) {
                        case "яма", "yama", "pit" -> bottom ? Material.LAVA : Material.AIR;
                        case "лава", "lava" -> Material.LAVA;
                        case "паутина", "web" -> Material.COBWEB;
                        case "клетка", "cage" -> (wall || top || bottom) ? Material.IRON_BARS : Material.AIR;
                        default -> null;
                    };
                    if (m == null) {
                        msg(p, "Неизвестный тип ловушки. Доступно: яма, клетка, паутина, лава.", NamedTextColor.RED);
                        return;
                    }
                    backup.add(block.getState());
                    block.setType(m, false);
                    changed++;
                }
            }
        }

        history.put(p.getUniqueId(), backup);
        registerTrap(p, type, backup);
        msg(p, "Ловушка «" + type + "» создана! Изменено блоков: " + changed + ". Отмена: /trap undo", NamedTextColor.GREEN);
    }

    private void saveTemplate(Player p, String[] args) {
        if (args.length < 2) {
            msg(p, "Укажите название: /trap save <название>", NamedTextColor.RED);
            return;
        }
        Location a = pos1.get(p.getUniqueId());
        Location b = pos2.get(p.getUniqueId());
        if (a == null || b == null) {
            msg(p, "Сначала выделите постройку двумя позициями.", NamedTextColor.RED);
            return;
        }
        if (!Objects.equals(a.getWorld(), b.getWorld())) {
            msg(p, "Позиции находятся в разных мирах!", NamedTextColor.RED);
            return;
        }
        int minX = Math.min(a.getBlockX(), b.getBlockX()), maxX = Math.max(a.getBlockX(), b.getBlockX());
        int minY = Math.min(a.getBlockY(), b.getBlockY()), maxY = Math.max(a.getBlockY(), b.getBlockY());
        int minZ = Math.min(a.getBlockZ(), b.getBlockZ()), maxZ = Math.max(a.getBlockZ(), b.getBlockZ());
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        if (volume > MAX_BLOCKS) {
            msg(p, "Постройка слишком большая (" + volume + "). Максимум: " + MAX_BLOCKS + " блоков.", NamedTextColor.RED);
            return;
        }
        String name = args[1].toLowerCase();
        List<String> blocks = new ArrayList<>();
        for (int x = minX; x <= maxX; x++)
            for (int y = minY; y <= maxY; y++)
                for (int z = minZ; z <= maxZ; z++) {
                    Block bl = a.getWorld().getBlockAt(x, y, z);
                    blocks.add((x - minX) + ";" + (y - minY) + ";" + (z - minZ) + ";" + bl.getBlockData().getAsString());
                }
        templates.set(name + ".blocks", blocks);
        templates.set(name + ".size", (maxX - minX + 1) + "x" + (maxY - minY + 1) + "x" + (maxZ - minZ + 1));
        saveTemplatesFile();
        msg(p, "Ловушка «" + name + "» сохранена (" + templates.getString(name + ".size") + ", блоков: " + blocks.size()
                + "). Поставить: /trap create " + name, NamedTextColor.GREEN);
    }

    private void pasteTemplate(Player p, String rawName) {
        Block target = p.getTargetBlockExact(50);
        Location origin = (target != null) ? target.getLocation().add(0, 1, 0) : p.getLocation().getBlock().getLocation();
        pasteAt(p, rawName, origin);
    }

    private boolean pasteAt(Player p, String rawName, Location origin) {
        String name = rawName.toLowerCase();
        List<String> blocks = templates.getStringList(name + ".blocks");
        if (blocks.isEmpty()) {
            msg(p, "Ловушка «" + name + "» не найдена. Возможно, её удалили.", NamedTextColor.RED);
            return false;
        }
        List<BlockState> backup = new ArrayList<>();
        int changed = 0;
        for (String line : blocks) {
            String[] parts = line.split(";", 4);
            try {
                int dx = Integer.parseInt(parts[0]);
                int dy = Integer.parseInt(parts[1]);
                int dz = Integer.parseInt(parts[2]);
                Block bl = origin.getWorld().getBlockAt(origin.getBlockX() + dx, origin.getBlockY() + dy, origin.getBlockZ() + dz);
                backup.add(bl.getState());
                bl.setBlockData(Bukkit.createBlockData(parts[3]), false);
                changed++;
            } catch (Exception ex) {
                getLogger().warning("Ошибка в блоке ловушки " + name + ": " + line);
            }
        }
        history.put(p.getUniqueId(), backup);
        registerTrap(p, name, backup);
        msg(p, "Ловушка «" + name + "» поставлена! Блоков: " + changed + ". Отмена: /trap undo", NamedTextColor.GREEN);
        return true;
    }

    private void giveTrap(Player p, String[] args) {
        if (args.length < 2) {
            msg(p, "Использование: /trap give <название> [игрок] [количество]", NamedTextColor.RED);
            return;
        }
        String name = args[1].toLowerCase();
        if (!templates.contains(name + ".blocks")) {
            msg(p, "Ловушка «" + name + "» не найдена. Список: /trap list", NamedTextColor.RED);
            return;
        }
        Player target = p;
        int amount = 1;
        if (args.length >= 3) {
            target = Bukkit.getPlayerExact(args[2]);
            if (target == null) {
                msg(p, "Игрок «" + args[2] + "» не найден (он должен быть онлайн).", NamedTextColor.RED);
                return;
            }
        }
        if (args.length >= 4) {
            try {
                amount = Integer.parseInt(args[3]);
            } catch (NumberFormatException ex) {
                msg(p, "Количество должно быть числом.", NamedTextColor.RED);
                return;
            }
            if (amount < 1 || amount > 64) {
                msg(p, "Количество: от 1 до 64.", NamedTextColor.RED);
                return;
            }
        }
        Map<Integer, ItemStack> left = target.getInventory().addItem(createTrapItem(name, amount));
        for (ItemStack rest : left.values()) target.getWorld().dropItemNaturally(target.getLocation(), rest);
        msg(p, "Выдано: «Ловушка: " + name + "» x" + amount + " игроку " + target.getName(), NamedTextColor.GREEN);
        if (target != p) msg(target, "Вы получили «Ловушка: " + name + "» x" + amount + ". ПКМ по блоку — поставить.", NamedTextColor.GREEN);
    }

    private void deleteTemplate(Player p, String[] args) {
        if (args.length < 2) {
            msg(p, "Укажите название: /trap delete <название>", NamedTextColor.RED);
            return;
        }
        String name = args[1].toLowerCase();
        if (!templates.contains(name)) {
            msg(p, "Ловушка «" + name + "» не найдена.", NamedTextColor.RED);
            return;
        }
        templates.set(name, null);
        saveTemplatesFile();
        msg(p, "Ловушка «" + name + "» удалена.", NamedTextColor.YELLOW);
    }

    private void listTemplates(Player p) {
        Set<String> names = templates.getKeys(false);
        if (names.isEmpty()) {
            msg(p, "У вас пока нет своих ловушек. Сохраните: /trap save <название>", NamedTextColor.YELLOW);
            return;
        }
        msg(p, "Свои ловушки:", NamedTextColor.YELLOW);
        for (String n : names)
            p.sendMessage(Component.text(" • " + n + " (" + templates.getString(n + ".size") + ")", NamedTextColor.GRAY));
    }

    private int getTrapSeconds(String trapName) {
        String key = "timers." + trapName.toLowerCase();
        if (getConfig().contains(key)) return getConfig().getInt(key);
        return getConfig().getInt("timer", 45);
    }

    private void registerTrap(Player p, String name, List<BlockState> backup) {
        int sec = getTrapSeconds(name);
        if (sec <= 0) return;
        ActiveTrap t = new ActiveTrap();
        t.owner = p.getUniqueId();
        t.name = name;
        t.end = System.currentTimeMillis() + sec * 1000L;
        t.backup = backup;
        activeTraps.add(t);
    }

    private void startTrapTicker() {
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            long now = System.currentTimeMillis();
            Map<UUID, ActiveTrap> soonest = new HashMap<>();
            Iterator<ActiveTrap> it = activeTraps.iterator();
            while (it.hasNext()) {
                ActiveTrap t = it.next();
                if (t.end <= now) {
                    for (BlockState st : t.backup) st.update(true, false);
                    it.remove();
                    Player owner = Bukkit.getPlayer(t.owner);
                    if (owner != null)
                        owner.sendActionBar(Component.text("✘ Ловушка «" + t.name + "» исчезла", NamedTextColor.RED));
                } else {
                    ActiveTrap cur = soonest.get(t.owner);
                    if (cur == null || t.end < cur.end) soonest.put(t.owner, t);
                }
            }
            for (Map.Entry<UUID, ActiveTrap> en : soonest.entrySet()) {
                Player pl = Bukkit.getPlayer(en.getKey());
                if (pl == null) continue;
                long sec = (en.getValue().end - now + 999) / 1000;
                pl.sendActionBar(Component.text("⏳ Ловушка «" + en.getValue().name + "» исчезнет через ", NamedTextColor.GOLD)
                        .append(Component.text(sec + " сек", NamedTextColor.YELLOW)));
            }
        }, 4L, 4L);
    }

    private void timerCommand(Player p, String[] args) {
        if (args.length == 1) {
            msg(p, "Ловушка исчезает через (по умолчанию): " + getConfig().getInt("timer", 45) + " сек.", NamedTextColor.YELLOW);
            ConfigurationSection sec = getConfig().getConfigurationSection("timers");
            if (sec != null)
                for (String k : sec.getKeys(false))
                    p.sendMessage(Component.text(" • " + k + ": " + sec.getInt(k) + " сек", NamedTextColor.GRAY));
            p.sendMessage(Component.text("Изменить: /trap timer <сек> или /trap timer <название> <сек>", NamedTextColor.GRAY));
            return;
        }
        try {
            if (args.length == 2) {
                int v = Integer.parseInt(args[1]);
                if (v < 0 || v > 3600) throw new NumberFormatException();
                getConfig().set("timer", v);
                saveConfig();
                msg(p, "Ловушка будет исчезать через " + v + " сек. (по умолчанию).", NamedTextColor.GREEN);
            } else {
                String name = args[1].toLowerCase();
                if (!templates.contains(name + ".blocks")) {
                    msg(p, "Ловушка «" + name + "» не найдена. Список: /trap list", NamedTextColor.RED);
                    return;
                }
                int v = Integer.parseInt(args[2]);
                if (v < 0 || v > 3600) throw new NumberFormatException();
                getConfig().set("timers." + name, v);
                saveConfig();
                msg(p, "Ловушка «" + name + "» будет исчезать через " + v + " сек.", NamedTextColor.GREEN);
            }
        } catch (NumberFormatException ex) {
            msg(p, "Секунды — число от 0 до 3600.", NamedTextColor.RED);
        }
    }

    private void saveTemplatesFile() {
        try {
            templates.save(templatesFile);
        } catch (IOException e) {
            getLogger().severe("Не удалось сохранить templates.yml: " + e.getMessage());
        }
    }

    private void undo(Player p) {
        List<BlockState> backup = history.remove(p.getUniqueId());
        if (backup == null) {
            msg(p, "Нечего отменять.", NamedTextColor.RED);
            return;
        }
        activeTraps.removeIf(t -> t.backup == backup);
        for (BlockState s : backup) s.update(true, false);
        msg(p, "Последняя ловушка отменена. Восстановлено блоков: " + backup.size(), NamedTextColor.YELLOW);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) return filter(List.of("wand", "pos1", "pos2", "create", "save", "delete", "list", "give", "timer", "undo", "help"), args[0]);
        if (args.length == 2 && args[0].equalsIgnoreCase("create")) {
            List<String> all = new ArrayList<>(List.of("яма", "клетка", "паутина", "лава"));
            all.addAll(templates.getKeys(false));
            return filter(all, args[1]);
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("delete") || args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("timer")))
            return filter(new ArrayList<>(templates.getKeys(false)), args[1]);
        if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            List<String> names = new ArrayList<>();
            for (Player pl : Bukkit.getOnlinePlayers()) names.add(pl.getName());
            return filter(names, args[2]);
        }
        return List.of();
    }

    private List<String> filter(List<String> list, String prefix) {
        List<String> r = new ArrayList<>();
        for (String s : list) if (s.toLowerCase().startsWith(prefix.toLowerCase())) r.add(s);
        return r;
    }
}
