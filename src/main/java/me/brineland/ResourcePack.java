package me.brineland;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.time.Duration;

/** Sends the Brineland resource pack (gun and skin models) to players. The SHA-1 is computed automatically from the download. */
public class ResourcePack implements Listener {

    final Brineland pl;
    volatile byte[] sha1;
    volatile boolean fetching;

    public ResourcePack(Brineland pl) {
        this.pl = pl;
        if (!pl.getConfig().getBoolean("resource-pack.enabled", true)) return;
        Bukkit.getPluginManager().registerEvents(this, pl);
        Bukkit.getScheduler().runTaskAsynchronously(pl, this::fetchHash);
        Bukkit.getScheduler().runTaskTimerAsynchronously(pl, this::fetchHash, 20L * 60 * 30, 20L * 60 * 30);
    }

    String url() {
        return pl.getConfig().getString("resource-pack.url", "");
    }

    void fetchHash() {
        if (fetching || url().isEmpty()) return;
        fetching = true;
        try {
            HttpClient c = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).connectTimeout(Duration.ofSeconds(15)).build();
            HttpResponse<InputStream> r = c.send(HttpRequest.newBuilder(URI.create(url())).timeout(Duration.ofSeconds(60)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() != 200) {
                pl.getLogger().warning("Resource pack download failed (HTTP " + r.statusCode() + "). Build the repo once so the release exists: " + url());
                return;
            }
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            try (InputStream in = r.body()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            sha1 = md.digest();
            pl.getLogger().info("Resource pack ready (SHA-1 computed).");
        } catch (Exception e) {
            pl.getLogger().warning("Could not fetch the resource pack: " + e.getMessage());
        } finally {
            fetching = false;
        }
    }

    void send(Player p) {
        byte[] h = sha1;
        if (h == null || !p.isOnline()) return;
        p.setResourcePack(url(), h, Component.text(pl.getConfig().getString("resource-pack.prompt", "Brineland Rivals resource pack (gun models)")),
                pl.getConfig().getBoolean("resource-pack.force", false));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            if (sha1 == null) Bukkit.getScheduler().runTaskAsynchronously(pl, () -> {
                fetchHash();
                Bukkit.getScheduler().runTask(pl, () -> send(p));
            });
            else send(p);
        }, 40L);
    }
}
