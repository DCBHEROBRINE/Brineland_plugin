package me.brineland;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Predicate;

/**
 * Built-in shopkeepers (/shopkeeper). Data lives in shops.yml.
 * Trades are item-for-item (no money system). Menu rows: 1 = item sold, 2 = price, 3 = stock.
 */
public class Shops implements CommandExecutor, TabCompleter, Listener {

    static class Trade {
        ItemStack result, price;
        int stock;
        String cmd;
    }

    static class Shop {
        int id;
        UUID owner; // null = admin shop (unlimited stock)
        String ownerName = "Admin";
        Location loc;
        EntityType type = EntityType.VILLAGER;
        UUID entity;
        int npc = -1;
        String perm;
        boolean hire;
        Trade[] trades = new Trade[9];
    }

    static class H implements InventoryHolder {
        int shop;
        boolean edit;
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    static final Set<String> CONSOLE_OK = Set.of("list", "reload", "give", "givecurrency");

    final JavaPlugin pl;
    final Npcs npcs;
    final File file;
    final NamespacedKey KEY, EGG;
    YamlConfiguration cfg;
    final Map<Integer, Shop> shops = new HashMap<>();
    final Map<UUID, List<ItemStack>> pending = new HashMap<>();
    List<String> history = new ArrayList<>();
    ItemStack currency = new ItemStack(Material.EMERALD);
    int expireDays = 30, maxShops = 3, hireCost = 5;

    public Shops(JavaPlugin pl, Npcs npcs) {
        this.pl = pl;
        this.npcs = npcs;
        KEY = new NamespacedKey(pl, "shop");
        EGG = new NamespacedKey(pl, "shop_egg");
        pl.getDataFolder().mkdirs();
        file = new File(pl.getDataFolder(), "shops.yml");
        load();
        Bukkit.getPluginManager().registerEvents(this, pl);
        pl.getCommand("shopkeeper").setExecutor(this);
        pl.getCommand("shopkeeper").setTabCompleter(this);
        Bukkit.getScheduler().runTask(pl, this::spawnAll);
        Bukkit.getScheduler().runTaskTimer(pl, this::expire, 1200, 72000);
    }

    // ------------------------------------------------------------ helpers
    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    String nm(ItemStack i) {
        ItemMeta m = i.getItemMeta();
        if (m != null && m.hasDisplayName()) return m.getDisplayName();
        return i.getType().name().toLowerCase().replace('_', ' ');
    }

    boolean ok(Trade t) {
        return t != null && t.result != null && t.price != null;
    }

    ItemStack named(Material m, String name) {
        ItemStack it = new ItemStack(m);
        ItemMeta im = it.getItemMeta();
        im.setDisplayName(name);
        it.setItemMeta(im);
        return it;
    }

    ItemStack lore(ItemStack it, String... lines) {
        ItemMeta m = it.getItemMeta();
        List<String> l = m.hasLore() ? new ArrayList<>(m.getLore()) : new ArrayList<>();
        for (String x : lines) l.add(ChatColor.GRAY + x);
        m.setLore(l);
        it.setItemMeta(m);
        return it;
    }

    void give(Player p, ItemStack it) {
        p.getInventory().addItem(it).values().forEach(r -> p.getWorld().dropItemNaturally(p.getLocation(), r));
    }

    void giveStacks(Player p, ItemStack it, int total) {
        while (total > 0) {
            ItemStack c = it.clone();
            int n = Math.min(total, c.getMaxStackSize());
            c.setAmount(n);
            total -= n;
            give(p, c);
        }
    }

    void giveOwner(UUID u, ItemStack it) {
        if (u == null) return;
        Player o = Bukkit.getPlayer(u);
        if (o != null) {
            give(o, it);
            say(o, "You received " + it.getAmount() + "x " + nm(it) + " from your shop.");
        } else pending.computeIfAbsent(u, k -> new ArrayList<>()).add(it);
    }

    void refundTo(UUID u, ItemStack it, int total) {
        while (total > 0) {
            ItemStack c = it.clone();
            int n = Math.min(total, c.getMaxStackSize());
            c.setAmount(n);
            total -= n;
            giveOwner(u, c);
        }
    }

    boolean canManage(Player p, Shop s) {
        return p.hasPermission("brineland.admin") || (s.owner != null && s.owner.equals(p.getUniqueId()));
    }

