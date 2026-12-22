package dev.heartlink;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Кожен гравець прив'язує свій пристрій командою /heartlink link <ключ>.
 * Плагін шле стан здоров'я цього гравця на relay, relay пересилає на його ESP8266.
 */
public final class HeartLinkPlugin extends JavaPlugin implements Listener {

    private static final Pattern KEY_RE = Pattern.compile("[A-Za-z0-9]{16,64}");

    private HttpClient http;
    private BukkitTask task;
    private String relayUrl;
    private int timeoutMs;
    private long heartbeatMillis;

    private File dataFile;
    private final Map<UUID, String> links = new HashMap<>();

    private static final class Sent {
        String payload = "";
        long at = 0;
    }
    private final Map<UUID, Sent> sent = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "links.yml");
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        loadLinks();
        getServer().getPluginManager().registerEvents(this, this);
        start();
    }

    @Override
    public void onDisable() {
        if (task != null) task.cancel();
    }

    private void start() {
        if (task != null) task.cancel();
        reloadConfig();
        relayUrl = getConfig().getString("relay.url", "").replaceAll("/+$", "");
        timeoutMs = getConfig().getInt("relay.timeout-ms", 2000);
        heartbeatMillis = getConfig().getInt("heartbeat-seconds", 10) * 1000L;
        int interval = Math.max(1, getConfig().getInt("check-interval-ticks", 5));
        sent.clear();
        task = Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, interval);
    }

    // ---------- збереження прив'язок ----------

    private void loadLinks() {
        links.clear();
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        var sec = y.getConfigurationSection("links");
        if (sec == null) return;
        for (String k : sec.getKeys(false)) {
            try {
                links.put(UUID.fromString(k), sec.getString(k));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void saveLinks() {
        YamlConfiguration y = new YamlConfiguration();
        for (var e : links.entrySet()) y.set("links." + e.getKey(), e.getValue());
        try {
            getDataFolder().mkdirs();
            y.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Не вдалось зберегти links.yml: " + ex.getMessage());
        }
    }

    // ---------- відправка ----------

    private void tick() {
        long now = System.currentTimeMillis();
        for (var e : links.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null) continue; // офлайн-стан шлемо у PlayerQuitEvent
            String payload = buildPayload(p);
            Sent s = sent.computeIfAbsent(e.getKey(), k -> new Sent());
            boolean changed = !payload.equals(s.payload);
            boolean beat = heartbeatMillis > 0 && now - s.at >= heartbeatMillis;
            if (!changed && !beat) continue;
            s.payload = payload;
            s.at = now;
            send(e.getValue(), payload, p.getUniqueId());
        }
    }

    private static String buildPayload(Player p) {
        AttributeInstance maxAttr = p.getAttribute(Attribute.MAX_HEALTH);
        double max = maxAttr != null ? maxAttr.getValue() : 20.0;
        double health = p.isDead() ? 0 : p.getHealth();
        return String.format(Locale.ROOT,
                "{\"online\":true,\"health\":%.1f,\"max\":%.1f,\"absorption\":%.1f}",
                health, max, p.getAbsorptionAmount());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        String key = links.get(e.getPlayer().getUniqueId());
        sent.remove(e.getPlayer().getUniqueId());
        if (key != null) send(key, "{\"online\":false,\"health\":0,\"max\":20,\"absorption\":0}", null);
    }

    /** Асинхронно, щоб не блокувати основний потік. notify != null -> повідомити гравця, якщо ключ невідомий. */
    private void send(String key, String json, UUID notify) {
        if (relayUrl.isEmpty()) return;
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(URI.create(relayUrl + "/push"))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .header("X-Device-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
        } catch (IllegalArgumentException ex) {
            getLogger().warning("Некоректний relay.url у config.yml");
            return;
        }
        http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).thenAccept(r -> {
            if (r.statusCode() == 404 && notify != null) {
                Bukkit.getScheduler().runTask(this, () -> {
                    Player p = Bukkit.getPlayer(notify);
                    if (p != null && sent.containsKey(notify)) {
                        p.sendMessage(msg("messages.unknown-device"));
                        sent.remove(notify);
                        links.remove(notify);
                        saveLinks();
                    }
                });
            }
        }).exceptionally(ex -> null);
    }

    // ---------- команди ----------

    private String msg(String path) {
        return ChatColor.translateAlternateColorCodes('&', getConfig().getString(path, path));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("§7/heartlink <link <ключ>|unlink|status|reload>");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "link" -> {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("Тільки для гравців.");
                    return true;
                }
                if (args.length != 2 || !KEY_RE.matcher(args[1]).matches()) {
                    p.sendMessage(msg("messages.bad-key"));
                    return true;
                }
                links.put(p.getUniqueId(), args[1]);
                sent.remove(p.getUniqueId());
                saveLinks();
                p.sendMessage(msg("messages.linked"));
            }
            case "unlink" -> {
                if (!(sender instanceof Player p)) return true;
                if (links.remove(p.getUniqueId()) != null) saveLinks();
                sent.remove(p.getUniqueId());
                p.sendMessage(msg("messages.unlinked"));
            }
            case "status" -> {
                if (!(sender instanceof Player p)) return true;
                String key = links.get(p.getUniqueId());
                p.sendMessage(key == null ? "§eПристрій не прив'язано."
                        : "§aПрив'язано пристрій …" + key.substring(key.length() - 4));
            }
            case "reload" -> {
                if (!sender.hasPermission("heartlink.admin")) {
                    sender.sendMessage("§cНемає прав.");
                    return true;
                }
                start();
                sender.sendMessage("§aHeartLink: конфіг перезавантажено.");
            }
            default -> sender.sendMessage("§7/heartlink <link <ключ>|unlink|status|reload>");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            List<String> l = new ArrayList<>(List.of("link", "unlink", "status"));
            if (sender.hasPermission("heartlink.admin")) l.add("reload");
            return l.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        return List.of();
    }
}
