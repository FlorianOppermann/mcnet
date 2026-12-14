package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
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
        (view, audience) -> {
          String lang = audience instanceof Player pl ? Lang.of(pl) : I18n.defaultLanguage();
          Bukkit.getScheduler().runTask(plugin, () -> I18n.run(lang, () -> handler.accept(view)));
        },
        once());
  }

  private static SingleOptionDialogInput.OptionEntry opt(String id, String label, boolean initial) {
    return SingleOptionDialogInput.OptionEntry.create(id, Text.mm(label), initial);
  }

  private static DialogInput select(String key, String label, List<String> ids, String initial) {
    List<SingleOptionDialogInput.OptionEntry> entries = new ArrayList<>();
    for (String id : ids) {
      // Feste Optionen (yes/no/forever) bekommen einen übersetzten Anzeigetext, der Rest zeigt die ID
      String text = I18n.has("dialogs.option." + id) ? I18n.tr("dialogs.option." + id) : id;
      entries.add(opt(id, text, id.equals(initial)));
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
            ActionButton.builder(Text.mm(I18n.tr("dialogs.abbrechen"))).build())));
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
        p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.mc_create_paper_bis_ram", "orDefault", meta.getOrDefault("playerRam", "3G")));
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
        text("name", I18n.tr("dialogs.name_a_z_0_9"), "", 24),
        select("type", I18n.tr("dialogs.label.type"), types, types.isEmpty() ? "paper" : types.get(0)),
        select("version", I18n.tr("dialogs.label.version"), versions, "latest"),
        text("version_custom", I18n.tr("dialogs.andere_version_leer_auswahl_oben"), "", 32),
        select("ram", "RAM", rams, defaultRam),
        select("mode", I18n.tr("dialogs.label.mode"), List.of("survival", "creative", "adventure"), "survival"),
        select("difficulty", I18n.tr("dialogs.label.difficulty"), List.of("peaceful", "easy", "normal", "hard"), "normal"),
        select("level", I18n.tr("dialogs.label.level"), List.of("normal", "flat", "amplified", "large_biomes"), "normal"),
        text("seed", I18n.tr("dialogs.seed_leer_zufaellig"), "", 64),
        text("map", I18n.tr("dialogs.map_link_optional_https_zip"), "", 200),
        text("pack", I18n.tr("dialogs.nur_bei_modpack_curseforge_slug"), "", 200),
        select("loader", I18n.tr("dialogs.nur_bei_modpack_loader"), List.of("neoforge", "forge", "fabric"), "neoforge")));
    if (types.contains("custom")) {
      inputs.add(select("channel", I18n.tr("dialogs.nur_bei_paper_builds"), List.of("stabil", "experimental"), "stabil"));
      inputs.add(text("jar", I18n.tr("dialogs.nur_bei_custom_link_zur"), "", 300));
      inputs.add(text("pregen", I18n.tr("dialogs.vorgenerieren_radius_in_bloecken_leer"), "", 6));
      inputs.add(select("border", I18n.tr("dialogs.weltgrenze_auf_den_radius"), List.of("no", "yes"), "no"));
    }
    if (nodes.size() > 1) {
      inputs.add(2, select("node", I18n.tr("dialogs.wo_local_hetzner"), nodes, "local"));
    }
    show(p, I18n.tr("dialogs.neuer_server"), inputs, "Erstellen", v -> {
      String name = val(v, "name").toLowerCase(Locale.ROOT);
      if (name.isEmpty()) {
        p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.bitte_einen_namen_eingeben"));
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
        if (val(v, "border").equals("yes")) {
          args.add("border=true");
        }
      }
      if (val(v, "type").equals("paper") && val(v, "channel").equals("experimental")) {
        args.add("channel=experimental");
      }
      if (val(v, "type").equals("custom")) {
        if (val(v, "jar").isEmpty()) {
          p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.bei_custom_bitte_den_link"));
          return;
        }
        args.add("jar=" + val(v, "jar"));
      }
      if (val(v, "type").equals("modpack")) {
        if (val(v, "pack").isEmpty()) {
          p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.bei_modpacks_bitte_pack_angeben"));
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
        text("maxrunning", I18n.tr("dialogs.max_gleichzeitig_laufende_server"), maxRunning, 3),
        text("defaultram", I18n.tr("dialogs.standard_ram_z_b_2g"), defaultRam, 6),
        text("maxram", I18n.tr("dialogs.maximal_ram_pro_server"), maxRam, 6),
        text("idle", I18n.tr("dialogs.leere_server_schlafen_nach_minuten"), idle, 4),
        text("motd", I18n.tr("dialogs.motd_in_serverliste_minimessage_leer"), motd, 300),
        text("address", I18n.tr("dialogs.adresse_fuer_direktverbindungen_z_b"), address, 100),
        text("restart", I18n.tr("dialogs.taeglicher_neustart_um_hh_mm"), restart, 5));
    show(p, I18n.tr("dialogs.netzwerk_limits"), inputs, I18n.tr("dialogs.save"), v -> {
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
      p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.hier_klicken_und_eingeben", "title", title, "fallbackCommand", fallbackCommand));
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
    prompt(p, dialogs, I18n.tr("dialogs.freund_einladen", "server", server), I18n.tr("dialogs.minecraft_name"), I18n.tr("dialogs.mc_access_add", "server", server),
        n -> plugin.bridge().cmd(p, "access", server, "add", n));
  }

  /** Server klonen: neuer Name. */
  void cloneServer(Player p, boolean dialogs, String source) {
    prompt(p, dialogs, I18n.tr("dialogs.kopie_von", "source", source), I18n.tr("dialogs.name_kopie"), "/mc clone " + source + " ",
        n -> plugin.bridge().cmd(p, "clone", source, n.toLowerCase(java.util.Locale.ROOT)));
  }

  /** Neue Map für einen gestoppten Server. */
  void newMap(Player p, boolean dialogs, String server) {
    prompt(p, dialogs, I18n.tr("dialogs.neue_map_fuer", "server", server), I18n.tr("dialogs.direkter_https_link_zur_zip"), "/mc map " + server + " ",
        url -> plugin.bridge().cmd(p, "map", server, url));
  }

  /** Server als Vorlage speichern: Name + ob die Welt dazugehört. */
  void saveTemplate(Player p, boolean dialogs, String server) {
    if (!dialogs) {
      p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.mc_template_save_mitwelt", "server", server, "server2", server));
      return;
    }
    show(p, I18n.tr("dialogs.vorlage_aus", "server", server), List.of(
        text("name", I18n.tr("dialogs.name_vorlage"), server, 24),
        select("world", I18n.tr("dialogs.welt_mitspeichern_nur_wenn_gestoppt"), List.of("no", "yes"), "no")),
        I18n.tr("dialogs.save"), v -> {
          List<String> args = new ArrayList<>(List.of("template", "save",
              val(v, "name").toLowerCase(java.util.Locale.ROOT), server));
          if (val(v, "world").equals("yes")) {
            args.add("mitwelt");
          }
          plugin.bridge().cmd(p, args.toArray(String[]::new));
        });
  }

  /** Server aus einer Vorlage erstellen: nur Name. */
  void fromTemplate(Player p, boolean dialogs, String template) {
    prompt(p, dialogs, I18n.tr("dialogs.server_aus_vorlage", "template", template), I18n.tr("dialogs.name_des_neuen_servers"),
        "/mc create  template=" + template, n -> plugin.bridge().cmd(p, "create",
            n.toLowerCase(java.util.Locale.ROOT), "template=" + template));
  }

  /** Plugin-/Mod-Suche. */
  void pluginSearch(Player p, boolean dialogs, String server, java.util.function.Consumer<String> onQuery) {
    prompt(p, dialogs, I18n.tr("dialogs.auf_modrinth_suchen", "server", server), I18n.tr("dialogs.suchbegriff_z_b_worldedit"),
        I18n.tr("dialogs.mc_plugins_search", "server", server), onQuery);
  }

  /** Auswahlfeld mit allen Zielen (server:… und warp:…). */
  private static DialogInput targetSelect(List<String> targets, String initial) {
    return select("target", I18n.tr("dialogs.label.target"), targets, initial == null || !targets.contains(initial)
        ? targets.get(0) : initial);
  }

  /** NPC an der eigenen Position erstellen: Ziel + Skin. */
  void createNpc(Player p, boolean dialogs, List<String> targets) {
    if (!dialogs || targets.isEmpty()) {
      noDialog(p, targets, "/npc create ", I18n.tr("dialogs.npc_create_server_skin"));
      return;
    }
    show(p, I18n.tr("dialogs.npc_hier_erstellen"), List.of(
        targetSelect(targets, null),
        text("skin", I18n.tr("dialogs.skin_minecraft_name_dessen_skin"), p.getName(), 16)),
        I18n.tr("dialogs.create"), v -> plugin.objectsCommand(p, new String[] {"npc", "create", val(v, "target"),
            val(v, "skin").isEmpty() ? p.getName() : val(v, "skin")}));
  }

  /** Portal aus den markierten Ecken erstellen: Ziel wählen. */
  void createPortal(Player p, boolean dialogs, List<String> targets) {
    if (!dialogs || targets.isEmpty()) {
      noDialog(p, targets, "/portal create ", I18n.tr("dialogs.portal_create_server"));
      return;
    }
    show(p, I18n.tr("dialogs.portal_erstellen"), List.of(targetSelect(targets, null)), "Erstellen",
        v -> plugin.objectsCommand(p, new String[] {"portal", "create", val(v, "target")}));
  }

  /** Ziel eines NPCs oder Portals ändern. */
  void changeTarget(Player p, boolean dialogs, List<String> targets, String id, String current) {
    if (!dialogs || targets.isEmpty()) {
      noDialog(p, targets, "/npc target ", I18n.tr("dialogs.npc_target_server_neben_dem"));
      return;
    }
    show(p, I18n.tr("dialogs.neues_ziel"), List.of(targetSelect(targets, current)), I18n.tr("dialogs.save"), v -> {
      try {
        plugin.objects().setTarget(id, LobbyObjects.Target.parse(val(v, "target")));
        p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.ziel_geaendert"));
      } catch (IllegalArgumentException e) {
        p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.text", "message", Text.esc(e.getMessage())));
      }
    });
  }

  private void noDialog(Player p, List<String> targets, String cmd, String usage) {
    if (targets.isEmpty()) {
      p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.es_gibt_noch_keine_ziele"));
      return;
    }
    p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.ziele", "join", Text.esc(String.join(", ", targets))));
    p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.text_2", "cmd", cmd, "usage", usage));
  }

  /** OP vergeben: Spielername + Server (Lobby oder dynamischer Server). */
  void op(Player p, boolean dialogs, List<String> servers) {
    if (!dialogs) {
      p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.op_vergeben_mc_op_oder"));
      return;
    }
    List<String> targets = new ArrayList<>();
    targets.add("lobby");
    targets.addAll(servers);
    show(p, I18n.tr("dialogs.op_vergeben"), List.of(
        text("name", I18n.tr("dialogs.spielername"), "", 16),
        select("server", I18n.tr("dialogs.server_2"), targets, "lobby")), I18n.tr("dialogs.op_geben"), v -> {
          String name = val(v, "name");
          String server = val(v, "server");
          if (!name.matches("[A-Za-z0-9_]{1,16}")) {
            p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.ungueltiger_spielername"));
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
      p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.dauer_z_b_30m_2h", "type", type, "name", name, "type2", type, "name2", name));
      return;
    }
    show(p, I18n.tr(ban ? "dialogs.ban_title" : "dialogs.mute_title", "name", name), List.of(
        select("duration", I18n.tr("dialogs.label.duration"), MenuSupport.durations(), ban ? "1d" : "1h"),
        text("reason", I18n.tr("dialogs.grund_sieht_spieler"), "", 200)), ban ? "Bannen" : "Stummschalten", v -> {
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
      p.sendRichMessage(Text.PREFIX + I18n.tr("dialogs.18_00_2h_grund", "base", base, "base2", base));
      return;
    }
    show(p, I18n.tr("dialogs.wartung", "value", (server == null ? I18n.tr("dialogs.ganzes_netzwerk") : server)), List.of(
        select("until", I18n.tr("dialogs.wie_lange"), List.of("forever", "30m", "1h", "2h", "6h", "1d"), "1h"),
        text("reason", I18n.tr("dialogs.grund_optional_sehen_spieler"), "", 120)), I18n.tr("dialogs.wartung_starten"), v -> {
          List<String> args = new ArrayList<>(List.of("maintenance"));
          if (server != null) {
            args.add(server);
          }
          args.add("on");
          String until = val(v, "until");
          if (!"forever".equals(until)) {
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
