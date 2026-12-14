package de.oppermann.mcnet.lobby;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.lobby.bridge.ProxyBridge;
import de.oppermann.mcnet.lobby.parkour.Parkour;
import de.oppermann.mcnet.lobby.parkour.ParkourHost;
import de.oppermann.mcnet.lobby.ui.Dialogs;
import de.oppermann.mcnet.lobby.ui.Gui;
import de.oppermann.mcnet.lobby.ui.Hud;
import de.oppermann.mcnet.lobby.ui.Lang;
import de.oppermann.mcnet.lobby.ui.Menus;
import de.oppermann.mcnet.lobby.ui.Text;
import de.oppermann.mcnet.lobby.world.LobbyObjects;
import de.oppermann.mcnet.lobby.world.WorldObjects;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.File;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * mcnet-Lobby: Server-Kompass, Spawn & Schutz, Doppelsprung, Admin-Menü und
 * Setup-Dialog. Spricht über "mcnet:main" mit dem mcnet-Plugin auf Velocity.
 */
public final class LobbyPlugin extends JavaPlugin implements Listener, PluginMessageListener, ParkourHost {

  public static final String CHANNEL = "mcnet:main";
  static final int COMPASS_SLOT = 4;
  static final int ADMIN_SLOT = 8;

  private ProxyBridge bridge;
  private Menus menus;
  private Dialogs dialogs;
  private LobbyConfig config;
  private WorldObjects objects;
  private Parkour parkour;
  private final Hud hud = new Hud();
  private final Map<UUID, Location> pos1 = new ConcurrentHashMap<>();
  private final Map<UUID, Location> pos2 = new ConcurrentHashMap<>();

  /** Von Velocity gemeldete Infos pro Spieler (admin, dialogs, …). */
  private final Map<UUID, Map<String, Object>> meta = new ConcurrentHashMap<>();
  private final Set<UUID> builders = ConcurrentHashMap.newKeySet();

  @Override
  public void onEnable() {
    config = new LobbyConfig(new File(getDataFolder(), "lobby.properties"), getLogger());
    bridge = new ProxyBridge(this);
    menus = new Menus(this);
    dialogs = new Dialogs(this);

    Messenger messenger = Bukkit.getMessenger();
    messenger.registerOutgoingPluginChannel(this, CHANNEL);
    messenger.registerIncomingPluginChannel(this, CHANNEL, this);
    Bukkit.getPluginManager().registerEvents(this, this);

    command("menu", (s, a) -> menus.serverMenus().openServers(s));
    command("adminmenu", (s, a) -> menus.openAdmin(s));
    command("build", (s, a) -> withAdmin(s, () -> toggleBuild(s)));
    command("lobbyop", (s, a) -> withAdmin(s, () -> {
      if (a.length != 1 || !a[0].matches("[A-Za-z0-9_]{1,16}")) {
        s.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.benutzung_lobbyop"));
        return;
      }
      opInLobby(s, a[0]);
    }));

    objects = new WorldObjects(this, new LobbyObjects(new File(getDataFolder(), "objects.json"),
        getLogger()));
    objects.start();
    hud.init();
    parkour = new Parkour(this, new File(getDataFolder(), "parkour.json"), getLogger());
    parkour.start();
    command("parkour", this::parkourCommand);
    command("npc", (s, a) -> objectsCommand(s, prepend("npc", a)));
    command("portal", (s, a) -> objectsCommand(s, prepend("portal", a)));
    command("warp", (s, a) -> objectsCommand(s, prepend("warp", a)));

    Bukkit.getScheduler().runTaskTimer(this, this::applyWorldLock, 20L, 200L);
    getLogger().info("mcnet-lobby aktiv");
  }

  private interface PlayerCommand {
    void run(Player p, String[] args);
  }

