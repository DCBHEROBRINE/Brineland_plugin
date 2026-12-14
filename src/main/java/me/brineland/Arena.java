package me.brineland;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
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

import java.util.*;

/** Matchmaking and rounds like Rivals: queue for 1v1 / 2v2 / 3v3, first team to win the rounds wins the match. */
public class Arena implements Listener, CommandExecutor, TabCompleter {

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
    }

    static class QG implements InventoryHolder {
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
        for (int i = 1; i <= 3; i++) queues.put(i, new ArrayDeque<>());
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"queue", "leavequeue", "lobby", "stats", "top", "arena"}) {
            PluginCommand pc = pl.getCommand(c);
            if (pc == null) continue;
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTaskTimer(pl, this::tryStartAll, 40, 40);
    }

    // ------------------------------------------------------------ helpers
    FileConfigurationShim cfg() {
        return new FileConfigurationShim();
    }

    /** tiny wrapper so the numbers come from config.yml with defaults. */
    final class FileConfigurationShim {
        int i(String k, int def) {
            return pl.getConfig().getInt("arena." + k, def);
        }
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
        m.setItemModel(new NamespacedKey("brineland", model));
        m.getPersistentDataContainer().set(LOBBY, PersistentDataType.STRING, action);
        it.setItemMeta(m);
        return it;
    }

    void lobbyKit(Player p) {
        p.getInventory().clear();
        p.getInventory().setItem(0, lobbyItem(Material.COMPASS, "ui_queue", ChatColor.RED + "" + ChatColor.BOLD + "Find a Match", "queue"));
        p.getInventory().setItem(1, lobbyItem(Material.EMERALD, "ui_shop", ChatColor.GOLD + "" + ChatColor.BOLD + "Armory", "shop"));
        p.getInventory().setItem(2, lobbyItem(Material.BOOK, "ui_stats", ChatColor.AQUA + "" + ChatColor.BOLD + "Your Stats", "stats"));
        p.getInventory().setHeldItemSlot(0);
    }

    public void toLobby(Player p) {
        leaveQueue(p, false);
        if (!ready()) return;
        p.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
        p.setGameMode(GameMode.ADVENTURE);
        p.setHealth(p.getMaxHealth());
        p.setFoodLevel(20);
        for (PotionEffect ef : new ArrayList<>(p.getActivePotionEffects())) {
            if (pl.auth != null && pl.auth.isLocked(p)) break;
            p.removePotionEffect(ef.getType());
        }
        p.setFireTicks(0);
        p.teleport(aw().lobby);
        lobbyKit(p);
    }

    // ------------------------------------------------------------ queue
    void queueMenu(Player p) {
        QG g = new QG();
        g.inv = Bukkit.createInventory(g, 27, ChatColor.DARK_GRAY + "Find a match");
        String[] names = {"1 v 1 Duel", "2 v 2", "3 v 3"};
        Material[] mats = {Material.IRON_SWORD, Material.DIAMOND_SWORD, Material.NETHERITE_SWORD};
        for (int i = 1; i <= 3; i++) {
            ItemStack it = new ItemStack(mats[i - 1]);
            ItemMeta m = it.getItemMeta();
            m.setDisplayName(ChatColor.GREEN + "" + ChatColor.BOLD + names[i - 1]);
            m.setLore(Arrays.asList(ChatColor.GRAY + "In queue: " + queues.get(i).size(), ChatColor.YELLOW + "Click to join",
                    ChatColor.GRAY + "First to " + cfg().i("rounds-to-win", 3) + " rounds wins."));
            it.setItemMeta(m);
            g.inv.setItem(8 + i * 2, it);
        }
        ItemStack b = new ItemStack(Material.BARRIER);
        ItemMeta bm = b.getItemMeta();
        bm.setDisplayName(ChatColor.RED + "Leave queue");
        b.setItemMeta(bm);
        g.inv.setItem(22, b);
        p.openInventory(g.inv);
    }

    @EventHandler
    public void onQueueClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof QG)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        int s = e.getSlot();
        p.closeInventory();
        if (s == 10) joinQueue(p, 1);
        else if (s == 12) joinQueue(p, 2);
        else if (s == 14) joinQueue(p, 3);
        else if (s == 22) leaveQueue(p, true);
    }

    @EventHandler
    public void onQueueDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof QG) e.setCancelled(true);
    }

    void joinQueue(Player p, int size) {
        if (!ready()) {
            say(p, "The arena is not ready yet.");
            return;
        }
        if (pl.auth != null && pl.auth.isLocked(p)) {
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
        for (int i = 1; i <= 3; i++) tryStart(i);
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
            startMatch(free.get(rnd.nextInt(free.size())), picked, size);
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

    List<Player> members(Match m) {
        List<Player> l = new ArrayList<>();
        for (UUID u : m.a) if (!m.left.contains(u) && Bukkit.getPlayer(u) != null) l.add(Bukkit.getPlayer(u));
        for (UUID u : m.b) if (!m.left.contains(u) && Bukkit.getPlayer(u) != null) l.add(Bukkit.getPlayer(u));
        return l;
    }

    void beginRound(Match m) {
        m.round++;
        m.state = "COUNTDOWN";
        m.counter = cfg().i("countdown-seconds", 5);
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
            p.teleport(l);
            pl.guns.giveLoadout(p);
            m.alive.add(p.getUniqueId());
        }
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
                    m.timeLeft = cfg().i("round-seconds", 120);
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
        int n = 0;
        for (UUID u : teamA ? m.a : m.b) if (m.alive.contains(u)) n++;
        return n;
    }

    double hp(Match m, boolean teamA) {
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
        boolean allA = true, allB = true;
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
        int need = cfg().i("rounds-to-win", 3);
        for (Player p : members(m)) {
            boolean a = teamA(m, p.getUniqueId());
            if (winner < 0) title(p, "DRAW", "Nobody scored", NamedTextColor.GRAY);
            else if ((winner == 0) == a) {
                title(p, "ROUND WON", m.scoreA + " - " + m.scoreB, NamedTextColor.GREEN);
                pl.data.addCoins(p.getUniqueId(), cfg().i("coins-round-win", 15));
            } else title(p, "ROUND LOST", m.scoreA + " - " + m.scoreB, NamedTextColor.RED);
            p.setGameMode(GameMode.ADVENTURE);
        }
        if (m.scoreA >= need || m.scoreB >= need) {
            m.over = true;
            m.counter = 6;
            finish(m, m.scoreA >= need ? 0 : 1);
        }
    }

    void finish(Match m, int winnerTeam) {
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
                int coins = win ? cfg().i("coins-win", 60) : cfg().i("coins-loss", 20);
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
        List<UUID> all = new ArrayList<>(m.a);
        all.addAll(m.b);
        for (UUID u : all) {
            inMatch.remove(u);
            Player p = Bukkit.getPlayer(u);
            if (p != null && p.isOnline() && !m.left.contains(u)) {
                pl.guns.syncDurability(p);
                toLobby(p);
            }
        }
        m.map.busy = false;
        matches.remove(m);
    }

    void forfeit(Player p) {
        Match m = inMatch.remove(p.getUniqueId());
        if (m == null) return;
        pl.guns.syncDurability(p);
        m.left.add(p.getUniqueId());
        m.alive.remove(p.getUniqueId());
        pl.data.addStat(p.getUniqueId(), "deaths", 0);
        pl.data.setElo(p.getUniqueId(), pl.data.elo(p.getUniqueId()) - 8);
        checkRoundEnd(m);
        if (m.state.equals("ENDING") && m.over) return;
        if (members(m).isEmpty()) cleanup(m);
    }

    void eliminate(Match m, Player victim, UUID killer) {
        UUID v = victim.getUniqueId();
        if (!m.alive.remove(v)) return;
        pl.data.addStat(v, "deaths", 1);
        Player k = killer == null ? null : Bukkit.getPlayer(killer);
        String text;
        if (k != null && !k.equals(victim) && inMatch.get(k.getUniqueId()) == m) {
            m.kills.merge(k.getUniqueId(), 1, Integer::sum);
            pl.data.addStat(k.getUniqueId(), "kills", 1);
            pl.data.addCoins(k.getUniqueId(), cfg().i("coins-kill", 10));
            k.playSound(k.getLocation(), "entity.experience_orb.pickup", 1f, 1.2f);
            k.sendActionBar(Component.text("Eliminated " + victim.getName() + "  +" + cfg().i("coins-kill", 10) + " coins", NamedTextColor.GOLD));
            text = ChatColor.GREEN + k.getName() + ChatColor.GRAY + " eliminated " + ChatColor.RED + victim.getName();
        } else text = ChatColor.RED + victim.getName() + ChatColor.GRAY + " was eliminated";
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

    // ------------------------------------------------------------ scoreboard
    void board(Player p, Match m) {
        Scoreboard sb = m.boards.computeIfAbsent(p.getUniqueId(), k -> Bukkit.getScoreboardManager().getNewScoreboard());
        Objective o = sb.getObjective("rivals");
        if (o == null) {
            o = sb.registerNewObjective("rivals", Criteria.DUMMY, Component.text("RIVALS", NamedTextColor.GOLD));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        }
        for (String e : new ArrayList<>(sb.getEntries())) sb.resetScores(e);
        boolean a = teamA(m, p.getUniqueId());
        int mine = a ? m.scoreA : m.scoreB, theirs = a ? m.scoreB : m.scoreA;
        int t = Math.max(0, m.timeLeft);
        String[] lines = {
                ChatColor.GRAY + "Map: " + ChatColor.WHITE + m.map.name,
                ChatColor.GRAY + "Round " + ChatColor.WHITE + m.round + ChatColor.GRAY + " (first to " + cfg().i("rounds-to-win", 3) + ")",
                ChatColor.GREEN + "You " + ChatColor.WHITE + mine + ChatColor.GRAY + " - " + ChatColor.WHITE + theirs + ChatColor.RED + " Them",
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
        UUID attacker = null;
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
        if (t.getY() < ArenaWorld.LOBBY_Y - 15 && ready()) {
            p.teleport(aw().lobby);
            return;
        }
        if (e.getFrom().getBlockX() == t.getBlockX() && e.getFrom().getBlockZ() == t.getBlockZ()) return;
        if (t.getBlockZ() >= -18 && t.getBlockZ() <= -14 && t.getY() < ArenaWorld.LOBBY_Y + 3) {
            int size = Math.abs(t.getBlockX() + 14) <= 2 ? 1 : Math.abs(t.getBlockX()) <= 2 ? 2 : Math.abs(t.getBlockX() - 14) <= 2 ? 3 : 0;
            long now = System.currentTimeMillis();
            if (size > 0 && !queued.containsKey(p.getUniqueId()) && padCd.getOrDefault(p.getUniqueId(), 0L) < now) {
                padCd.put(p.getUniqueId(), now + 4000);
                joinQueue(p, size);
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
        if (pl.auth != null && pl.auth.isLocked(p)) return;
        switch (a) {
            case "queue": queueMenu(p); break;
            case "shop": pl.armory.main(p); break;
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
                else if (m.matches("[1-3]v[1-3]")) joinQueue(p, m.charAt(0) - '0');
                else return false;
                return true;
            }
            case "leavequeue":
                leaveQueue(p, true);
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
        if (n.equals("queue") && a.length == 1) o.addAll(Tab.of("1v1", "2v2", "3v3", "leave"));
        else if (n.equals("stats") && a.length == 1) o.addAll(Tab.players());
        else if (n.equals("arena")) {
            if (a.length == 1) o.addAll(Tab.of("build", "list", "tp", "lobby", "end"));
            else if (a.length == 2 && Set.of("build", "tp", "end").contains(a[0].toLowerCase()))
                for (int i = 1; i <= 8; i++) o.add(String.valueOf(i));
        }
        return Tab.filter(o, a);
    }
}