    String desc(Shop s) {
        Location l = s.loc;
        return ChatColor.GRAY + "#" + s.id + " " + ChatColor.WHITE + (s.owner == null ? "Admin" : s.ownerName)
                + ChatColor.GRAY + " " + l.getWorld().getName() + " " + l.getBlockX() + "," + l.getBlockY() + ","
                + l.getBlockZ() + (s.npc >= 0 ? " (NPC #" + s.npc + ")" : "");
    }

    Shop forNpc(int npcId) {
        for (Shop s : shops.values()) if (s.npc == npcId) return s;
        return null;
    }

    Shop get(String id) {
        try {
            return shops.get(Integer.parseInt(id.replace("#", "")));
        } catch (Exception e) {
            return null;
        }
    }

    Shop target(Player p) {
        RayTraceResult r = p.getWorld().rayTraceEntities(p.getEyeLocation(), p.getEyeLocation().getDirection(), 8, 0.5,
                en -> en != p && (en.getPersistentDataContainer().has(KEY, PersistentDataType.INTEGER)
                        || en.getPersistentDataContainer().has(npcs.KEY, PersistentDataType.INTEGER)));
        if (r == null || r.getHitEntity() == null) return null;
        Entity e = r.getHitEntity();
        Integer id = e.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
        if (id != null) return shops.get(id);
        Integer nid = e.getPersistentDataContainer().get(npcs.KEY, PersistentDataType.INTEGER);
        return nid == null ? null : forNpc(nid);
    }

    Location lookLoc(Player p) {
        Block b = p.getTargetBlockExact(10);
        Location l = b == null ? p.getLocation() : b.getLocation().add(0.5, 1, 0.5);
        l.setYaw(p.getLocation().getYaw() + 180);
        l.setPitch(0);
        return l;
    }

    // ------------------------------------------------------------ storage
    void load() {
        cfg = YamlConfiguration.loadConfiguration(file);
        shops.clear();
        pending.clear();
        history = new ArrayList<>(cfg.getStringList("history"));
        ItemStack c = cfg.getItemStack("currency");
        currency = c == null ? new ItemStack(Material.EMERALD) : c;
        expireDays = cfg.getInt("settings.expire-days", 30);
        maxShops = cfg.getInt("settings.max-shops", 3);
        hireCost = cfg.getInt("settings.hire-cost", 5);
        ConfigurationSection ps = cfg.getConfigurationSection("pending");
        if (ps != null) for (String k : ps.getKeys(false)) {
            List<ItemStack> l = new ArrayList<>();
            for (Object o : cfg.getList("pending." + k, new ArrayList<>())) if (o instanceof ItemStack) l.add((ItemStack) o);
            pending.put(UUID.fromString(k), l);
        }
        ConfigurationSection s = cfg.getConfigurationSection("shops");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            try {
                String b = "shops." + k + ".";
                Shop sh = new Shop();
                sh.id = Integer.parseInt(k);
                String o = cfg.getString(b + "owner");
                sh.owner = o == null ? null : UUID.fromString(o);
                sh.ownerName = cfg.getString(b + "ownername", "Admin");
                sh.loc = (Location) cfg.get(b + "loc");
                sh.type = EntityType.valueOf(cfg.getString(b + "type", "VILLAGER"));
                String u = cfg.getString(b + "entity");
                sh.entity = u == null ? null : UUID.fromString(u);
                sh.npc = cfg.getInt(b + "npc", -1);
                sh.perm = cfg.getString(b + "perm");
                sh.hire = cfg.getBoolean(b + "hire");
                for (int i = 0; i < 9; i++) {
                    String t = b + "trades." + i + ".";
                    if (!cfg.contains(t + "result")) continue;
                    Trade tr = new Trade();
                    tr.result = cfg.getItemStack(t + "result");
                    tr.price = cfg.getItemStack(t + "price");
                    tr.stock = cfg.getInt(t + "stock");
                    tr.cmd = cfg.getString(t + "cmd");
                    sh.trades[i] = tr;
                }
                if (sh.loc != null) shops.put(sh.id, sh);
            } catch (Exception ex) {
                pl.getLogger().warning("Skipping broken shop entry '" + k + "' in shops.yml");
            }
        }
    }

