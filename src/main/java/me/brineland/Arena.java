package me.brineland;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.util.Vector;

import java.util.*;

/**
 * Matchmaking and rounds like Rivals: queue for 1v1 / 2v2 / 3v3 / 4v4, first team to win the rounds wins the match.
 * Also practice matches against a bot, and a favourite-map picker.
 */
public class Arena implements Listener, CommandExecutor, TabCompleter {

    static final int MAX_SIZE = 4;

    static class Match {
        ArenaWorld.MapDef map;
        int size, scoreA, scoreB, round, counter, timeLeft;
        final List<UUID> a = new ArrayList<>(), b = new ArrayList<>();
        final Set<UUID> alive = new HashSet<>(), left = new HashSet<>();
        final Map<UUID, Integer> kills = new HashMap<>();
        final Map<UUID, UUID> lastHit = new HashMap<>();
        final Map<UUID, Scoreboard> boards = new HashMap<>();
        String state = "COUNTDOWN";
        boolean over;
        BukkitTask task;
        // practice match against a bot
        boolean practice, botAlive;
        String diff = "normal";
        Mob bot;
        long botNext, botMove;
        int botSide = 1;
    }

    static class QG implements InventoryHolder {
        String type;
        final Map<Integer, String> map = new HashMap<>();
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    final Brineland pl;
    final NamespacedKey LOBBY;
    final Map<Integer, Deque<UUID>> queues = new HashMap<>();
    final Map<UUID, Integer> queued = new HashMap<>();
    final Map<UUID, Match> inMatch = new HashMap<>();
    final List<Match> matches = new ArrayList<>();
    final Map<UUID, Long> padCd = new HashMap<>();
    final Random rnd = new Random();

    public Arena(Brineland pl) {
        this.pl = pl;
        LOBBY = new NamespacedKey(pl, "lobby_item");
        for (int i = 1; i <= MAX_SIZE; i++) queues.put(i, new ArrayDeque<>());
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"queue", "leavequeue", "lobby", "stats", "top", "arena", "maps", "practice"}) {
            PluginCommand pc = pl.getCommand(c);
            if (pc == null) continue;
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTaskTimer(pl, this::tryStartAll, 40, 40);
        Bukkit.getScheduler().runTaskTimer(pl, this::botTick, 10, 4);
    }

    // ------------------------------------------------------------ helpers
    int ci(String k, int def) {
        return pl.getConfig().getInt("arena." + k, def);
    }

    ArenaWorld aw() {
        return pl.arenaWorld;
    }