  private void command(String name, PlayerCommand handler) {
    PluginCommand cmd = getCommand(name);
    if (cmd == null) {
      getLogger().warning("Befehl fehlt in plugin.yml: " + name);
      return;
    }
    cmd.setExecutor(new CommandExecutor() {
      @Override
      public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player p) {
          Lang.run(p, () -> handler.run(p, args));
        } else {
          sender.sendRichMessage(I18n.tr("lobbyplugin.nur_im_spiel"));
        }
        return true;
      }
    });
  }

  // ---------------------------------------------------------------- Zugriff für Menüs/Dialoge

  public ProxyBridge bridge() {
    return bridge;
  }

  public Dialogs dialogs() {
    return dialogs;
  }

  public LobbyConfig config() {
    return config;
  }

  public Hud hud() {
    return hud;
  }

  public WorldObjects objects() {
    return objects;
  }

  public Parkour parkour() {
    return parkour;
  }

  public Menus menus() {
    return menus;
  }

  /** /parkour – Strecken-Menü; /parkour leave; /parkour create <name> (Admins). */
  private void parkourCommand(Player p, String[] a) {
    String op = a.length > 0 ? a[0].toLowerCase(java.util.Locale.ROOT) : "";
    switch (op) {
      case "leave", "quit", "aufgeben" -> {
        if (parkour.isRunning(p)) {
          parkour.abort(p, "aufgegeben.");
        } else {
          p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.du_bist_gerade_in_keinem"));
        }
      }
      case "create" -> withAdmin(p, () -> {
        String name = String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length));
        try {
          Parkour.Course c = parkour.create(name, p.getLocation());
          p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.strecke_angelegt_start_liegt_da", "name", Text.esc(c.name)));
          menus.parkourMenus().openCourse(p, c.id);
        } catch (IllegalArgumentException e) {
          p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.text", "message", Text.esc(e.getMessage())));
        }
      });
      default -> menus.parkourMenus().openParkour(p);
    }
  }

  private static String[] prepend(String first, String[] rest) {
    String[] out = new String[rest.length + 1];
    out[0] = first;
    System.arraycopy(rest, 0, out, 1, rest.length);
    return out;
  }

  public String selectionInfo(Player p, int which) {
    Location l = (which == 1 ? pos1 : pos2).get(p.getUniqueId());
    return l == null ? I18n.tr("lobbyplugin.noch_nicht_gesetzt")
        : I18n.tr("lobbyplugin.gesetzt", "blockX", l.getBlockX(), "blockY", l.getBlockY(), "blockZ", l.getBlockZ());
  }

  /**
   * /npc, /portal und /warp – auch vom Admin-Menü genutzt.
   * Nur "/warp &lt;name&gt;" und "/warp list" dürfen alle, der Rest nur Admins.
   */
  public void objectsCommand(Player p, String[] a) {
    String kind = a[0];
    String op = a.length > 1 ? a[1].toLowerCase(java.util.Locale.ROOT) : "";
    if (kind.equals("warp") && !op.equals("set") && !op.equals("remove")) {
      if (op.isEmpty() || op.equals("list")) {
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.orte", "value", (objects.data.warps.isEmpty() ? "–"
            : String.join(", ", objects.data.warps.keySet()))));
        return;
      }
      LobbyObjects.Loc w = objects.data.warps.get(op);
      Location l = w == null ? null : w.toLocation();
      if (l == null) {
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.den_ort_gibt_es_nicht"));
        return;
      }
      p.setFallDistance(0f);
      p.teleport(l);
      return;
    }
    withAdmin(p, () -> {
      try {
        runObjectsCommand(p, kind, op, a);
      } catch (IllegalArgumentException e) {
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.text", "message", Text.esc(e.getMessage())));
      }
    });
  }

  private void runObjectsCommand(Player p, String kind, String op, String[] a) {
    String arg = a.length > 2 ? a[2] : null;
    switch (kind + " " + op) {
      case "npc create" -> {
        if (arg == null) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.benutzung_npc_create_server_warp"));
        }
        String skin = a.length > 3 ? a[3] : p.getName();
        if (!skin.matches("[A-Za-z0-9_]{1,16}")) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.ungueltiger_skin_name"));
        }
        String id = objects.createNpc(p.getLocation(), skin, LobbyObjects.Target.parse(arg));
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.npc_erstellt_tipp_einen_schritt", "id", id));
      }
      case "npc remove", "npc skin", "npc target" -> {
        LobbyObjects.Npc n = objects.npcNear(p.getLocation());
        if (n == null) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.kein_npc_in_deiner_naehe"));
        }
        if (op.equals("remove")) {
          objects.remove(n.id);
          p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.npc_geloescht", "id", n.id));
        } else if (arg == null) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.wert_fehlt"));
        } else if (op.equals("skin")) {
          if (!arg.matches("[A-Za-z0-9_]{1,16}")) {
            throw new IllegalArgumentException(I18n.tr("lobbyplugin.ungueltiger_skin_name"));
          }
          objects.setNpcSkin(n.id, arg);
          p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.skin_geaendert"));
        } else {
          objects.setTarget(n.id, LobbyObjects.Target.parse(arg));
          p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.ziel_geaendert"));
        }
      }
      case "portal pos1", "portal pos2" -> {
        Location l = p.getLocation();
        (op.equals("pos1") ? pos1 : pos2).put(p.getUniqueId(), l);
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.ecke_gesetzt_block_in_dem", "charAt", op.charAt(3), "blockX", l.getBlockX(), "blockY", l.getBlockY(), "blockZ", l.getBlockZ()));
      }
      case "portal create" -> {
        Location a1 = pos1.get(p.getUniqueId());
        Location a2 = pos2.get(p.getUniqueId());
        if (a1 == null || a2 == null) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.erst_ecke_1_und_ecke"));
        }
        if (arg == null) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.benutzung_portal_create_server_warp"));
        }
        String id = objects.createPortal(a1, a2, LobbyObjects.Target.parse(arg));
        pos1.remove(p.getUniqueId());
        pos2.remove(p.getUniqueId());
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.portal_erstellt", "id", id));
      }
      case "portal remove" -> {
        LobbyObjects.Portal po = objects.portalAt(p.getLocation());
        if (po == null) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.stell_dich_in_portal_du"));
        }
        objects.remove(po.id);
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.portal_geloescht", "id", po.id));
      }
      case "warp set" -> {
        if (arg == null || !arg.toLowerCase(java.util.Locale.ROOT).matches("[a-z0-9_\\-]{1,24}")) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.name_a_z_0_9"));
        }
        objects.setWarp(arg.toLowerCase(java.util.Locale.ROOT), p.getLocation());
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.ort_gespeichert_ziel_fuer_portale", "ROOT", arg.toLowerCase(java.util.Locale.ROOT), "ROOT2", arg.toLowerCase(java.util.Locale.ROOT)));
      }
      case "warp remove" -> {
        if (arg == null || !objects.data.warps.containsKey(arg.toLowerCase(java.util.Locale.ROOT))) {
          throw new IllegalArgumentException(I18n.tr("lobbyplugin.den_ort_gibt_es_nicht_2"));
        }
        objects.remove(arg.toLowerCase(java.util.Locale.ROOT));
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.ort_geloescht"));
      }
      default -> throw new IllegalArgumentException(switch (kind) {
        case "npc" -> I18n.tr("lobbyplugin.befehle_npc_create_remove_skin");
        case "portal" -> I18n.tr("lobbyplugin.befehle_portal_pos1_pos2_create");
        default -> I18n.tr("lobbyplugin.befehle_warp_list_set_remove");
      });
    }
  }

  public boolean isAdmin(Player p) {
    Map<String, Object> m = meta.get(p.getUniqueId());
    return m != null && Boolean.TRUE.equals(m.get("admin"));
  }

  /** Admins und Moderatoren. */
  boolean isStaff(Player p) {
    Map<String, Object> m = meta.get(p.getUniqueId());
    return m != null && (Boolean.TRUE.equals(m.get("admin")) || Boolean.TRUE.equals(m.get("staff")));
  }

  /** Hinweis, falls der Spieler stummgeschaltet ist (sonst null). */
  String muted(Player p) {
    Map<String, Object> m = meta.get(p.getUniqueId());
    Object v = m == null ? null : m.get("muted");
    return v == null ? null : String.valueOf(v);
  }

  @Override
  public Plugin plugin() {
    return this;
  }

  @Override
  public void sendToProxy(Player p, String action, Map<String, Object> params) {
    bridge().request(p, action, params, null);
  }

  @Override
  public boolean isBuilder(Player p) {
    return builders.contains(p.getUniqueId());
  }

  @Override
  public void later(Runnable r, long ticks) {
    Bukkit.getScheduler().runTaskLater(this, I18n.carry(r), ticks); // Sprache des Auslösers mitnehmen
  }

  /** Holt frische Infos von Velocity (z. B. nach Rechteänderungen) und ruft dann then auf. */
  public void withMeta(Player p, Consumer<Map<String, Object>> then) {
    bridge.request(p, "meta", null, m -> {
      boolean wasStaff = isStaff(p);
      meta.put(p.getUniqueId(), m);
      if (wasStaff != isStaff(p) && !isBuilder(p) && !parkour.isRunning(p)) {
        giveItems(p);
      }
      then.accept(m);
    });
  }

  void withAdmin(Player p, Runnable action) {
    withMeta(p, m -> {
      if (Boolean.TRUE.equals(m.get("admin"))) {
        action.run();
      } else {
        p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.nur_fuer_admins"));
      }
    });
  }

  @SuppressWarnings("deprecation") public // getOfflinePlayer(String) – reicht für OP per Name
  void opInLobby(Player by, String name) {
    withAdmin(by, () -> {
      OfflinePlayer target = Bukkit.getOfflinePlayer(name);
      target.setOp(true);
      by.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.ist_jetzt_op_in_lobby", "name", name));
    });
  }

  public void toggleBuild(Player p) {
    parkour.abort(p, "Baumodus.");
    if (builders.remove(p.getUniqueId())) {
      p.setGameMode(GameMode.ADVENTURE);
      giveItems(p);
      p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.baumodus_aus"));
    } else {
      builders.add(p.getUniqueId());
      p.getInventory().clear();
      p.setGameMode(GameMode.CREATIVE);
      p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.baumodus_an_schutz_fuer_dich"));
    }
  }

  /** Zeit und Wetter festhalten (läuft alle 10 s). */
  public void applyWorldLock() {
    long t = config.timeLock();
    boolean clear = config.clearWeather();
    for (World w : Bukkit.getWorlds()) {
      if (t >= 0) {
        try {
          w.setTime(t);
        } catch (IllegalArgumentException noClock) {
          // Paper 26.x: Welten ohne eigene Uhr (z. B. Nether) haben keine Tageszeit
        }
      }
      if (clear) {
        w.setStorm(false);
        w.setThundering(false);
      }
    }
  }

  // ---------------------------------------------------------------- Messaging

  @Override
  public void onPluginMessageReceived(String channel, Player player, byte[] message) {
    if (CHANNEL.equals(channel)) {
      bridge.receive(player, message);
    }
  }

  // ---------------------------------------------------------------- Join / Items

  /** Normale Lobby-Gegenstände (nach dem Parkour). */
  @Override
  public void restoreItems(Player p) {
    if (p.isOnline() && !isBuilder(p)) {
      giveItems(p);
    }
  }

  private void giveItems(Player p) {
    PlayerInventory inv = p.getInventory();
    inv.clear();
    inv.setItem(COMPASS_SLOT, Text.item(Material.COMPASS, I18n.tr("lobbyplugin.server"),
        I18n.tr("lobbyplugin.rechtsklick_serverauswahl")));
    if (isAdmin(p)) {
      inv.setItem(ADMIN_SLOT, Text.item(Material.NETHER_STAR, I18n.tr("lobbyplugin.admin"),
          I18n.tr("lobbyplugin.rechtsklick_admin_menue")));
    } else if (isStaff(p)) {
      inv.setItem(ADMIN_SLOT, Text.item(Material.NETHER_STAR, I18n.tr("lobbyplugin.moderation"),
          I18n.tr("lobbyplugin.rechtsklick_spieler_reports_strafen")));
    }
    inv.setHeldItemSlot(COMPASS_SLOT);
  }

  private void toSpawn(Player p) {
    Location spawn = config.spawn();
    p.setFallDistance(0f);
    p.teleport(spawn);
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent e) {
    Lang.run(e.getPlayer(), () -> {
      Player p = e.getPlayer();
      builders.remove(p.getUniqueId());
      toSpawn(p);
      p.setGameMode(GameMode.ADVENTURE);
      p.setFoodLevel(20);
      p.setSaturation(20f);
      p.setAllowFlight(config.doubleJump());
      giveItems(p);
      hud.show(p);
      // Velocity nach Rechten fragen (kurz warten, bis die Verbindung steht)
      later(() -> {
        if (p.isOnline()) {
          withMeta(p, m -> {
            giveItems(p);
            if (m.get("setup") != null) {
              welcomeSetup(p, String.valueOf(m.get("setup")));
            }
          });
        }
      }, 10L);
    });
  }

  /** Admins sehen den Einrichtungs-Assistenten, bis er erledigt oder ausgeblendet ist (pro Neustart einmal offen). */
  private final java.util.Set<UUID> setupShown = java.util.concurrent.ConcurrentHashMap.newKeySet();

  private void welcomeSetup(Player p, String progress) {
    p.sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.einrichtung_weiter_einrichten_ausblenden", "progress", Text.esc(progress)));
    if (setupShown.add(p.getUniqueId())) {
      later(() -> {
        if (p.isOnline()) {
          menus().setupMenus().openSetup(p);
        }
      }, 40L);
    }
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent e) {
    UUID id = e.getPlayer().getUniqueId();
    meta.remove(id);
    builders.remove(id);
    bridge.forget(id);
    Lang.forget(id);
    objects.forget(id);
    pos1.remove(id);
    pos2.remove(id);
    parkour.forget(id);
  }

  @EventHandler
  public void onTeleport(PlayerTeleportEvent e) {
    Lang.run(e.getPlayer(), () -> {
      parkour.onTeleport(e.getPlayer());
    });
  }

  /** Stummgeschaltete Spieler: in der Lobby wird ihr Chat ganz geblockt. */
  @EventHandler(priority = EventPriority.LOWEST)
  public void onChat(AsyncChatEvent e) {
    Lang.run(e.getPlayer(), () -> {
      String m = muted(e.getPlayer());
      if (m != null) {
        e.setCancelled(true);
        e.getPlayer().sendRichMessage(Text.PREFIX + I18n.tr("lobbyplugin.text_2", "m", Text.esc(m)));
      }
    });
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onInteract(PlayerInteractEvent e) {
    Lang.run(e.getPlayer(), () -> {
      if (e.getHand() == EquipmentSlot.OFF_HAND) {
        return;
      }
      Player p = e.getPlayer();
      ItemStack item = e.getItem();
      Action a = e.getAction();
      boolean use = a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK;
      if (use && item != null && !isBuilder(p)) {
        if (parkour.onItem(p, item.getType())) {
          e.setCancelled(true);
          return;
        }
        if (item.getType() == Material.COMPASS) {
          e.setCancelled(true);
          menus.serverMenus().openServers(p);
          return;
        }
        if (item.getType() == Material.NETHER_STAR) {
          e.setCancelled(true);
          menus.openAdmin(p);
          return;
        }
      }
      if (a == Action.PHYSICAL && !isBuilder(p)) {
        e.setCancelled(true); // kein Feld-Zertrampeln o. Ä.
      }
    });
  }

  // ---------------------------------------------------------------- Menü-Klicks & Inventarschutz

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onClick(InventoryClickEvent e) {
    Lang.run(e.getWhoClicked(), () -> {
      HumanEntity who = e.getWhoClicked();
      if (!(who instanceof Player p)) {
        return;
      }
      InventoryHolder holder = e.getInventory().getHolder();
      if (holder instanceof Gui gui) {
        e.setCancelled(true);
        int raw = e.getRawSlot();
        if (raw >= 0 && raw < gui.size()) {
          gui.click(p, raw, e.isShiftClick());
        }
        return;
      }
      if (!isBuilder(p)) {
        e.setCancelled(true);
      }
    });
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onDrag(InventoryDragEvent e) {
    if (e.getInventory().getHolder() instanceof Gui
        || (e.getWhoClicked() instanceof Player p && !isBuilder(p))) {
      e.setCancelled(true);
    }
  }

  @EventHandler
  public void onDrop(PlayerDropItemEvent e) {
    if (!isBuilder(e.getPlayer())) {
      e.setCancelled(true);
    }
  }

  @EventHandler
  public void onSwap(PlayerSwapHandItemsEvent e) {
    if (!isBuilder(e.getPlayer())) {
      e.setCancelled(true);
    }
  }

  @EventHandler
  public void onPickup(PlayerAttemptPickupItemEvent e) {
    if (!isBuilder(e.getPlayer())) {
      e.setCancelled(true);
    }
  }

  // ---------------------------------------------------------------- Welt-Schutz

  @EventHandler
  public void onBreak(BlockBreakEvent e) {
    if (!isBuilder(e.getPlayer())) {
      e.setCancelled(true);
    }
  }

  @EventHandler
  public void onPlace(BlockPlaceEvent e) {
    if (!isBuilder(e.getPlayer())) {
      e.setCancelled(true);
    }
  }

  @EventHandler
  public void onEntityInteract(PlayerInteractEntityEvent e) {
    Lang.run(e.getPlayer(), () -> {
      if (objects.isNpc(e.getRightClicked())) {
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.OFF_HAND) {
          objects.clickNpc(e.getPlayer(), e.getRightClicked());
        }
        return;
      }
      if (!isBuilder(e.getPlayer())) {
        e.setCancelled(true);
      }
    });
  }

  @EventHandler
  public void onArmorStand(PlayerArmorStandManipulateEvent e) {
    if (!isBuilder(e.getPlayer())) {
      e.setCancelled(true);
    }
  }

  @EventHandler
  public void onHangingBreak(HangingBreakByEntityEvent e) {
    Entity remover = e.getRemover();
    if (!(remover instanceof Player p) || !isBuilder(p)) {
      e.setCancelled(true);
    }
  }

  @EventHandler
  public void onDamage(EntityDamageEvent e) {
    Lang.run(e.getEntity(), () -> {
      if (objects.isNpc(e.getEntity())) {
        e.setCancelled(true);
        if (e instanceof EntityDamageByEntityEvent by && by.getDamager() instanceof Player p
            && !isBuilder(p)) {
          objects.clickNpc(p, e.getEntity()); // Linksklick zählt auch
        }
        return;
      }
      if (e.getEntity() instanceof Player p) {
        e.setCancelled(true);
        if (e.getCause() == EntityDamageEvent.DamageCause.VOID) {
          toSpawn(p);
        }
      }
    });
  }

  @EventHandler
  public void onHunger(FoodLevelChangeEvent e) {
    if (e.getEntity() instanceof Player) {
      e.setCancelled(true);
    }
  }

  // ---------------------------------------------------------------- Void & Doppelsprung

  @EventHandler
  @SuppressWarnings("deprecation") // isOnGround() meldet der Client – für den Doppelsprung reicht das
  public void onMove(PlayerMoveEvent e) {
    Lang.run(e.getPlayer(), () -> {
      Player p = e.getPlayer();
      Location to = e.getTo();
      if (to.getY() < to.getWorld().getMinHeight() - 10) {
        toSpawn(p);
        return;
      }
      Location from = e.getFrom();
      if (!isBuilder(p) && (from.getBlockX() != to.getBlockX() || from.getBlockY() != to.getBlockY()
          || from.getBlockZ() != to.getBlockZ())) {
        objects.checkPortals(p, to);
      }
      parkour.onMove(p, from, to);
      if (config.doubleJump() && !isBuilder(p) && p.getGameMode() == GameMode.ADVENTURE
          && !p.getAllowFlight() && p.isOnGround() && !parkour.isRunning(p)) {
        p.setAllowFlight(true);
      }
    });
  }

  @EventHandler
  public void onFlight(PlayerToggleFlightEvent e) {
    Lang.run(e.getPlayer(), () -> {
      Player p = e.getPlayer();
      if (parkour.isRunning(p) && e.isFlying()) {
        e.setCancelled(true); // kein Doppelsprung im Parkour
        p.setFlying(false);
        p.setAllowFlight(false);
        return;
      }
      if (!config.doubleJump() || isBuilder(p) || p.getGameMode() != GameMode.ADVENTURE
          || !e.isFlying()) {
        return;
      }
      e.setCancelled(true);
      p.setFlying(false);
      p.setAllowFlight(false);
      p.setVelocity(p.getLocation().getDirection().multiply(1.1).setY(0.85));
      p.setFallDistance(0f);
    });
  }
}