    void save() {
        cfg.set("shops", null);
        for (Shop sh : shops.values()) {
            String b = "shops." + sh.id + ".";
            cfg.set(b + "owner", sh.owner == null ? null : sh.owner.toString());
            cfg.set(b + "ownername", sh.ownerName);
            cfg.set(b + "loc", sh.loc);
            cfg.set(b + "type", sh.type.name());
            cfg.set(b + "entity", sh.entity == null ? null : sh.entity.toString());
            cfg.set(b + "npc", sh.npc);
            cfg.set(b + "perm", sh.perm);
            cfg.set(b + "hire", sh.hire);
            for (int i = 0; i < 9; i++) {
                Trade t = sh.trades[i];
                if (t == null) continue;
                String p = b + "trades." + i + ".";
                cfg.set(p + "result", t.result);
                cfg.set(p + "price", t.price);
                cfg.set(p + "stock", t.stock);
                cfg.set(p + "cmd", t.cmd);
            }
        }
        cfg.set("pending", null);
        for (Map.Entry<UUID, List<ItemStack>> en : pending.entrySet())
            if (!en.getValue().isEmpty()) cfg.set("pending." + en.getKey(), en.getValue());
        cfg.set("history", history);
        cfg.set("currency", currency);
        cfg.set("settings.expire-days", expireDays);
        cfg.set("settings.max-shops", maxShops);
        cfg.set("settings.hire-cost", hireCost);
        try {
            cfg.save(file);
        } catch (IOException e) {
            pl.getLogger().warning("Could not save shops.yml: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ entities
    Entity find(Shop sh) {
        if (sh.entity == null || sh.loc.getWorld() == null) return null;
        sh.loc.getChunk().load();
        return Bukkit.getEntity(sh.entity);
    }

    void style(Shop sh, Entity e) {
        e.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, sh.id);
        e.setCustomName(ChatColor.GREEN + (sh.owner == null ? "Shop" : sh.ownerName + "'s Shop"));
        e.setCustomNameVisible(true);
        e.setInvulnerable(true);
        e.setSilent(true);
        e.setPersistent(true);
        if (e instanceof LivingEntity le) {
            le.setAI(false);
            le.setRemoveWhenFarAway(false);
            le.setCollidable(false);
        }
    }

    void spawn(Shop sh) {
        if (sh.npc >= 0 || sh.loc.getWorld() == null) return;
        Entity old = find(sh);
        if (old != null) old.remove();
        Entity e = sh.loc.getWorld().spawnEntity(sh.loc, sh.type);
        sh.entity = e.getUniqueId();
        style(sh, e);
    }

    void spawnAll() {
        for (Shop sh : shops.values()) {
            if (sh.npc >= 0) continue;
            Entity e = find(sh);
            if (e == null || e.isDead()) spawn(sh);
            else style(sh, e);
        }
        // remove ghost shopkeeper entities that no longer match a saved shop
        for (World w : Bukkit.getWorlds())
            for (Entity e : w.getEntities()) {
                Integer id = e.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
                if (id == null) continue;
                Shop sh = shops.get(id);
                if (sh == null || !e.getUniqueId().equals(sh.entity)) e.remove();
            }
        save();
    }

    Shop create(Player p, Location loc, EntityType t, boolean admin, int npc) {
        Shop sh = new Shop();
        int id = 1;
        while (shops.containsKey(id)) id++;
        sh.id = id;
        sh.owner = admin ? null : p.getUniqueId();
        sh.ownerName = admin ? "Admin" : p.getName();
        sh.loc = loc;
        sh.type = t;
        sh.npc = npc;
        shops.put(id, sh);
        spawn(sh);
        save();
        return sh;
    }

    void remove(Shop sh) {
        Entity e = find(sh);
        if (e != null) e.remove();
        if (sh.owner != null)
            for (Trade t : sh.trades)
                if (t != null && t.result != null && t.stock > 0) refundTo(sh.owner, t.result, t.stock);
        shops.remove(sh.id);
        save();
    }

    void removeLinked(int npcId) {
        for (Shop s : new ArrayList<>(shops.values())) if (s.npc == npcId) remove(s);
    }

    void expire() {
        if (expireDays <= 0) return;
        long limit = expireDays * 86400000L;
        for (Shop s : new ArrayList<>(shops.values())) {
            if (s.owner == null) continue;
            OfflinePlayer o = Bukkit.getOfflinePlayer(s.owner);
            if (o.isOnline()) continue;
            if (System.currentTimeMillis() - o.getLastPlayed() > limit) {
                remove(s);
                pl.getLogger().info("Removed expired shop #" + s.id + " (stock returned to the owner's pending items)");
            }
        }
    }

    // ------------------------------------------------------------ menus
    boolean openForNpc(int npcId, Player p) {
        Shop s = forNpc(npcId);
        if (s == null) return false;
        interact(p, s);
        return true;
    }

    void interact(Player p, Shop s) {
        boolean own = s.owner != null && s.owner.equals(p.getUniqueId());
        if (p.isSneaking() && s.hire && !own) hire(p, s);
        else if (p.isSneaking() && (own || p.hasPermission("brineland.admin"))) openEdit(p, s);
        else openTrade(p, s);
    }

    void hire(Player p, Shop s) {
        if (!p.getInventory().containsAtLeast(currency, hireCost)) {
            say(p, "Hiring this shopkeeper costs " + hireCost + "x " + nm(currency) + ".");
            return;
        }
        ItemStack pay = currency.clone();
        pay.setAmount(hireCost);
        p.getInventory().removeItem(pay);
        giveOwner(s.owner, pay);
        s.owner = p.getUniqueId();
        s.ownerName = p.getName();
        s.hire = false;
        Entity e = find(s);
        if (e != null) style(s, e);
        save();
        say(p, "You hired this shopkeeper! Sneak + right-click to edit trades.");
    }

    void openTrade(Player p, Shop s) {
        if (s.perm != null && !p.hasPermission(s.perm)) {
            say(p, "You don't have permission to trade here.");
            return;
        }
        H h = new H();
        h.shop = s.id;
        h.inv = Bukkit.createInventory(h, 27, ChatColor.DARK_GREEN + (s.owner == null ? "Shop" : s.ownerName + "'s Shop"));
        renderTrade(h.inv, s);
        p.openInventory(h.inv);
    }

    void renderTrade(Inventory inv, Shop s) {
        inv.clear();
        for (int i = 0; i < 9; i++) {
            Trade t = s.trades[i];
            if (!ok(t)) continue;
            inv.setItem(i, lore(t.result.clone(), "Price: " + t.price.getAmount() + "x " + nm(t.price),
                    s.owner == null ? "Stock: unlimited" : "Stock: " + t.stock, "Click to buy"));
            inv.setItem(9 + i, t.price.clone());
        }
    }

    void openEdit(Player p, Shop s) {
        if (!canManage(p, s)) {
            say(p, "You can't edit this shop.");
            return;
        }
        H h = new H();
        h.shop = s.id;
        h.edit = true;
        h.inv = Bukkit.createInventory(h, 27, ChatColor.DARK_AQUA + "Edit #" + s.id + ": item / price / stock");
        renderEdit(h.inv, s);
        p.openInventory(h.inv);
    }

    void renderEdit(Inventory inv, Shop s) {
        for (int i = 0; i < 9; i++) {
            Trade t = s.trades[i];
            inv.setItem(i, t == null || t.result == null ? null : t.result.clone());
            inv.setItem(9 + i, t == null || t.price == null ? null : t.price.clone());
            ItemStack st;
            if (s.owner == null) st = named(Material.LIME_STAINED_GLASS_PANE, ChatColor.GREEN + "Unlimited stock");
            else if (t == null || t.result == null)
                st = named(Material.GRAY_STAINED_GLASS_PANE, ChatColor.GRAY + "Set the item first");
            else if (t.stock <= 0)
                st = named(Material.RED_STAINED_GLASS_PANE, ChatColor.RED + "No stock - click with items");
            else {
                st = t.result.clone();
                st.setAmount(Math.max(1, Math.min(64, t.stock)));
                lore(st, "Stock: " + t.stock, "Click with items to add, empty hand to take");
            }
            inv.setItem(18 + i, st);
        }
    }

    void buy(Player p, Shop s, int i) {
        Trade t = s.trades[i];
        if (!ok(t)) return;
        if (s.owner != null && s.owner.equals(p.getUniqueId())) {
            say(p, "You can't buy from your own shop.");
            return;
        }
        if (s.owner != null && t.stock < t.result.getAmount()) {
            say(p, "Out of stock.");
            return;
        }
        if (!p.getInventory().containsAtLeast(t.price, t.price.getAmount())) {
            say(p, "You need " + t.price.getAmount() + "x " + nm(t.price) + ".");
            return;
        }
        p.getInventory().removeItem(t.price.clone());
        give(p, t.result.clone());
        if (s.owner != null) {
            t.stock -= t.result.getAmount();
            giveOwner(s.owner, t.price.clone());
        }
        if (t.cmd != null) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), t.cmd.replace("{player}", p.getName()));
        history.add(System.currentTimeMillis() + "|" + s.id + "|" + p.getName() + "|" + t.result.getAmount() + "x "
                + nm(t.result) + " for " + t.price.getAmount() + "x " + nm(t.price));
        if (history.size() > 500) history.remove(0);
        save();
        say(p, "Bought " + t.result.getAmount() + "x " + nm(t.result) + ".");
    }

