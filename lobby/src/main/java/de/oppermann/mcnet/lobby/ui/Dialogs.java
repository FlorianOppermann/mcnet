package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.lobby.LobbyPlugin;
import de.oppermann.mcnet.lobby.world.LobbyObjects;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Dialog-Fenster (ab Client 1.21.6). Für ältere Clients gibt es Chat-Fallbacks. */
public final class Dialogs {

  private static final List<String> RAMS = List.of("1G", "2G", "3G", "4G", "6G", "8G", "10G", "12G", "16G");

  private final LobbyPlugin plugin;

  public Dialogs(LobbyPlugin plugin) {
    this.plugin = plugin;
  }

  private ClickCallback.Options once() {
    return ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(15)).build();
  }

  /** Callback in den Hauptthread holen – Dialog-Antworten kommen evtl. vom Netzwerk-Thread. */
  private DialogAction onSubmit(Consumer<DialogResponseView> handler) {
    return DialogAction.customClick(
        (view, audience) -> Bukkit.getScheduler().runTask(plugin, () -> handler.accept(view)),
        once());
  }

  private static SingleOptionDialogInput.OptionEntry opt(String id, String label, boolean initial) {
    return SingleOptionDialogInput.OptionEntry.create(id, Text.mm(label), initial);
  }

  private static DialogInput select(String key, String label, List<String> ids, String initial) {
    List<SingleOptionDialogInput.OptionEntry> entries = new ArrayList<>();
    for (String id : ids) {
      entries.add(opt(id, id, id.equals(initial)));
    }
    return DialogInput.singleOption(key, Text.mm(label), entries).width(220).build();
  }

  private static DialogInput text(String key, String label, String initial, int maxLength) {
    return DialogInput.text(key, Text.mm(label)).width(220).initial(initial).maxLength(maxLength).build();
  }

  private void show(Player p, String title, List<DialogInput> inputs, String okLabel,
      Consumer<DialogResponseView> handler) {
    Dialog dialog = Dialog.create(b -> b.empty()
        .base(DialogBase.builder(Text.mm(title)).inputs(inputs).build())
        .type(DialogType.confirmation(
            ActionButton.builder(Text.mm("<green>" + okLabel)).action(onSubmit(handler)).build(),
            ActionButton.builder(Text.mm("<red>Abbrechen")).build())));
    p.showDialog(dialog);
  }

  private static String val(DialogResponseView v, String key) {
    String s = v.getText(key);
    return s == null ? "" : s.trim();
  }

  // ---------------------------------------------------------------- Server erstellen

  void createServer(Player p, Map<String, Object> meta) {
    if (!Boolean.TRUE.equals(meta.get("dialogs"))) {
      if (Boolean.TRUE.equals(meta.get("creator"))) {
        p.sendRichMessage(Text.PREFIX + "<click:suggest_command:'/mc create  paper'><aqua>[/mc create \\<name> paper]</aqua></click>"
            + " <gray>– bis " + meta.getOrDefault("playerRam", "3G") + " RAM, z. B. ram=2G");
        return;
      }
      plugin.bridge().cmd(p, "wizard"); // Chat-Assistent für ältere Clients
      return;
    }
    List<String> types = new ArrayList<>();
    for (Object o : Json.arr(meta.get("types"))) {
      types.add(String.valueOf(o));
    }
    List<String> versions = new ArrayList<>();
    for (Object o : Json.arr(meta.get("versions"))) {
      versions.add(String.valueOf(o));
    }
    String defaultRam = String.valueOf(meta.getOrDefault("defaultRam", "2G"));
    int maxRamMb = ramMb(String.valueOf(meta.getOrDefault("maxRamAll", meta.getOrDefault("maxRam", "4G"))));
    List<String> nodes = new ArrayList<>();
    for (Object o : Json.arr(meta.get("nodes"))) {
      nodes.add(String.valueOf(o));
    }
    List<String> rams = new ArrayList<>();
    for (String r : RAMS) {
      if (ramMb(r) <= maxRamMb) {
        rams.add(r);
      }
    }
    if (!rams.contains(defaultRam)) {
      rams.add(defaultRam);
    }
    List<DialogInput> inputs = new ArrayList<>(List.of(
        text("name", "Name <gray>(a-z, 0-9, -)", "", 24),
        select("type", "Typ", types, types.isEmpty() ? "paper" : types.get(0)),
        select("version", "Version", versions, "latest"),
        text("version_custom", "Andere Version <gray>(leer = Auswahl oben)", "", 32),
        select("ram", "RAM", rams, defaultRam),
        select("mode", "Spielmodus", List.of("survival", "creative", "adventure"), "survival"),
        select("difficulty", "Schwierigkeit", List.of("peaceful", "easy", "normal", "hard"), "normal"),
        select("level", "Welt", List.of("normal", "flat", "amplified", "large_biomes"), "normal"),
        text("seed", "Seed <gray>(leer = zufällig)", "", 64),
        text("map", "Map-Link <gray>(optional: https://…zip)", "", 200),
        text("pack", "Nur bei Modpack: <gray>curseforge:slug, modrinth:slug oder Link", "", 200),
        select("loader", "Nur bei Modpack: Loader", List.of("neoforge", "forge", "fabric"), "neoforge")));
    if (types.contains("custom")) {
      inputs.add(select("channel", "Nur bei Paper: Builds", List.of("stabil", "experimental"), "stabil"));
      inputs.add(text("jar", "Nur bei custom: <gray>Link zur Server-Jar (https://…jar)", "", 300));
      inputs.add(text("pregen", "Vorgenerieren: <gray>Radius in Blöcken (leer = aus, z. B. 2000)", "", 6));
      inputs.add(select("border", "Weltgrenze auf den Radius", List.of("nein", "ja"), "nein"));
    }
    if (nodes.size() > 1) {
      inputs.add(2, select("node", "Wo? <gray>(local = Hetzner)", nodes, "local"));
    }
    show(p, "<gold>Neuer Server", inputs, "Erstellen", v -> {
      String name = val(v, "name").toLowerCase(Locale.ROOT);
      if (name.isEmpty()) {
        p.sendRichMessage(Text.PREFIX + "<red>Bitte einen Namen eingeben.");
        createServer(p, meta);
        return;
      }
      String version = val(v, "version_custom").isEmpty() ? val(v, "version") : val(v, "version_custom");
      List<String> args = new ArrayList<>(List.of("create", name, val(v, "type"), version,
          "ram=" + val(v, "ram"), "mode=" + val(v, "mode"),
          "difficulty=" + val(v, "difficulty"), "level=" + val(v, "level")));
      if (!val(v, "seed").isEmpty()) {
        args.add("seed=" + val(v, "seed"));
      }
      if (nodes.size() > 1 && !val(v, "node").isEmpty() && !val(v, "node").equals("local")) {
        args.add("node=" + val(v, "node"));
      }
      if (!val(v, "map").isEmpty()) {
        args.add("map=" + val(v, "map"));
      }
      if (!val(v, "pregen").isEmpty()) {
        args.add("pregen=" + val(v, "pregen"));
        if (val(v, "border").equals("ja")) {
          args.add("border=true");
        }
      }
      if (val(v, "type").equals("paper") && val(v, "channel").equals("experimental")) {
        args.add("channel=experimental");
      }
      if (val(v, "type").equals("custom")) {
        if (val(v, "jar").isEmpty()) {
          p.sendRichMessage(Text.PREFIX + "<red>Bei custom bitte den Link zur Jar angeben "
              + "(oder im Dashboard hochladen).");
          return;
        }
        args.add("jar=" + val(v, "jar"));
      }
      if (val(v, "type").equals("modpack")) {
        if (val(v, "pack").isEmpty()) {
          p.sendRichMessage(Text.PREFIX + "<red>Bei Modpacks bitte das Pack angeben "
              + "(z. B. curseforge:craftoria).");
          return;
        }
        args.add("pack=" + val(v, "pack"));
        args.add("loader=" + val(v, "loader"));
      }
      plugin.bridge().cmd(p, args.toArray(String[]::new));
    });
  }

  static int ramMb(String ram) {
    try {
      String r = ram.trim().toUpperCase(Locale.ROOT);
      int n = Integer.parseInt(r.substring(0, r.length() - 1));
      return r.endsWith("G") ? n * 1024 : n;
    } catch (RuntimeException e) {
      return 4096;
    }
  }

  // ---------------------------------------------------------------- Einstellungen

  void settings(Player p, Map<String, Object> s, boolean dialogs) {
    if (!dialogs) {
      plugin.bridge().cmd(p, "settings");
      return;
    }
    String maxRunning = String.valueOf(s.get("maxrunning"));
    String defaultRam = String.valueOf(s.get("defaultram"));
    String maxRam = String.valueOf(s.get("maxram"));
    String idle = String.valueOf(s.get("idle"));
    String motd = String.valueOf(s.getOrDefault("motd", ""));
    String address = String.valueOf(s.getOrDefault("address", ""));
    String restart = String.valueOf(s.getOrDefault("restart", ""));
    List<DialogInput> inputs = List.of(
        text("maxrunning", "Max. gleichzeitig laufende Server", maxRunning, 3),
        text("defaultram", "Standard-RAM <gray>(z. B. 2G)", defaultRam, 6),
        text("maxram", "Maximal-RAM pro Server", maxRam, 6),
        text("idle", "Leere Server schlafen nach … Minuten <gray>(0 = nie)", idle, 4),
        text("motd", "MOTD in der Serverliste <gray>(MiniMessage, leer = Standard)", motd, 300),
        text("address", "Adresse für Direktverbindungen <gray>(z. B. 203.0.113.10.nip.io:25566)", address, 100),
        text("restart", "Täglicher Neustart um <gray>(HH:mm, leer = aus)", restart, 5));
    show(p, "<gold>Netzwerk-Limits", inputs, "Speichern", v -> {
      // maxram vor defaultram, damit größere Standardwerte erlaubt sind
      if (!val(v, "maxram").equalsIgnoreCase(maxRam)) {
        plugin.bridge().cmd(p, "set", "maxram", val(v, "maxram"));
      }
      if (!val(v, "defaultram").equalsIgnoreCase(defaultRam)) {
        plugin.bridge().cmd(p, "set", "defaultram", val(v, "defaultram"));
      }
      if (!val(v, "maxrunning").equals(maxRunning)) {
        plugin.bridge().cmd(p, "set", "maxrunning", val(v, "maxrunning"));
      }
      if (!val(v, "idle").equals(idle)) {
        plugin.bridge().cmd(p, "set", "idle", val(v, "idle"));
      }
      String newRestart = val(v, "restart");
      if (!newRestart.equals(restart.trim())) {
        plugin.bridge().cmd(p, "set", "restart", newRestart.isEmpty() ? "off" : newRestart);
      }
      String newAddress = val(v, "address");
      if (!newAddress.equals(address.trim())) {
        plugin.bridge().cmd(p, "set", "address", newAddress.isEmpty() ? "reset" : newAddress);
      }
      String newMotd = val(v, "motd");
      if (!newMotd.equals(motd.trim())) {
        List<String> args = new ArrayList<>(List.of("motd"));
        if (newMotd.isEmpty()) {
          args.add("reset");
        } else {
          args.addAll(List.of(newMotd.split(" ")));
        }
        plugin.bridge().cmd(p, args.toArray(String[]::new));
      }
    });
  }

  // ---------------------------------------------------------------- einfache Eingaben

  /**
   * Fragt einen Text ab. Ohne Dialog-Unterstützung wird stattdessen ein Befehl
   * zum Vervollständigen im Chat angeboten (fallbackCommand, z. B. "/mc whitelist add ").
   */
  void prompt(Player p, boolean dialogs, String title, String label, String fallbackCommand,
      Consumer<String> onValue) {
    if (!dialogs) {
      p.sendRichMessage(Text.PREFIX + "<gray>" + title + ": <click:suggest_command:'"
          + fallbackCommand + "'><aqua>[hier klicken und eingeben]</aqua></click>");
      return;
    }
    show(p, "<gold>" + title, List.of(text("value", label, "", 64)), "OK", v -> {
      String value = val(v, "value");
      if (!value.isEmpty()) {
        onValue.accept(value);
      }
    });
  }

  /** Freund auf den eigenen Server einladen. */
  void invite(Player p, boolean dialogs, String server) {
    prompt(p, dialogs, "Freund einladen (" + server + ")", "Minecraft-Name", "/mc access " + server + " add ",
        n -> plugin.bridge().cmd(p, "access", server, "add", n));
  }

  /** Server klonen: neuer Name. */
  void cloneServer(Player p, boolean dialogs, String source) {
    prompt(p, dialogs, "Kopie von " + source, "Name der Kopie", "/mc clone " + source + " ",
        n -> plugin.bridge().cmd(p, "clone", source, n.toLowerCase(java.util.Locale.ROOT)));
  }

  /** Neue Map für einen gestoppten Server. */
  void newMap(Player p, boolean dialogs, String server) {
    prompt(p, dialogs, "Neue Map für " + server, "Direkter https-Link zur .zip", "/mc map " + server + " ",
        url -> plugin.bridge().cmd(p, "map", server, url));
  }

  /** Server als Vorlage speichern: Name + ob die Welt dazugehört. */
  void saveTemplate(Player p, boolean dialogs, String server) {
    if (!dialogs) {
      p.sendRichMessage(Text.PREFIX + "<click:suggest_command:'/mc template save  " + server
          + "'><aqua>[/mc template save \\<vorlage> " + server + " (mitwelt)]</aqua></click>");
      return;
    }
    show(p, "<gold>Vorlage aus " + server, List.of(
        text("name", "Name der Vorlage", server, 24),
        select("world", "Welt mitspeichern? <gray>(nur wenn gestoppt)", List.of("nein", "ja"), "nein")),
        "Speichern", v -> {
          List<String> args = new ArrayList<>(List.of("template", "save",
              val(v, "name").toLowerCase(java.util.Locale.ROOT), server));
          if (val(v, "world").equals("ja")) {
            args.add("mitwelt");
          }
          plugin.bridge().cmd(p, args.toArray(String[]::new));
        });
  }

  /** Server aus einer Vorlage erstellen: nur Name. */
  void fromTemplate(Player p, boolean dialogs, String template) {
    prompt(p, dialogs, "Server aus Vorlage " + template, "Name des neuen Servers",
        "/mc create  template=" + template, n -> plugin.bridge().cmd(p, "create",
            n.toLowerCase(java.util.Locale.ROOT), "template=" + template));
  }

  /** Plugin-/Mod-Suche. */
  void pluginSearch(Player p, boolean dialogs, String server, java.util.function.Consumer<String> onQuery) {
    prompt(p, dialogs, "Auf Modrinth suchen (" + server + ")", "Suchbegriff, z. B. worldedit",
        "/mc plugins " + server + " search ", onQuery);
  }

  /** Auswahlfeld mit allen Zielen (server:… und warp:…). */
  private static DialogInput targetSelect(List<String> targets, String initial) {
    return select("target", "Ziel", targets, initial == null || !targets.contains(initial)
        ? targets.get(0) : initial);
  }

  /** NPC an der eigenen Position erstellen: Ziel + Skin. */
  void createNpc(Player p, boolean dialogs, List<String> targets) {
    if (!dialogs || targets.isEmpty()) {
      noDialog(p, targets, "/npc create ", "/npc create server:\\<name> [skin]");
      return;
    }
    show(p, "<gold>NPC hier erstellen", List.of(
        targetSelect(targets, null),
        text("skin", "Skin <gray>(Minecraft-Name, dessen Skin der NPC trägt)", p.getName(), 16)),
        "Erstellen", v -> plugin.objectsCommand(p, new String[] {"npc", "create", val(v, "target"),
            val(v, "skin").isEmpty() ? p.getName() : val(v, "skin")}));
  }

  /** Portal aus den markierten Ecken erstellen: Ziel wählen. */
  void createPortal(Player p, boolean dialogs, List<String> targets) {
    if (!dialogs || targets.isEmpty()) {
      noDialog(p, targets, "/portal create ", "/portal create server:\\<name>");
      return;
    }
    show(p, "<gold>Portal erstellen", List.of(targetSelect(targets, null)), "Erstellen",
        v -> plugin.objectsCommand(p, new String[] {"portal", "create", val(v, "target")}));
  }

  /** Ziel eines NPCs oder Portals ändern. */
  void changeTarget(Player p, boolean dialogs, List<String> targets, String id, String current) {
    if (!dialogs || targets.isEmpty()) {
      noDialog(p, targets, "/npc target ", "/npc target server:\\<name> (neben dem NPC stehen)");
      return;
    }
    show(p, "<gold>Neues Ziel", List.of(targetSelect(targets, current)), "Speichern", v -> {
      try {
        plugin.objects().setTarget(id, LobbyObjects.Target.parse(val(v, "target")));
        p.sendRichMessage(Text.PREFIX + "<green>Ziel geändert.");
      } catch (IllegalArgumentException e) {
        p.sendRichMessage(Text.PREFIX + "<red>" + Text.esc(e.getMessage()));
      }
    });
  }

  private void noDialog(Player p, List<String> targets, String cmd, String usage) {
    if (targets.isEmpty()) {
      p.sendRichMessage(Text.PREFIX + "<red>Es gibt noch keine Ziele – erst einen Server erstellen "
          + "oder einen Ort speichern.");
      return;
    }
    p.sendRichMessage(Text.PREFIX + "<gray>Ziele: <white>" + Text.esc(String.join(", ", targets)));
    p.sendRichMessage(Text.PREFIX + "<click:suggest_command:'" + cmd + "'><aqua>[" + usage
        + "]</aqua></click>");
  }

  /** OP vergeben: Spielername + Server (Lobby oder dynamischer Server). */
  void op(Player p, boolean dialogs, List<String> servers) {
    if (!dialogs) {
      p.sendRichMessage(Text.PREFIX + "<gray>OP vergeben: <click:suggest_command:'/mc op '>"
          + "<aqua>[/mc op \\<server> \\<spieler>]</aqua></click> <gray>oder für die Lobby</gray> "
          + "<click:suggest_command:'/lobbyop '><aqua>[/lobbyop \\<spieler>]</aqua></click>");
      return;
    }
    List<String> targets = new ArrayList<>();
    targets.add("lobby");
    targets.addAll(servers);
    show(p, "<gold>OP vergeben", List.of(
        text("name", "Spielername", "", 16),
        select("server", "Server", targets, "lobby")), "OP geben", v -> {
          String name = val(v, "name");
          String server = val(v, "server");
          if (!name.matches("[A-Za-z0-9_]{1,16}")) {
            p.sendRichMessage(Text.PREFIX + "<red>Ungültiger Spielername.");
            return;
          }
          if (server.equals("lobby")) {
            plugin.opInLobby(p, name);
          } else {
            plugin.bridge().cmd(p, "op", server, name);
          }
        });
  }

  // ---------------------------------------------------------------- Moderation & Wartung

  /** Bann oder Stummschaltung: Dauer + Grund. */
  void punish(Player p, boolean dialogs, String type, String name) {
    boolean ban = type.equals("ban");
    if (!dialogs) {
      p.sendRichMessage(Text.PREFIX + "<click:suggest_command:'/" + type + " " + name + " 1d '><aqua>[/" + type + " " + name
          + " \\<dauer> \\<grund>]</aqua></click> <gray>– Dauer z. B. 30m, 2h, 3d oder dauerhaft");
      return;
    }
    show(p, "<gold>" + name + (ban ? " bannen" : " stummschalten"), List.of(
        select("duration", "Dauer", MenuSupport.durations(), ban ? "1d" : "1h"),
        text("reason", "Grund <gray>(sieht der Spieler)", "", 200)), ban ? "Bannen" : "Stummschalten", v -> {
          List<String> args = new ArrayList<>(List.of(type, name, val(v, "duration")));
          String reason = val(v, "reason");
          if (!reason.isEmpty()) {
            args.addAll(List.of(reason.split("\\s+")));
          }
          plugin.bridge().cmd(p, args.toArray(String[]::new));
        });
  }

  /** Wartung einschalten (server = null: ganzes Netzwerk). */
  void maintenanceOn(Player p, boolean dialogs, String server) {
    String base = "/mc maintenance " + (server == null ? "" : server + " ") + "on ";
    if (!dialogs) {
      p.sendRichMessage(Text.PREFIX + "<click:suggest_command:'" + base + "'><aqua>[" + base
          + "[18:00|2h] [grund]]</aqua></click>");
      return;
    }
    show(p, "<gold>Wartung: " + (server == null ? "ganzes Netzwerk" : server), List.of(
        select("until", "Wie lange?", List.of("bis auf Weiteres", "30m", "1h", "2h", "6h", "1d"), "1h"),
        text("reason", "Grund <gray>(optional, sehen die Spieler)", "", 120)), "Wartung starten", v -> {
          List<String> args = new ArrayList<>(List.of("maintenance"));
          if (server != null) {
            args.add(server);
          }
          args.add("on");
          String until = val(v, "until");
          if (!until.startsWith("bis")) {
            args.add(until);
          }
          String reason = val(v, "reason");
          if (!reason.isEmpty()) {
            args.addAll(List.of(reason.split("\\s+")));
          }
          plugin.bridge().cmd(p, args.toArray(String[]::new));
        });
  }
}