    boolean ready() {
        return aw() != null && aw().ready();
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    boolean inArena(Player p) {
        return ready() && aw().isArenaWorld(p.getWorld());
    }

    boolean locked(Player p) {
        return pl.auth != null && pl.auth.isLocked(p);
    }

    public boolean canShoot(Player p) {
        if (!inArena(p)) return true;
        if (p.getGameMode() == GameMode.CREATIVE && p.hasPermission("brineland.admin")) return true; // admin testing
        Match m = inMatch.get(p.getUniqueId());
        return m != null && m.state.equals("LIVE") && m.alive.contains(p.getUniqueId());
    }

    public boolean sameTeam(Player x, Player y) {
        Match m = inMatch.get(x.getUniqueId());
        if (m == null || m != inMatch.get(y.getUniqueId())) return false;
        return m.a.contains(x.getUniqueId()) == m.a.contains(y.getUniqueId());
    }

    boolean teamA(Match m, UUID u) {
        return m.a.contains(u);
    }

    ItemStack lobbyItem(Material mat, String model, String name, String action) {
        ItemStack it = new ItemStack(mat);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(name);
        m.setItemModel(new NamespacedKey(pl, model));
        m.getPersistentDataContainer().set(LOBBY, PersistentDataType.STRING, action);
        it.setItemMeta(m);
        return it;
    }

    void lobbyKit(Player p) {
        p.getInventory().clear();
        p.getInventory().setItem(0, lobbyItem(Material.COMPASS, "ui_queue", ChatColor.RED + "" + ChatColor.BOLD + "Find a Match", "queue"));
        p.getInventory().setItem(1, lobbyItem(Material.EMERALD, "ui_shop", ChatColor.GOLD + "" + ChatColor.BOLD + "Armory", "shop"));
        p.getInventory().setItem(2, lobbyItem(Material.BOOK, "ui_stats", ChatColor.AQUA + "" + ChatColor.BOLD + "Your Stats", "stats"));
        p.getInventory().setItem(3, lobbyItem(Material.MAP, "ui_map", ChatColor.GREEN + "" + ChatColor.BOLD + "Favourite Map", "map"));
        p.getInventory().setHeldItemSlot(0);
    }

    public void toLobby(Player p) {
        leaveQueue(p, false);
        if (!ready()) return;
        p.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
        p.setGameMode(GameMode.ADVENTURE);
        p.setHealth(p.getMaxHealth());
        p.setFoodLevel(20);
        if (!locked(p)) for (PotionEffect ef : new ArrayList<>(p.getActivePotionEffects())) p.removePotionEffect(ef.getType());
        p.setFireTicks(0);
        p.setPlayerTime(ArenaWorld.LOBBY_TIME, false);
        p.teleport(aw().lobby);
        lobbyKit(p);
    }

    // ------------------------------------------------------------ menus
    ItemStack item(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta im = it.getItemMeta();
        im.setDisplayName(name);
        List<String> l = new ArrayList<>();
        for (String x : lore) l.add(ChatColor.GRAY + x);
        im.setLore(l);
        it.setItemMeta(im);
        return it;
    }

    void queueMenu(Player p) {
        QG g = new QG();
        g.type = "queue";
        g.inv = Bukkit.createInventory(g, 45, ChatColor.DARK_GRAY + "" + ChatColor.BOLD + "\u00bb " + ChatColor.RED + "" + ChatColor.BOLD + "FIND A MATCH" + ChatColor.DARK_GRAY + "" + ChatColor.BOLD + " \u00ab");
        Material[] mats = {Material.IRON_SWORD, Material.DIAMOND_SWORD, Material.NETHERITE_SWORD, Material.GOLDEN_SWORD};
        int[] slots = {10, 12, 14, 16};
        for (int i = 1; i <= MAX_SIZE; i++) {
            g.inv.setItem(slots[i - 1], item(mats[i - 1], ChatColor.GREEN + "" + ChatColor.BOLD + i + " v " + i,
                    "In queue: " + queues.get(i).size(), "First to " + ci("rounds-to-win", 3) + " rounds wins.", ChatColor.YELLOW + "Click to join"));
            g.map.put(slots[i - 1], "q" + i);
        }
        String[] diffs = {"easy", "normal", "hard"};
        ChatColor[] cols = {ChatColor.GREEN, ChatColor.YELLOW, ChatColor.RED};
        for (int i = 0; i < 3; i++) {
            g.inv.setItem(20 + i * 2, pl.armory.icon("ui_practice", cols[i] + "" + ChatColor.BOLD + "Practice: " + diffs[i].toUpperCase(),
                    "Play against a bot.", "No coins or ELO.", ChatColor.YELLOW + "Click to start"));
            g.map.put(20 + i * 2, "p" + diffs[i]);
        }
        g.inv.setItem(38, item(Material.BARRIER, ChatColor.RED + "Leave queue"));
        g.map.put(38, "leave");
        g.inv.setItem(40, pl.armory.icon("ui_map", ChatColor.GREEN + "" + ChatColor.BOLD + "Favourite Map", "Pick the arena you like."));
        g.map.put(40, "map");
        g.inv.setItem(42, pl.armory.icon("ui_stats", ChatColor.AQUA + "" + ChatColor.BOLD + "Your Stats"));
        g.map.put(42, "stats");
        pl.armory.frame(g.inv, false);
        p.openInventory(g.inv);
    }

    public void mapMenu(Player p) {
        QG g = new QG();
        g.type = "maps";
        int fav = pl.data.favMap(p.getUniqueId());
        g.inv = Bukkit.createInventory(g, 36, ChatColor.DARK_GRAY + "" + ChatColor.BOLD + "\u00bb " + ChatColor.GREEN + "" + ChatColor.BOLD + "FAVOURITE MAP" + ChatColor.DARK_GRAY + "" + ChatColor.BOLD + " \u00ab");
        int[] slots = {10, 12, 14, 16, 19, 21, 23, 25};
        for (int i = 0; i < 8; i++) {
            g.inv.setItem(slots[i], pl.armory.icon("ui_map_" + i, ChatColor.GOLD + "" + ChatColor.BOLD + ArenaWorld.NAMES[i],
                    fav == i ? ChatColor.GREEN + "" + ChatColor.BOLD + "YOUR FAVOURITE" : ChatColor.YELLOW + "Click to make it your favourite",
                    "Matches are played on the favourite", "map of most players in the match."));
            g.map.put(slots[i], "m" + i);
        }
        g.inv.setItem(30, item(Material.BARRIER, ChatColor.RED + "" + ChatColor.BOLD + "No favourite (random)", fav < 0 ? "Selected" : "Click to choose"));
        g.map.put(30, "none");
        g.inv.setItem(32, pl.armory.icon("ui_back", ChatColor.YELLOW + "" + ChatColor.BOLD + "Back"));
        g.map.put(32, "back");
        pl.armory.frame(g.inv, false);
        p.openInventory(g.inv);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof QG g)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        String k = g.map.get(e.getSlot());
        if (k == null) return;
        if (g.type.equals("queue")) {
            p.closeInventory();
            if (k.startsWith("q")) joinQueue(p, k.charAt(1) - '0');
            else if (k.startsWith("p")) practice(p, k.substring(1));
            else if (k.equals("leave")) leaveQueue(p, true);
            else if (k.equals("map")) mapMenu(p);
            else if (k.equals("stats")) stats(p, p);
        } else {
            if (k.equals("back")) {
                queueMenu(p);
                return;
            }
            int v = k.equals("none") ? -1 : Integer.parseInt(k.substring(1));
            pl.data.setFavMap(p.getUniqueId(), v);
            say(p, v < 0 ? "Favourite map cleared." : ChatColor.GREEN + "Your favourite map is now " + ArenaWorld.NAMES[v] + ".");
            p.playSound(p.getLocation(), "entity.experience_orb.pickup", 0.8f, 1.3f);
            mapMenu(p);
        }
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof QG) e.setCancelled(true);
    }

    // ------------------------------------------------------------ queue
    void joinQueue(Player p, int size) {
        if (!ready()) {
            say(p, "The arena is not ready yet.");
            return;
        }
        if (locked(p)) {
            say(p, "Log in first.");
            return;
        }
        if (inMatch.containsKey(p.getUniqueId())) {
            say(p, "You are already in a match.");
            return;
        }
        if (!inArena(p)) toLobby(p);
        leaveQueue(p, false);
        queues.get(size).add(p.getUniqueId());
        queued.put(p.getUniqueId(), size);
        say(p, ChatColor.GREEN + "Queued for " + size + "v" + size + ". Players waiting: " + queues.get(size).size() + "/" + (size * 2));
        tryStart(size);
    }

    void leaveQueue(Player p, boolean notify) {
        Integer sz = queued.remove(p.getUniqueId());
        if (sz != null) {
            queues.get(sz).remove(p.getUniqueId());
            if (notify) say(p, "You left the queue.");
        } else if (notify) say(p, "You are not in a queue.");
    }

    void tryStartAll() {
        if (!ready()) return;
        for (int i = 1; i <= MAX_SIZE; i++) tryStart(i);
    }

    ArenaWorld.MapDef chooseMap(List<Player> players, List<ArenaWorld.MapDef> free) {
        int[] votes = new int[8];
        for (Player p : players) {
            int f = pl.data.favMap(p.getUniqueId());
            if (f >= 0 && f < 8) votes[f]++;
        }
        int best = 0;
        for (ArenaWorld.MapDef m : free) best = Math.max(best, votes[m.idx]);
        List<ArenaWorld.MapDef> pick = new ArrayList<>();
        for (ArenaWorld.MapDef m : free) if (best == 0 || votes[m.idx] == best) pick.add(m);
        return pick.get(rnd.nextInt(pick.size()));
    }

    void tryStart(int size) {
        Deque<UUID> q = queues.get(size);
        while (q.size() >= size * 2) {
            List<ArenaWorld.MapDef> free = new ArrayList<>();
            for (ArenaWorld.MapDef m : aw().maps) if (!m.busy) free.add(m);
            if (free.isEmpty()) return;
            List<Player> picked = new ArrayList<>();
            while (picked.size() < size * 2 && !q.isEmpty()) {
                UUID u = q.poll();
                queued.remove(u);
                Player p = Bukkit.getPlayer(u);
                if (p != null && p.isOnline() && !inMatch.containsKey(u)) picked.add(p);
            }
            if (picked.size() < size * 2) {
                for (Player p : picked) {
                    q.addFirst(p.getUniqueId());
                    queued.put(p.getUniqueId(), size);
                }
                return;
            }
            startMatch(chooseMap(picked, free), picked, size);
        }
    }

    // ------------------------------------------------------------ match flow
    void startMatch(ArenaWorld.MapDef map, List<Player> players, int size) {
        Match m = new Match();
        m.map = map;
        m.size = size;
        map.busy = true;
        players.sort((x, y) -> pl.data.elo(y.getUniqueId()) - pl.data.elo(x.getUniqueId()));
        for (int i = 0; i < players.size(); i++) {
            UUID u = players.get(i).getUniqueId();
            if (i % 4 == 0 || i % 4 == 3) m.a.add(u);
            else m.b.add(u);
            inMatch.put(u, m);
        }
        matches.add(m);
        for (Player p : players) {
            p.sendMessage(Brineland.P + ChatColor.GREEN + "Match found! Map: " + ChatColor.WHITE + map.name);
            p.setScoreboard(Bukkit.getScoreboardManager().getNewScoreboard());
        }
        beginRound(m);
        m.task = Bukkit.getScheduler().runTaskTimer(pl, () -> tickMatch(m), 20, 20);
    }

    void practice(Player p, String diff) {
        if (!ready()) {
            say(p, "The arena is not ready yet.");
            return;
        }
        if (locked(p)) {
            say(p, "Log in first.");
            return;
        }
        if (inMatch.containsKey(p.getUniqueId())) {
            say(p, "You are already in a match.");
            return;
        }
        if (!diff.equals("easy") && !diff.equals("hard")) diff = "normal";
        List<ArenaWorld.MapDef> free = new ArrayList<>();
        for (ArenaWorld.MapDef md : aw().maps) if (!md.busy) free.add(md);
        if (free.isEmpty()) {
            say(p, "Every map is busy right now. Try again in a moment.");
            return;
        }
        leaveQueue(p, false);
        Match m = new Match();
        m.map = chooseMap(Collections.singletonList(p), free);
        m.size = 1;
        m.practice = true;
        m.diff = diff;
        m.map.busy = true;
        m.a.add(p.getUniqueId());
        inMatch.put(p.getUniqueId(), m);
        matches.add(m);
        p.setScoreboard(Bukkit.getScoreboardManager().getNewScoreboard());
        say(p, ChatColor.GREEN + "Practice match vs a " + diff.toUpperCase() + " bot on " + m.map.name + ". No coins or ELO.");
        beginRound(m);
        m.task = Bukkit.getScheduler().runTaskTimer(pl, () -> tickMatch(m), 20, 20);
    }

    List<Player> members(Match m) {
        List<Player> l = new ArrayList<>();
        for (UUID u : m.a) if (!m.left.contains(u) && Bukkit.getPlayer(u) != null) l.add(Bukkit.getPlayer(u));
        for (UUID u : m.b) if (!m.left.contains(u) && Bukkit.getPlayer(u) != null) l.add(Bukkit.getPlayer(u));
        return l;
    }

    void beginRound(Match m) {
        m.round++;
        m.state = "COUNTDOWN";
        m.counter = ci("countdown-seconds", 5);
        m.alive.clear();
        int ia = 0, ib = 0;
        for (Player p : members(m)) {
            boolean isA = teamA(m, p.getUniqueId());
            List<Location> sp = isA ? m.map.spawnA : m.map.spawnB;
            Location l = sp.get((isA ? ia++ : ib++) % sp.size());
            p.setGameMode(GameMode.ADVENTURE);
            p.setHealth(p.getMaxHealth());
            p.setFoodLevel(20);
            p.setSaturation(20f);
            p.setFireTicks(0);
            p.setFallDistance(0);
            for (PotionEffect ef : new ArrayList<>(p.getActivePotionEffects())) p.removePotionEffect(ef.getType());
            p.setPlayerTime(m.map.time, false);
            p.teleport(l);
            pl.guns.giveLoadout(p);
            m.alive.add(p.getUniqueId());
        }
        if (m.practice) spawnBot(m);
    }

    void title(Player p, String big, String small, NamedTextColor c) {
        p.showTitle(Title.title(Component.text(big, c), Component.text(small, NamedTextColor.GRAY),
                Title.Times.times(java.time.Duration.ofMillis(100), java.time.Duration.ofMillis(800), java.time.Duration.ofMillis(200))));
    }

    void tickMatch(Match m) {
        for (Player p : members(m)) board(p, m);
        switch (m.state) {
            case "COUNTDOWN":
                for (Player p : members(m)) {
                    title(p, String.valueOf(m.counter), "Round " + m.round, NamedTextColor.YELLOW);
                    p.playSound(p.getLocation(), "block.note_block.hat", 1f, 1f);
                }
                if (--m.counter < 0) {
                    m.state = "LIVE";
                    m.timeLeft = ci("round-seconds", 120);
                    for (Player p : members(m)) {
                        title(p, "FIGHT!", m.map.name, NamedTextColor.RED);
                        p.playSound(p.getLocation(), "entity.ender_dragon.growl", 0.6f, 1.4f);
                    }
                }
                break;
            case "LIVE":
                m.timeLeft--;
                for (Player p : members(m)) {
                    if (!m.alive.contains(p.getUniqueId())) continue;
                    Location l = p.getLocation();
                    ArenaWorld.MapDef mp = m.map;
                    if (l.getX() < mp.minX || l.getX() > mp.maxX || l.getZ() < mp.minZ || l.getZ() > mp.maxZ || l.getY() < mp.minY || l.getY() > mp.maxY) {
                        List<Location> sp = teamA(m, p.getUniqueId()) ? mp.spawnA : mp.spawnB;
                        p.teleport(sp.get(0));
                        say(p, "Stay inside the arena!");
                    }
                }
                if (m.timeLeft <= 0) timeUp(m);
                break;
            default:
                if (--m.counter <= 0) {
                    if (m.over) cleanup(m);
                    else beginRound(m);
                }
                break;
        }
    }

    int aliveCount(Match m, boolean teamA) {
        if (m.practice && !teamA) return m.botAlive ? 1 : 0;
        int n = 0;
        for (UUID u : teamA ? m.a : m.b) if (m.alive.contains(u)) n++;
        return n;
    }

    double hp(Match m, boolean teamA) {
        if (m.practice && !teamA) return m.bot != null && m.botAlive ? m.bot.getHealth() : 0;
        double h = 0;
        for (UUID u : teamA ? m.a : m.b) {
            Player p = Bukkit.getPlayer(u);
            if (p != null && m.alive.contains(u)) h += p.getHealth();
        }
        return h;
    }

    void timeUp(Match m) {
        int a = aliveCount(m, true), b = aliveCount(m, false);
        int w = a > b ? 0 : b > a ? 1 : hp(m, true) > hp(m, false) ? 0 : hp(m, false) > hp(m, true) ? 1 : -1;
        endRound(m, w);
    }

    void checkRoundEnd(Match m) {
        if (!m.state.equals("LIVE")) return;
        boolean allA = !m.a.isEmpty(), allB = !m.b.isEmpty();
        for (UUID u : m.a) if (!m.left.contains(u)) allA = false;
        for (UUID u : m.b) if (!m.left.contains(u)) allB = false;
        if (allA || allB) {
            m.state = "ENDING";
            m.over = true;
            m.counter = 3;
            finish(m, allA ? 1 : 0);
            return;
        }
        int a = aliveCount(m, true), b = aliveCount(m, false);
        if (a == 0 && b == 0) endRound(m, -1);
        else if (a == 0) endRound(m, 1);
        else if (b == 0) endRound(m, 0);
    }

    void endRound(Match m, int winner) {
        if (!m.state.equals("LIVE")) return;
        m.state = "ENDING";
        m.counter = 4;
        if (winner == 0) m.scoreA++;
        else if (winner == 1) m.scoreB++;
        int need = ci("rounds-to-win", 3);
        for (Player p : members(m)) {
            boolean a = teamA(m, p.getUniqueId());
            if (winner < 0) title(p, "DRAW", "Nobody scored", NamedTextColor.GRAY);
            else if ((winner == 0) == a) {
                title(p, "ROUND WON", m.scoreA + " - " + m.scoreB, NamedTextColor.GREEN);
                if (!m.practice) pl.data.addCoins(p.getUniqueId(), ci("coins-round-win", 15));
            } else title(p, "ROUND LOST", m.scoreA + " - " + m.scoreB, NamedTextColor.RED);
            p.setGameMode(GameMode.ADVENTURE);
        }
        removeBot(m);
        if (m.scoreA >= need || m.scoreB >= need) {
            m.over = true;
            m.counter = 6;
            finish(m, m.scoreA >= need ? 0 : 1);
        }
    }

    void finish(Match m, int winnerTeam) {
        if (m.practice) {
            for (Player p : members(m)) {
                boolean win = winnerTeam == 0;
                title(p, win ? "YOU BEAT THE BOT" : "THE BOT WON", m.scoreA + " - " + m.scoreB + "   practice", win ? NamedTextColor.GOLD : NamedTextColor.RED);
            }
            return;
        }
        Data d = pl.data;
        double ea = 0, eb = 0;
        for (UUID u : m.a) ea += d.elo(u);
        for (UUID u : m.b) eb += d.elo(u);
        ea /= Math.max(1, m.a.size());
        eb /= Math.max(1, m.b.size());
        double expA = 1.0 / (1.0 + Math.pow(10, (eb - ea) / 400.0));
        int delta = (int) Math.round(24 * ((winnerTeam == 0 ? 1.0 : 0.0) - expA));
        for (int t = 0; t < 2; t++) {
            boolean win = winnerTeam == t;
            for (UUID u : t == 0 ? m.a : m.b) {
                int change = t == 0 ? delta : -delta;
                int coins = win ? ci("coins-win", 60) : ci("coins-loss", 20);
                d.addCoins(u, coins);
                d.setElo(u, d.elo(u) + change);
                d.addStat(u, win ? "wins" : "losses", 1);
                Player p = Bukkit.getPlayer(u);
                if (p != null && !m.left.contains(u)) {
                    title(p, win ? "VICTORY" : "DEFEAT", "ELO " + (change >= 0 ? "+" : "") + change + "   +" + coins + " coins", win ? NamedTextColor.GOLD : NamedTextColor.RED);
                    p.sendMessage(Brineland.P + (win ? ChatColor.GREEN + "You won " : ChatColor.RED + "You lost ") + ChatColor.WHITE + m.scoreA + "-" + m.scoreB
                            + ChatColor.GRAY + "  Kills: " + m.kills.getOrDefault(u, 0) + "  ELO: " + d.elo(u) + "  Coins: " + d.coins(u));
                }
            }
        }
    }

    void cleanup(Match m) {
        if (m.task != null) m.task.cancel();
        removeBot(m);
        List<UUID> all = new ArrayList<>(m.a);
        all.addAll(m.b);
        for (UUID u : all) {
            inMatch.remove(u);
            Player p = Bukkit.getPlayer(u);
            if (p != null && p.isOnline() && !m.left.contains(u)) toLobby(p);
        }
        m.map.busy = false;
        matches.remove(m);
    }

    void forfeit(Player p) {
        Match m = inMatch.remove(p.getUniqueId());
        if (m == null) return;
        m.left.add(p.getUniqueId());
        m.alive.remove(p.getUniqueId());
        if (!m.practice) pl.data.setElo(p.getUniqueId(), pl.data.elo(p.getUniqueId()) - 8);
        checkRoundEnd(m);
        if (m.state.equals("ENDING") && m.over) return;
        if (members(m).isEmpty()) cleanup(m);
    }

    void eliminate(Match m, Player victim, UUID killer) {
        UUID v = victim.getUniqueId();
        if (!m.alive.remove(v)) return;
        if (!m.practice) pl.data.addStat(v, "deaths", 1);
        Player k = killer == null ? null : Bukkit.getPlayer(killer);
        String text;
        if (k != null && !k.equals(victim) && inMatch.get(k.getUniqueId()) == m) {
            m.kills.merge(k.getUniqueId(), 1, Integer::sum);
            if (!m.practice) {
                pl.data.addStat(k.getUniqueId(), "kills", 1);
                pl.data.addCoins(k.getUniqueId(), ci("coins-kill", 10));
            }
            k.playSound(k.getLocation(), "entity.experience_orb.pickup", 1f, 1.2f);
            k.sendActionBar(Component.text("Eliminated " + victim.getName() + (m.practice ? "" : "  +" + ci("coins-kill", 10) + " coins"), NamedTextColor.GOLD));
            text = ChatColor.GREEN + k.getName() + ChatColor.GRAY + " eliminated " + ChatColor.RED + victim.getName();
        } else text = ChatColor.RED + victim.getName() + ChatColor.GRAY + (m.practice ? " was eliminated by the bot" : " was eliminated");
        for (Player p : members(m)) p.sendMessage(text);
        victim.setGameMode(GameMode.SPECTATOR);
        victim.getInventory().setHeldItemSlot(0);
        victim.teleport(m.map.center);
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            for (UUID u : m.alive) {
                Player t = Bukkit.getPlayer(u);
                if (t != null && victim.isOnline() && victim.getGameMode() == GameMode.SPECTATOR && sameTeam(victim, t)) {
                    victim.setSpectatorTarget(t);
                    return;
                }
            }
        }, 5L);
        checkRoundEnd(m);
    }

    // ------------------------------------------------------------ practice bot
    int diffIndex(String d) {
        return d.equals("easy") ? 0 : d.equals("hard") ? 2 : 1;
    }

    void spawnBot(Match m) {
        removeBot(m);
        int di = diffIndex(m.diff);
        String[] guns = {"pistol", "ak47", "m4"};
        String[] skins = {"default", "neon", "dragon"};
        ChatColor[] cols = {ChatColor.GREEN, ChatColor.YELLOW, ChatColor.RED};
        Location l = m.map.spawnB.get(1).clone();
        Zombie z = l.getWorld().spawn(l, Zombie.class, e -> {
            e.setCustomName(cols[di] + "" + ChatColor.BOLD + "Practice Bot " + ChatColor.GRAY + "(" + m.diff + ")");
            e.setCustomNameVisible(true);
            e.setPersistent(false);
            e.setRemoveWhenFarAway(false);
            e.setSilent(true);
            e.setCanPickupItems(false);
            EntityEquipment eq = e.getEquipment();
            ItemStack helmet = new ItemStack(Material.LEATHER_HELMET);
            ItemMeta hm = helmet.getItemMeta();
            hm.setUnbreakable(true);
            helmet.setItemMeta(hm);
            eq.setHelmet(helmet);
            eq.setItemInMainHand(pl.guns.icon(guns[di], skins[di]));
            eq.setHelmetDropChance(0f);
            eq.setItemInMainHandDropChance(0f);
        });
        try {
            Bukkit.getMobGoals().removeAllGoals(z);
        } catch (Throwable ignored) {
        }
        m.bot = z;
        m.botAlive = true;
        m.botNext = System.currentTimeMillis() + 2500;
    }

    void removeBot(Match m) {
        if (m.bot != null && !m.bot.isDead()) m.bot.remove();
        m.bot = null;
        m.botAlive = false;
    }

    void botTick() {
        long now = System.currentTimeMillis();
        for (Match m : new ArrayList<>(matches)) {
            if (!m.practice || !m.botAlive || m.bot == null || m.bot.isDead() || m.a.isEmpty()) continue;
            Player p = Bukkit.getPlayer(m.a.get(0));
            Mob b = m.bot;
            if (p == null || !m.alive.contains(p.getUniqueId()) || !m.state.equals("LIVE")) {
                b.getPathfinder().stopPathfinding();
                continue;
            }
            Location bl = b.getLocation(), pl2 = p.getLocation();
            double dx = pl2.getX() - bl.getX(), dz = pl2.getZ() - bl.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz + Math.pow(pl2.getY() - bl.getY(), 2));
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) -Math.toDegrees(Math.atan2(pl2.getY() + 1.0 - (bl.getY() + 1.6), Math.sqrt(dx * dx + dz * dz)));
            b.setRotation(yaw, pitch);
            boolean los = b.hasLineOfSight(p);
            int di = diffIndex(m.diff);
            double[] speed = {1.0, 1.15, 1.3};
            if (now >= m.botMove) {
                m.botMove = now + 600 + rnd.nextInt(500);
                Location goal;
                if (dist > 18 || !los) goal = pl2;
                else if (dist < 8) goal = bl.clone().add(-dx / Math.max(1, dist) * 6, 0, -dz / Math.max(1, dist) * 6);
                else {
                    if (rnd.nextInt(3) == 0) m.botSide = -m.botSide;
                    goal = bl.clone().add(-dz / Math.max(1, dist) * 4 * m.botSide, 0, dx / Math.max(1, dist) * 4 * m.botSide);
                }
                b.getPathfinder().moveTo(goal, speed[di]);
            }
            double[] dmg = {2.5, 3.5, 5.0}, spread = {6.0, 4.0, 2.2};
            long[] delay = {1300, 900, 600};
            if (los && dist <= 45 && now >= m.botNext) {
                m.botNext = now + delay[di] + rnd.nextInt(250);
                Location origin = b.getEyeLocation();
                Vector dir = p.getLocation().add(0, 1.1, 0).toVector().subtract(origin.toVector()).normalize();
                pl.guns.hitscan(b, null, origin, pl.guns.spread(dir, spread[di]), dmg[di], 60, 1.4, true);
                origin.getWorld().playSound(origin, "entity.firework_rocket.blast", 0.8f, 1.1f);
            }
        }
    }

    @EventHandler
    public void onBotDeath(EntityDeathEvent e) {
        for (Match m : new ArrayList<>(matches)) {
            if (!m.practice || m.bot == null || !m.bot.getUniqueId().equals(e.getEntity().getUniqueId())) continue;
            e.getDrops().clear();
            e.setDroppedExp(0);
            m.botAlive = false;
            Player p = m.a.isEmpty() ? null : Bukkit.getPlayer(m.a.get(0));
            if (p != null) p.sendActionBar(Component.text("Bot eliminated!", NamedTextColor.GOLD));
            checkRoundEnd(m);
        }
    }

    // ------------------------------------------------------------ scoreboard
    void board(Player p, Match m) {
        Scoreboard sb = m.boards.computeIfAbsent(p.getUniqueId(), k -> Bukkit.getScoreboardManager().getNewScoreboard());
        Objective o = sb.getObjective("rivals");
        if (o == null) {
            o = sb.registerNewObjective("rivals", Criteria.DUMMY, Component.text(m.practice ? "PRACTICE" : "RIVALS", NamedTextColor.GOLD));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        }
        for (String e : new ArrayList<>(sb.getEntries())) sb.resetScores(e);
        boolean a = teamA(m, p.getUniqueId());
        int mine = a ? m.scoreA : m.scoreB, theirs = a ? m.scoreB : m.scoreA;
        int t = Math.max(0, m.timeLeft);
        String[] lines = {
                ChatColor.GRAY + "Map: " + ChatColor.WHITE + m.map.name,
                ChatColor.GRAY + "Round " + ChatColor.WHITE + m.round + ChatColor.GRAY + " (first to " + ci("rounds-to-win", 3) + ")",
                ChatColor.GREEN + "You " + ChatColor.WHITE + mine + ChatColor.GRAY + " - " + ChatColor.WHITE + theirs + ChatColor.RED + (m.practice ? " Bot" : " Them"),
                ChatColor.GRAY + "Alive: " + ChatColor.GREEN + aliveCount(m, a) + ChatColor.GRAY + " vs " + ChatColor.RED + aliveCount(m, !a),
                ChatColor.GRAY + "Time: " + ChatColor.WHITE + (t / 60) + ":" + String.format("%02d", t % 60),
                ChatColor.GRAY + "Kills: " + ChatColor.WHITE + m.kills.getOrDefault(p.getUniqueId(), 0) + ChatColor.RESET,
                ChatColor.GOLD + "Coins: " + pl.data.coins(p.getUniqueId()) + ChatColor.BOLD};
        for (int i = 0; i < lines.length; i++) o.getScore(lines[i]).setScore(lines.length - i);
        p.setScoreboard(sb);
    }

    // ------------------------------------------------------------ events: damage and protection
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !inArena(p)) return;
        Match m = inMatch.get(p.getUniqueId());
        if (m == null || !m.state.equals("LIVE") || !m.alive.contains(p.getUniqueId())) {
            e.setCancelled(true);
            return;
        }
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL) {
            e.setCancelled(true);
            return;
        }
        UUID attacker;
        if (e instanceof EntityDamageByEntityEvent ee && ee.getDamager() instanceof Player ap) {
            if (sameTeam(p, ap)) {
                e.setCancelled(true);
                return;
            }
            attacker = ap.getUniqueId();
            m.lastHit.put(p.getUniqueId(), attacker);
        } else attacker = m.lastHit.get(p.getUniqueId());
        if (p.getHealth() - e.getFinalDamage() <= 0) {
            e.setCancelled(true);
            eliminate(m, p, attacker);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        Match m = inMatch.get(p.getUniqueId());
        if (m != null) {
            e.getDrops().clear();
            e.setKeepInventory(true);
            Bukkit.getScheduler().runTask(pl, () -> {
                p.spigot().respawn();
                eliminate(m, p, m.lastHit.get(p.getUniqueId()));
            });
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        if (!ready()) return;
        Match m = inMatch.get(e.getPlayer().getUniqueId());
        e.setRespawnLocation(m != null ? m.map.center : aw().lobby);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        pl.data.remember(p.getUniqueId(), p.getName());
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            if (p.isOnline() && ready() && !inMatch.containsKey(p.getUniqueId())) toLobby(p);
        }, 10L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        leaveQueue(e.getPlayer(), false);
        forfeit(e.getPlayer());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        if (ready() && !aw().isArenaWorld(e.getPlayer().getWorld())) e.getPlayer().resetPlayerTime();
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (e.getTo() == null || !inArena(p)) return;
        Match m = inMatch.get(p.getUniqueId());
        boolean moved = e.getFrom().getX() != e.getTo().getX() || e.getFrom().getY() != e.getTo().getY() || e.getFrom().getZ() != e.getTo().getZ();
        if (m != null) {
            if (m.state.equals("COUNTDOWN") && moved) {
                Location f = e.getFrom().clone();
                f.setYaw(e.getTo().getYaw());
                f.setPitch(e.getTo().getPitch());
                e.setTo(f);
            }
            return;
        }
        Location t = e.getTo();
        if (t.getY() < ArenaWorld.LOBBY_Y - 15) {
            p.teleport(aw().lobby);
            return;
        }
        if (e.getFrom().getBlockX() == t.getBlockX() && e.getFrom().getBlockZ() == t.getBlockZ()) return;
        if (t.getZ() > -30 || t.getY() > ArenaWorld.LOBBY_Y + 3) return;
        long now = System.currentTimeMillis();
        for (int[] pad : ArenaWorld.PADS) {
            if (Math.abs(t.getX() - (pad[0] + 0.5)) <= 2.5 && Math.abs(t.getZ() - (pad[1] + 0.5)) <= 2.5
                    && !queued.containsKey(p.getUniqueId()) && padCd.getOrDefault(p.getUniqueId(), 0L) < now) {
                padCd.put(p.getUniqueId(), now + 4000);
                joinQueue(p, pad[2]);
                return;
            }
        }
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        if (inArena(e.getPlayer()) && !(e.getPlayer().getGameMode() == GameMode.CREATIVE && e.getPlayer().hasPermission("brineland.admin")))
            e.setCancelled(true);
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        if (inArena(e.getPlayer()) && !(e.getPlayer().getGameMode() == GameMode.CREATIVE && e.getPlayer().hasPermission("brineland.admin")))
            e.setCancelled(true);
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (inArena(e.getPlayer()) && e.getPlayer().getGameMode() != GameMode.CREATIVE) e.setCancelled(true);
    }

    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        if (inArena(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && inArena(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && inArena(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onSpawn(CreatureSpawnEvent e) {
        if (ready() && aw().isArenaWorld(e.getLocation().getWorld()) && e.getSpawnReason() != CreatureSpawnEvent.SpawnReason.CUSTOM)
            e.setCancelled(true);
    }

    @EventHandler
    public void onWeather(WeatherChangeEvent e) {
        if (ready() && aw().isArenaWorld(e.getWorld()) && e.toWeatherState()) e.setCancelled(true);
    }

    @EventHandler
    public void onInvClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !inArena(p) || p.getGameMode() == GameMode.CREATIVE) return;
        if (e.getInventory().getHolder() instanceof Player || e.getInventory().getHolder() == null) e.setCancelled(true);
    }

    @EventHandler
    public void onCommandUse(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!inMatch.containsKey(p.getUniqueId()) || p.hasPermission("brineland.admin")) return;
        String first = e.getMessage().substring(1).split(" ")[0].toLowerCase();
        if (Set.of("lobby", "leave", "msg", "tell", "r", "reply", "w", "stats").contains(first)) return;
        e.setCancelled(true);
        say(p, "You can only use /lobby during a match.");
    }

    @EventHandler
    public void onLobbyItem(PlayerInteractEvent e) {
        ItemStack it = e.getItem();
        if (it == null || !it.hasItemMeta()) return;
        String a = it.getItemMeta().getPersistentDataContainer().get(LOBBY, PersistentDataType.STRING);
        if (a == null) return;
        e.setCancelled(true);
        if (e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (locked(p)) return;
        switch (a) {
            case "queue": queueMenu(p); break;
            case "shop": pl.armory.main(p); break;
            case "map": mapMenu(p); break;
            default: stats(p, p); break;
        }
    }

    // ------------------------------------------------------------ commands
    void stats(CommandSender to, Player t) {
        Data d = pl.data;
        UUID u = t.getUniqueId();
        int k = d.stat(u, "kills"), de = d.stat(u, "deaths");
        to.sendMessage(ChatColor.GOLD + "=== " + t.getName() + " ===");
        to.sendMessage(ChatColor.GRAY + "ELO: " + ChatColor.WHITE + d.elo(u) + ChatColor.GRAY + "   Coins: " + ChatColor.GOLD + d.coins(u));
        to.sendMessage(ChatColor.GRAY + "Wins: " + ChatColor.GREEN + d.stat(u, "wins") + ChatColor.GRAY + "  Losses: " + ChatColor.RED + d.stat(u, "losses"));
        to.sendMessage(ChatColor.GRAY + "Kills: " + ChatColor.WHITE + k + ChatColor.GRAY + "  Deaths: " + ChatColor.WHITE + de
                + ChatColor.GRAY + "  K/D: " + ChatColor.WHITE + String.format("%.2f", de == 0 ? (double) k : (double) k / de));
        int fm = d.favMap(u);
        to.sendMessage(ChatColor.GRAY + "Favourite map: " + ChatColor.WHITE + (fm < 0 ? "none" : ArenaWorld.NAMES[fm]));
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String n = c.getName().toLowerCase();
        if (n.equals("top")) {
            s.sendMessage(ChatColor.GOLD + "=== Top players (ELO) ===");
            int i = 1;
            for (String e : pl.data.top(10)) {
                String[] x = e.split(":");
                s.sendMessage(ChatColor.GRAY + "" + i++ + ". " + ChatColor.WHITE + x[0] + ChatColor.GRAY + " - " + ChatColor.GOLD + x[1]);
            }
            return true;
        }
        if (n.equals("arena")) return adminCmd(s, a);
        if (!(s instanceof Player p)) {
            say(s, "Players only.");
            return true;
        }
        switch (n) {
            case "queue": {
                if (a.length == 0) {
                    queueMenu(p);
                    return true;
                }
                String m = a[0].toLowerCase();
                if (m.equals("leave")) leaveQueue(p, true);
                else if (m.matches("[1-4]v[1-4]") && m.charAt(0) == m.charAt(2)) joinQueue(p, m.charAt(0) - '0');
                else return false;
                return true;
            }
            case "leavequeue":
                leaveQueue(p, true);
                return true;
            case "maps":
                mapMenu(p);
                return true;
            case "practice":
                if (a.length == 0) queueMenu(p);
                else practice(p, a[0].toLowerCase());
                return true;
            case "lobby":
                if (inMatch.containsKey(p.getUniqueId())) forfeit(p);
                toLobby(p);
                return true;
            case "stats": {
                Player t = a.length > 0 ? Bukkit.getPlayerExact(a[0]) : p;
                if (t == null) say(p, "Player not found.");
                else stats(p, t);
                return true;
            }
            default:
                return false;
        }
    }

    boolean adminCmd(CommandSender s, String[] a) {
        if (a.length < 1) return false;
        if (!ready()) {
            say(s, "The arena world is not loaded.");
            return true;
        }
        switch (a[0].toLowerCase()) {
            case "build":
                if (a.length > 1) {
                    try {
                        aw().buildOne(Integer.parseInt(a[1]) - 1, s);
                    } catch (Exception ex) {
                        return false;
                    }
                } else {
                    say(s, "Building the lobby and all 8 maps. This takes a minute...");
                    aw().buildAll(s);
                }
                return true;
            case "list": {
                int i = 1;
                for (ArenaWorld.MapDef m : aw().maps)
                    s.sendMessage(ChatColor.GRAY + "" + i++ + ". " + ChatColor.WHITE + m.name + (m.busy ? ChatColor.RED + " (in match)" : ChatColor.GREEN + " (free)"));
                return true;
            }
            case "tp": {
                if (!(s instanceof Player p) || a.length < 2) return false;
                try {
                    p.teleport(aw().maps.get(Integer.parseInt(a[1]) - 1).center);
                } catch (Exception ex) {
                    return false;
                }
                return true;
            }
            case "lobby":
                if (s instanceof Player p) p.teleport(aw().lobby);
                return true;
            case "end": {
                if (a.length < 2) return false;
                try {
                    ArenaWorld.MapDef md = aw().maps.get(Integer.parseInt(a[1]) - 1);
                    for (Match m : new ArrayList<>(matches)) if (m.map == md) cleanup(m);
                    say(s, "Match on " + md.name + " ended.");
                } catch (Exception ex) {
                    return false;
                }
                return true;
            }
            default:
                return false;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        String n = c.getName().toLowerCase();
        if (n.equals("queue") && a.length == 1) o.addAll(Tab.of("1v1", "2v2", "3v3", "4v4", "leave"));
        else if (n.equals("practice") && a.length == 1) o.addAll(Tab.of("easy", "normal", "hard"));
        else if (n.equals("stats") && a.length == 1) o.addAll(Tab.players());
        else if (n.equals("arena")) {
            if (a.length == 1) o.addAll(Tab.of("build", "list", "tp", "lobby", "end"));
            else if (a.length == 2 && Set.of("build", "tp", "end").contains(a[0].toLowerCase()))
                for (int i = 1; i <= 8; i++) o.add(String.valueOf(i));
        }
        return Tab.filter(o, a);
    }
}