    void edit(Player p, Shop s, InventoryClickEvent e, int raw) {
        int i = raw % 9, row = raw / 9;
        Trade t = s.trades[i];
        ItemStack cur = e.getCursor();
        boolean has = cur != null && cur.getType() != Material.AIR;
        if (row < 2) {
            if (has) {
                if (t == null) {
                    t = new Trade();
                    s.trades[i] = t;
                }
                if (row == 0) {
                    if (t.result != null && !t.result.isSimilar(cur) && t.stock > 0) {
                        refundTo(p.getUniqueId(), t.result, t.stock);
                        t.stock = 0;
                    }
                    t.result = cur.clone();
                } else t.price = cur.clone();
            } else if (e.isRightClick() && t != null) {
                if (row == 0) {
                    if (t.result != null && t.stock > 0) refundTo(p.getUniqueId(), t.result, t.stock);
                    s.trades[i] = null;
                } else t.price = null;
            }
        } else if (s.owner != null && t != null && t.result != null) {
            if (has) {
                if (cur.isSimilar(t.result)) {
                    t.stock += cur.getAmount();
                    p.setItemOnCursor(null);
                } else say(p, "That item doesn't match what this trade sells.");
            } else {
                int take = Math.min(t.stock, t.result.getMaxStackSize());
                if (take > 0) {
                    ItemStack o = t.result.clone();
                    o.setAmount(take);
                    t.stock -= take;
                    p.setItemOnCursor(o);
                }
            }
        }
        renderEdit(e.getInventory(), s);
        save();
    }

    // ------------------------------------------------------------ events
    @EventHandler
    public void onInv(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof H h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Shop s = shops.get(h.shop);
        if (s == null) {
            p.closeInventory();
            return;
        }
        int raw = e.getRawSlot();
        if (raw < 0 || raw >= 27) return;
        if (h.edit) edit(p, s, e, raw);
        else if (raw < 18) {
            buy(p, s, raw % 9);
            renderTrade(e.getInventory(), s);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof H) e.setCancelled(true);
    }

    @EventHandler
    public void onEntity(PlayerInteractEntityEvent e) {
        Integer id = e.getRightClicked().getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
        if (id == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Shop s = shops.get(id);
        if (s != null) interact(e.getPlayer(), s);
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = e.getItem();
        if (it == null || !it.hasItemMeta()
                || !it.getItemMeta().getPersistentDataContainer().has(EGG, PersistentDataType.BYTE)) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        boolean admin = p.hasPermission("brineland.admin");
        if (!admin && owned(p) >= maxShops) {
            say(p, "You reached the limit of " + maxShops + " shops.");
            return;
        }
        Location l = e.getClickedBlock().getRelative(e.getBlockFace()).getLocation().add(0.5, 0, 0.5);
        l.setYaw(p.getLocation().getYaw() + 180);
        Shop sh = create(p, l, EntityType.VILLAGER, admin, -1);
        it.setAmount(it.getAmount() - 1);
        say(p, "Shopkeeper #" + sh.id + " created. Sneak + right-click it to edit trades.");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        List<ItemStack> l = pending.remove(e.getPlayer().getUniqueId());
        if (l == null || l.isEmpty()) return;
        for (ItemStack i : l) give(e.getPlayer(), i);
        say(e.getPlayer(), "You received " + l.size() + " stack(s) from your shops while you were away.");
        save();
    }

    int owned(Player p) {
        int c = 0;
        for (Shop s : shops.values()) if (p.getUniqueId().equals(s.owner)) c++;
        return c;
    }

    // ------------------------------------------------------------ commands
    void createAtLook(Player p, EntityType t, boolean admin) {
        if (!admin && owned(p) >= maxShops) {
            say(p, "You reached the limit of " + maxShops + " shops.");
            return;
        }
        Shop sh = create(p, lookLoc(p), t, admin, -1);
        say(p, "Shopkeeper #" + sh.id + " created. Sneak + right-click it to edit trades.");
    }

    void showHistory(CommandSender s, Predicate<String[]> f) {
        int shown = 0;
        SimpleDateFormat fm = new SimpleDateFormat("MM-dd HH:mm");
        for (int i = history.size() - 1; i >= 0 && shown < 10; i--) {
            String[] x = history.get(i).split("\\|", 4);
            if (x.length < 4 || !f.test(x)) continue;
            s.sendMessage(ChatColor.GRAY + fm.format(new Date(Long.parseLong(x[0]))) + " #" + x[1] + " " + ChatColor.WHITE
                    + x[2] + ChatColor.GRAY + ": " + x[3]);
            shown++;
        }
        if (shown == 0) say(s, "No trades found.");
    }

    ItemStack convert(ItemStack it) {
        try {
            return ItemStack.deserializeBytes(it.serializeAsBytes());
        } catch (Exception e) {
            return it;
        }
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String sub = a.length == 0 ? "" : a[0].toLowerCase();
        boolean admin = s.hasPermission("brineland.admin");
        Player p = s instanceof Player ? (Player) s : null;
        if (p == null && !CONSOLE_OK.contains(sub)) {
            say(s, "Players only.");
            return true;
        }
        String noperm = "You don't have permission for that.";
        switch (sub) {
            case "":
                createAtLook(p, EntityType.VILLAGER, admin);
                break;
            case "npc":
            case "citizens": {
                if (!admin) {
                    say(p, noperm);
                    break;
                }
                Location l = lookLoc(p);
                Npcs.Npc n = npcs.make("&aShopkeeper", l, Npcs.defType());
                Shop sh = create(p, l, EntityType.VILLAGER, true, n.id);
                say(p, "NPC shopkeeper #" + sh.id + " created (NPC #" + n.id + "). Edit trades: /shopkeeper remoteedit " + sh.id);
                break;
            }
            case "list": {
                String m = a.length > 1 ? a[1].toLowerCase() : "all";
                int n = 0;
                for (Shop sh : new TreeMap<>(shops).values()) {
                    boolean mine = p != null && p.getUniqueId().equals(sh.owner);
                    boolean show = m.equals("admin") ? sh.owner == null
                            : m.equals("player") ? sh.owner != null && (admin || mine) : (admin || mine || sh.owner == null);
                    if (!show) continue;
                    s.sendMessage(desc(sh));
                    n++;
                }
                if (n == 0) say(s, "No shopkeepers found.");
                break;
            }
            case "remove": {
                if (a.length == 1) {
                    Shop sh = target(p);
                    if (sh == null) {
                        say(p, "Look at a shopkeeper.");
                        break;
                    }
                    if (!canManage(p, sh)) {
                        say(p, noperm);
                        break;
                    }
                    remove(sh);
                    say(p, "Shopkeeper removed.");
                    break;
                }
                String m = a[1].toLowerCase();
                if (!Set.of("all", "player", "admin").contains(m)) return false;
                int n = 0;
                for (Shop sh : new ArrayList<>(shops.values())) {
                    boolean mine = p.getUniqueId().equals(sh.owner);
                    boolean hit = m.equals("all") ? (admin || mine)
                            : m.equals("player") ? (admin ? sh.owner != null : mine) : (admin && sh.owner == null);
                    if (hit) {
                        remove(sh);
                        n++;
                    }
                }
                say(p, "Removed " + n + " shopkeeper(s).");
                break;
            }
            case "cleanup-citizen-shopkeepers": {
                if (!admin) {
                    say(p, noperm);
                    break;
                }
                int n = 0;
                for (Shop sh : new ArrayList<>(shops.values()))
                    if (sh.npc >= 0 && !npcs.npcs.containsKey(sh.npc)) {
                        remove(sh);
                        n++;
                    }
                say(p, "Removed " + n + " broken NPC shopkeeper link(s).");
                break;
            }
            case "reload":
                if (!admin) {
                    say(s, noperm);
                    break;
                }
                load();
                spawnAll();
                say(s, "Shopkeepers reloaded (" + shops.size() + " shops).");
                break;
            case "remote":
            case "remoteedit":
            case "teleport": {
                Shop sh = a.length > 1 ? get(a[1]) : null;
                if (sh == null) {
                    say(p, "Usage: /shopkeeper " + sub + " <shop_id>. See /shopkeeper list.");
                    break;
                }
                if (sub.equals("remote")) openTrade(p, sh);
                else if (!canManage(p, sh)) say(p, noperm);
                else if (sub.equals("remoteedit")) openEdit(p, sh);
                else p.teleport(sh.loc);
                break;
            }
            case "transfer": {
                if (a.length < 2) return false;
                Shop sh = target(p);
                Player t = Bukkit.getPlayerExact(a[1]);
                if (sh == null) {
                    say(p, "Look at a shopkeeper.");
                    break;
                }
                if (t == null) {
                    say(p, "Player must be online.");
                    break;
                }
                if (!canManage(p, sh)) {
                    say(p, noperm);
                    break;
                }
                sh.owner = t.getUniqueId();
                sh.ownerName = t.getName();
                Entity e = find(sh);
                if (e != null) style(sh, e);
                save();
                say(p, "Shop #" + sh.id + " now belongs to " + t.getName() + ".");
                say(t, p.getName() + " transferred shop #" + sh.id + " to you.");
                break;
            }
            case "history": {
                String m = a.length > 1 ? a[1] : "";
                if (m.equals("all")) {
                    if (!admin) say(p, noperm);
                    else showHistory(p, x -> true);
                } else if (m.equals("self")) showHistory(p, x -> x[2].equalsIgnoreCase(p.getName()));
                else if (!m.isEmpty()) {
                    if (!admin) say(p, noperm);
                    else showHistory(p, x -> x[2].equalsIgnoreCase(m));
                } else {
                    Shop sh = target(p);
                    if (sh == null) say(p, "Look at a shopkeeper, or use: history [player|all|self]");
                    else if (!canManage(p, sh)) say(p, noperm);
                    else showHistory(p, x -> x[1].equals(String.valueOf(sh.id)));
                }
                break;
            }
            case "expiration": {
                OfflinePlayer o = a.length > 1 && admin ? Bukkit.getOfflinePlayer(a[1]) : p;
                if (expireDays <= 0) {
                    say(p, "Shop expiration is disabled.");
                    break;
                }
                int n = 0;
                for (Shop sh : shops.values()) {
                    if (!o.getUniqueId().equals(sh.owner)) continue;
                    long left = expireDays - (System.currentTimeMillis() - o.getLastPlayed()) / 86400000L;
                    p.sendMessage(ChatColor.GRAY + "#" + sh.id + ": " + (o.isOnline() ? "active (owner online)"
                            : "expires in " + Math.max(0, left) + " day(s)"));
                    n++;
                }
                if (n == 0) say(p, "No player shops found. Shops expire after " + expireDays + " days of owner inactivity.");
                break;
            }
            case "give": {
                if (!admin) {
                    say(s, noperm);
                    break;
                }
                Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : p;
                if (t == null) {
                    say(s, "Specify an online player.");
                    break;
                }
                int amt = a.length > 2 ? Math.max(1, Math.min(64, parse(a[2]))) : 1;
                ItemStack egg = named(Material.VILLAGER_SPAWN_EGG, ChatColor.GREEN + "Shopkeeper Creation Item");
                ItemMeta m = egg.getItemMeta();
                m.getPersistentDataContainer().set(EGG, PersistentDataType.BYTE, (byte) 1);
                egg.setItemMeta(m);
                egg.setAmount(amt);
                give(t, egg);
                say(s, "Gave " + amt + " creation item(s) to " + t.getName() + ".");
                break;
            }
            case "givecurrency": {
                if (!admin) {
                    say(s, noperm);
                    break;
                }
                Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : p;
                if (t == null) {
                    say(s, "Specify an online player.");
                    break;
                }
                int amt = a.length > 2 ? Math.max(1, parse(a[2])) : 1;
                giveStacks(t, currency, amt);
                say(s, "Gave " + amt + "x " + nm(currency) + " to " + t.getName() + ".");
                break;
            }
            case "setcurrency": {
                if (!admin) {
                    say(p, noperm);
                    break;
                }
                ItemStack h = p.getInventory().getItemInMainHand();
                if (h.getType() == Material.AIR) {
                    say(p, "Hold the item you want as currency.");
                    break;
                }
                currency = h.clone();
                currency.setAmount(1);
                save();
                say(p, "Shop currency is now " + nm(currency) + ".");
                break;
            }
            case "settradeperm":
            case "settradedcommand":
            case "setforhire":
            case "setnotforhire": {
                Shop sh = target(p);
                if (sh == null) {
                    say(p, "Look at a shopkeeper.");
                    break;
                }
                if (!canManage(p, sh)) {
                    say(p, noperm);
                    break;
                }
                if (sub.equals("setforhire") || sub.equals("setnotforhire")) {
                    sh.hire = sub.equals("setforhire");
                    say(p, "Shop #" + sh.id + (sh.hire ? " is now for hire (cost " + hireCost + "x " + nm(currency) + ")." : " is no longer for hire."));
                } else if (a.length < 2) return false;
                else if (sub.equals("settradeperm")) {
                    sh.perm = a[1].equalsIgnoreCase("none") ? null : a[1];
                    say(p, sh.perm == null ? "Trade permission removed." : "Trading now requires " + sh.perm + ".");
                } else {
                    ItemStack h = p.getInventory().getItemInMainHand();
                    Trade tr = null;
                    for (Trade t : sh.trades) if (ok(t) && t.result.isSimilar(h)) tr = t;
                    if (tr == null) {
                        say(p, "Hold the item this shop sells (the trade's result item).");
                        break;
                    }
                    String cmd = String.join(" ", Arrays.copyOfRange(a, 1, a.length));
                    if (cmd.startsWith("/")) cmd = cmd.substring(1);
                    tr.cmd = cmd.equalsIgnoreCase("none") ? null : cmd;
                    say(p, tr.cmd == null ? "Command removed." : "Console command set. Use {player} for the buyer.");
                }
                save();
                break;
            }
            case "convertitems": {
                int n = 0;
                for (Shop sh : shops.values()) {
                    if (!(admin || p.getUniqueId().equals(sh.owner))) continue;
                    for (Trade t : sh.trades) {
                        if (t == null) continue;
                        if (t.result != null) t.result = convert(t.result);
                        if (t.price != null) t.price = convert(t.price);
                        n++;
                    }
                }
                save();
                say(p, "Updated item data on " + n + " trade(s).");
                break;
            }
            default: {
                EntityType t;
                try {
                    t = EntityType.valueOf(sub.toUpperCase());
                } catch (Exception ex) {
                    return false;
                }
                if (!t.isSpawnable() || !t.isAlive()) {
                    say(p, "That mob type can't be used as a shopkeeper.");
                    break;
                }
                createAtLook(p, t, admin);
            }
        }
        return true;
    }

    int parse(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 1;
        }
    }
    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        List<String> o = new ArrayList<>();
        if (a.length == 1) {
            o.addAll(Tab.of("npc", "citizens", "list", "remove", "cleanup-citizen-shopkeepers", "reload", "remote",
                    "remoteedit", "transfer", "teleport", "history", "expiration", "give", "givecurrency", "setcurrency",
                    "settradeperm", "settradedcommand", "setforhire", "setnotforhire", "convertitems"));
            for (EntityType t : EntityType.values()) if (t.isSpawnable() && t.isAlive()) o.add(t.name().toLowerCase());
        } else if (a.length == 2) {
            switch (a[0].toLowerCase()) {
                case "list": o.addAll(Tab.of("player", "admin", "all")); break;
                case "remove": o.addAll(Tab.of("player", "admin", "all")); break;
                case "history": o.addAll(Tab.of("player", "all", "self")); o.addAll(Tab.players()); break;
                case "transfer": case "give": case "givecurrency": case "expiration": o.addAll(Tab.players()); break;
                case "remote": case "remoteedit": case "teleport":
                    for (Integer id : shops.keySet()) o.add(String.valueOf(id));
                    break;
                case "settradeperm": o.add("none"); break;
                default: break;
            }
        }
        return Tab.filter(o, a);
    }
            }
