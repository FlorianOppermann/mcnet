package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.HealthWatch;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Server finden, beitreten, anlegen, starten, stoppen, löschen; Logs; eigene Server von Spielern (Zugang,
 * Freischaltung).
 */
final class ServerCommands {

  private final McCommand mc;
  private final ProxyServer proxy;
  private final ServerManager mgr;
  private final NetworkState state;

  ServerCommands(McCommand mc) {
    this.mc = mc;
    this.proxy = mc.proxy;
    this.mgr = mc.mgr;
    this.state = mc.state;
  }

  void types(CommandSource src) {
    List<String> l = new ArrayList<>();
    l.add(I18n.tr("servercommands.typen"));
    for (ServerType t : ServerType.values()) {
      l.add(I18n.tr("servercommands.type_line", "id", t.id(), "description", t.description(),
          "since", t.minMajor + "." + t.minMinor));
    }
    l.add(I18n.tr("servercommands.vanilla_fabric_ohne_gameplay_mods"));
    l.add(I18n.tr("servercommands.version_latest_26_1_1"));
    l.add(I18n.tr("servercommands.optionen_key_value_beliebig_viele"));
    l.add(I18n.tr("servercommands.ram_3g_heap_standard_max", "defaultRam", mgr.settings().defaultRam(), "maxRamMb", mgr.settings().maxRamMb()));
    l.add(I18n.tr("servercommands.seed_123_mode_creative_difficulty"));
    l.add(I18n.tr("servercommands.modrinth_lithium_chunky_mods_plugins"));
    l.add(I18n.tr("servercommands.modpacks_mc_create_modpack_pack"));
    l.add(I18n.tr("servercommands.pack_curseforge_craftoria_oder_pack"));
    l.add(I18n.tr("servercommands.loader_neoforge_forge_fabric_loader"));
    l.add(I18n.tr("servercommands.java_17_java_version_erzwingen"));
    l.add(I18n.tr("servercommands.map_https_zip_welt_aus"));
    l.add(I18n.tr("servercommands.packs_performance_komfort_bauen_plugin"));
    l.add(I18n.tr("servercommands.pregen_2000_welt_im_radius"));
    l.add(I18n.tr("servercommands.border_true_dazu_weltgrenze_auf"));
    l.add(I18n.tr("servercommands.channel_experimental_paper_experimental_builds"));
    l.add(I18n.tr("servercommands.eigene_jar_mc_create_custom"));
    l.add(I18n.tr("servercommands.oder_im_dashboard_hochladen_paper"));
    l.add(I18n.tr("servercommands.template_name_aus_einer_vorlage"));
    CommandSupport.send(src, l);
  }

  void list(CommandSource src) {
    List<ManagedServer> all = mgr.all();
    long running = all.stream().filter(s -> s.running).count();
    List<String> l = new ArrayList<>();
    l.add(I18n.tr("servercommands.server_von_max_laufen", "running", running, "maxRunning", mgr.settings().maxRunning()));
    if (all.isEmpty()) {
      l.add(I18n.tr("servercommands.noch_keine_erstelle_einen_mit", "replace", I18n.tr("servercommands.mc_create_version")
          .replace("<name> <typ>", "\\<name> \\<typ>")));
    }
    for (ManagedServer s : all) {
      String dot;
      if (mgr.isPending(s.name)) {
        dot = "<yellow>◐</yellow>";
      } else if (mgr.isBusy(s.name)) {
        dot = "<gold>◑</gold>";
      } else if (s.running) {
        dot = "<green>●</green>";
      } else {
        dot = "<dark_gray>○</dark_gray>";
      }
      int players = s.registered == null ? 0 : s.registered.getPlayersConnected().size();
      l.add(I18n.tr("servercommands.beitreten_beitreten", "dot", dot, "name", s.name, "type", s.type.id(), "versionLabel", s.versionLabel(), "value", (s.running ? I18n.tr("servercommands.spieler", "players", players) : I18n.tr("servercommands.schlaeft")), "value2", (HealthWatch.usageText(s).isEmpty() ? "" : " · " + HealthWatch.usageText(s)), "name2", s.name));
    }
    CommandSupport.send(src, l);
  }

  void info(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("servercommands.mc_info"));
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException(I18n.tr("servercommands.server_gibt_es_nicht", "name", name));
    }
    String status = mgr.isPending(s.name) ? I18n.tr("common.starting") : mgr.isBusy(s.name) ? I18n.tr("servercommands.beschaeftigt")
        : s.running ? I18n.tr("servercommands.laeuft") : I18n.tr("servercommands.schlaeft_2");
    int players = s.registered == null ? 0 : s.registered.getPlayersConnected().size();
    String created = s.createdAt > 0
        ? new SimpleDateFormat("dd.MM.yyyy HH:mm").format(new Date(s.createdAt)) : "?";
    CommandSupport.send(src, java.util.Arrays.asList(
        I18n.tr("servercommands.text", "name", s.name),
        I18n.tr("servercommands.status", "status", status),
        I18n.tr("servercommands.typ", "type", s.type.id(), "versionLabel", s.versionLabel()),
        I18n.tr("servercommands.knoten", "value", (s.remote() ? s.node : I18n.tr("servercommands.hetzner_local"))),
        I18n.tr("servercommands.ram", "ram", s.ram, "value", (HealthWatch.usageText(s).isEmpty() ? "" : I18n.tr("servercommands.text_2", "usageText", HealthWatch.usageText(s)))),
        s.type == ServerType.CUSTOM ? I18n.tr("servercommands.server_jar", "orDefault", Msg.esc(s.options.getOrDefault("jarsoftware", "?")), "value", (s.direct() ? I18n.tr("servercommands.nur_direktverbindung") : I18n.tr("servercommands.ueber_netzwerk"))) : null,
        "experimental".equals(s.options.get("channel")) ? I18n.tr("servercommands.kanal_experimental") : null,
        mgr.pregen().pregenText(s.name) != null ? I18n.tr("servercommands.vorgenerierung_gesperrt_bis_fertig", "pregenText", Msg.esc(mgr.pregen().pregenText(s.name))) : null,
        I18n.tr("servercommands.text_3", "value", (s.direct() ? I18n.tr("servercommands.adresse_mehrspieler_menue") : I18n.tr("servercommands.direkt_verbinden")), "connectAddress", Msg.esc(mgr.routing().connectAddress(s))),
        I18n.tr("servercommands.spieler_2", "players", players),
        I18n.tr("servercommands.erstellt_von_am", "owner", Msg.esc(s.owner), "created", created)));
  }

  void lobby(CommandSource src) {
    if (!(src instanceof Player p)) {
      throw new UserException(I18n.tr("servercommands.nur_fuer_spieler"));
    }
    Optional<RegisteredServer> lobby = proxy.getServer(mgr.settings().lobbyServer());
    if (lobby.isEmpty()) {
      throw new UserException(I18n.tr("servercommands.lobby_server_ist_nicht_konfiguriert", "lobbyServer", mgr.settings().lobbyServer()));
    }
    p.createConnectionRequest(lobby.get()).fireAndForget();
  }

  void join(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException(I18n.tr("servercommands.nur_fuer_spieler"));
    }
    String name = CommandSupport.arg(a, 1, I18n.tr("servercommands.mc_join"));
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException(I18n.tr("servercommands.server_gibt_es_nicht_siehe", "name", name));
    }
    boolean alreadyThere = p.getCurrentServer()
        .map(c -> c.getServerInfo().getName().equals(s.name)).orElse(false);
    if (alreadyThere) {
      throw new UserException(I18n.tr("servercommands.du_bist_schon_auf", "name", s.name));
    }
    if (s.running && !mgr.isPending(s.name) && s.registered != null) {
      mgr.routing().sendModpackHint(p, s);
      p.createConnectionRequest(s.registered).fireAndForget();
      return;
    }
    mgr.routing().connectWhenReady(p, s.name, mgr.lifecycle().ensureRunning(s.name));
  }

  void create(CommandSource src, String[] a) {
    String usage = I18n.tr("servercommands.mc_create_version_key_value");
    String name = CommandSupport.arg(a, 1, usage);
    ServerType type = null;
    String version = null;
    int i = 2;
    if (a.length > 2 && !a[2].contains("=")) {
      type = ServerType.parse(a[2]);
      i = 3;
      if (a.length > 3 && !a[3].contains("=")) {
        version = MinecraftVersions.normalize(a[3]);
        i = 4;
      }
    }
    Map<String, String> opts = CommandSupport.parseOptions(a, i);
    String tplName = opts.get("template");
    if (tplName != null) {
      Templates.Template t = mgr.templates() == null ? null : mgr.templates().get(tplName);
      if (t == null) {
        throw new UserException(I18n.tr("servercommands.vorlage_gibt_es_nicht_mc", "tplName", tplName));
      }
      if (type == null) {
        type = ServerType.parse(t.type());
      }
      if (version == null) {
        version = t.version();
      }
      Map<String, String> merged = new LinkedHashMap<>(t.options());
      merged.remove("template");
      merged.putAll(opts); // eigene Angaben gewinnen
      if (!merged.containsKey("ram") && t.ram() != null) {
        merged.put("ram", t.ram());
      }
      opts = merged;
    }
    if (type == null) {
      throw new UserException(I18n.tr("servercommands.benutzung", "usage", usage));
    }
    if (version == null) {
      version = "LATEST";
    }
    String ram = opts.getOrDefault("ram", type.isModded()
        ? modpackDefaultRam() : mgr.settings().defaultRam()).toUpperCase(Locale.ROOT);
    if (a.length > 2 && "vanilla".equalsIgnoreCase(a[2])) {
      src.sendRichMessage(Msg.info(I18n.tr("servercommands.vanilla_fabric_ohne_gameplay_mods_2")));
    }
    boolean playerServer = !mc.isAdmin(src);
    if (playerServer && type == ServerType.CUSTOM) {
      throw new UserException(I18n.tr("servercommands.eigene_server_jars_duerfen_nur"));
    }
    if (playerServer) {
      if (!opts.containsKey("ram") && MinecraftVersions.parseRamMb(ram) > state.playerRamMb()) {
        ram = Settings.formatRam(state.playerRamMb());
      }
      checkPlayerQuota(src, opts, ram);
    }
    ServerManager.CreateRequest req =
        new ServerManager.CreateRequest(name, type, version, ram, CommandSupport.who(src), opts);
    CompletableFuture<RegisteredServer> f =
        mgr.creator().create(req, m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
    if (playerServer) {
      state.initAccess(name); // Spieler-Server starten privat
      src.sendRichMessage(Msg.info(I18n.tr("servercommands.dein_server_ist_privat_freunde", "name", name)));
    }
    src.sendRichMessage(Msg.ok(I18n.tr("servercommands.erstelle", "name", name, "type", type.id(), "version", version, "ram", ram)));
    if (src instanceof Player p) {
      mgr.routing().connectWhenReady(p, name, f);
    } else {
      f.whenComplete((rs, err) -> src.sendRichMessage(err == null
          ? Msg.ok(I18n.tr("servercommands.laeuft_2", "name", name)) : Msg.error(Msg.describe(err))));
    }
  }

  private void checkPlayerQuota(CommandSource src, Map<String, String> opts, String ram) {
    if (!(src instanceof Player p) || !state.isCreator(p.getUsername())) {
      throw new UserException(I18n.tr("servercommands.eigene_server_darfst_du_erst"));
    }
    for (String k : List.of("node", "java", "loaderversion", "pregen", "border")) {
      if (opts.containsKey(k)) {
        throw new UserException(I18n.tr("servercommands.option_duerfen_nur_admins_setzen", "k", k));
      }
    }
    if (MinecraftVersions.parseRamMb(ram) > state.playerRamMb()) {
      throw new UserException(I18n.tr("servercommands.eigene_server_haben_hoechstens_ram", "formatRam", Settings.formatRam(state.playerRamMb())));
    }
    long owned = mgr.all().stream()
        .filter(x -> x.owner != null && x.owner.equalsIgnoreCase(p.getUsername()) && state.hasAccessEntry(x.name))
        .count();
    if (owned >= state.playerServers()) {
      throw new UserException(I18n.tr("servercommands.du_hast_schon_eigene_n", "owned", owned, "playerServers", state.playerServers()));
    }
  }

  /** /mc access <server> [open|private|add <spieler>|remove <spieler>] */
  void access(CommandSource src, String[] a) {
    String usage = I18n.tr("servercommands.mc_access_open_private_add");
    String server = CommandSupport.arg(a, 1, usage);
    ManagedServer s = mgr.get(server);
    if (s == null) {
      throw new UserException(I18n.tr("servercommands.server_gibt_es_nicht_2"));
    }
    String op = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "show";
    switch (op) {
      case "open", "offen" -> {
        state.setOpen(server, true);
        src.sendRichMessage(Msg.ok(I18n.tr("servercommands.ist_jetzt_offen_alle_im", "server", server)));
      }
      case "private", "privat" -> {
        state.setOpen(server, false);
        src.sendRichMessage(Msg.ok(I18n.tr("servercommands.ist_jetzt_privat_nur_du", "server", server)));
      }
      case "add", "invite" -> {
        String player = CommandSupport.playerArg(a, 3, usage);
        state.addMember(server, player);
        src.sendRichMessage(Msg.ok(I18n.tr("servercommands.darf_jetzt_auf", "player", Msg.esc(player), "server", server, "value", (state.whitelistOn() ? I18n.tr("servercommands.und_ins_netzwerk_auch_ohne") : "."))));
        proxy.getPlayer(player).ifPresent(t -> t.sendRichMessage(Msg.info(I18n.tr("servercommands.hat_dich_auf_eingeladen_beitreten", "who", Msg.esc(CommandSupport.who(src)), "server", server, "server2", server))));
      }
      case "remove", "kick" -> {
        String player = CommandSupport.playerArg(a, 3, usage);
        src.sendRichMessage(state.removeMember(server, player)
            ? Msg.ok(I18n.tr("servercommands.hat_keinen_zugang_mehr_zu", "player", Msg.esc(player), "server", server))
            : Msg.error(I18n.tr("servercommands.stand_nicht_auf_liste", "player", Msg.esc(player))));
      }
      default -> {
        List<String> m = state.members(server);
        src.sendRichMessage(Msg.info(I18n.tr("servercommands.text_4", "server", server, "value", (!state.hasAccessEntry(server)
            ? I18n.tr("servercommands.admin_server_fuer_alle_offen")
            : I18n.tr("servercommands.eingeladen", "value", (state.isPrivate(server) ? I18n.tr("servercommands.privat") : I18n.tr("servercommands.offen")), "value2", (m.isEmpty() ? I18n.tr("common.nobody") : Msg.esc(String.join(", ", m))))))));
      }
    }
  }

  /** /mc creators [add|remove <spieler>|limit <anzahl> <ram>] */
  void creators(CommandSource src, String[] a) {
    String usage = I18n.tr("servercommands.mc_creators_add_remove_limit");
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        String p = CommandSupport.playerArg(a, 2, usage);
        state.addCreator(p);
        src.sendRichMessage(Msg.ok(I18n.tr("servercommands.darf_jetzt_eigene_server_erstellen", "p", Msg.esc(p), "playerServers", state.playerServers(), "formatRam", Settings.formatRam(state.playerRamMb()))));
      }
      case "remove" -> {
        String p = CommandSupport.playerArg(a, 2, usage);
        src.sendRichMessage(state.removeCreator(p) ? Msg.ok(I18n.tr("servercommands.darf_keine_server_mehr_erstellen", "p", Msg.esc(p))) : Msg.error(I18n.tr("servercommands.war_nicht_freigeschaltet", "p", Msg.esc(p))));
      }
      case "limit" -> {
        int n;
        try {
          n = Integer.parseInt(CommandSupport.arg(a, 2, usage));
        } catch (NumberFormatException e) {
          throw new UserException(I18n.tr("servercommands.anzahl_als_zahl_z_b"));
        }
        int ram = MinecraftVersions.parseRamMb(CommandSupport.arg(a, 3, usage).toUpperCase(Locale.ROOT));
        if (n < 0 || n > 10 || ram < 512) {
          throw new UserException(I18n.tr("servercommands.anzahl_010_ram_mindestens_512m"));
        }
        state.setPlayerLimits(n, ram);
        src.sendRichMessage(Msg.ok(I18n.tr("servercommands.spieler_server_max", "n", n, "formatRam", Settings.formatRam(ram))));
      }
      default -> {
        List<String> c = state.creators();
        src.sendRichMessage(Msg.info(I18n.tr("servercommands.duerfen_server_erstellen_max", "playerServers", state.playerServers(), "formatRam", Settings.formatRam(state.playerRamMb()), "value", (c.isEmpty() ? I18n.tr("common.nobody") : Msg.esc(String.join(", ", c))))));
      }
    }
  }

  /** Modpacks brauchen mehr RAM: 6G, aber höchstens maxram und mindestens defaultram. */
  private String modpackDefaultRam() {
    Settings c = mgr.settings();
    int mb = Math.max(MinecraftVersions.parseRamMb(c.defaultRam()), Math.min(6144, c.maxRamMb()));
    return Settings.formatRam(mb);
  }

  void start(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("servercommands.mc_start"));
    src.sendRichMessage(Msg.info(I18n.tr("servercommands.starte", "name", Msg.esc(name))));
    mgr.lifecycle().ensureRunning(name).whenComplete((rs, err) -> src.sendRichMessage(err == null
        ? Msg.ok(I18n.tr("servercommands.laeuft_beitreten", "name", name, "name2", name))
        : Msg.error(Msg.describe(err))));
  }

  void stop(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("servercommands.mc_stop"));
    src.sendRichMessage(Msg.info(I18n.tr("servercommands.stoppe", "name", Msg.esc(name))));
    mgr.lifecycle().stop(name, I18n.tr("servercommands.von", "who", CommandSupport.who(src))).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(I18n.tr("servercommands.gestoppt_welt_bleibt_erhalten", "name", name)) : Msg.error(Msg.describe(err))));
  }

  void delete(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("servercommands.mc_delete_confirm"));
    if (mgr.get(name) == null) {
      throw new UserException(I18n.tr("servercommands.server_gibt_es_nicht", "name", name));
    }
    if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) {
      src.sendRichMessage(Msg.error(I18n.tr("servercommands.loescht_samt_welt_endgueltig_ja", "name", name, "name2", name)));
      return;
    }
    src.sendRichMessage(Msg.info(I18n.tr("servercommands.loesche", "name", name)));
    mgr.lifecycle().delete(name).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(I18n.tr("servercommands.geloescht", "name", name)) : Msg.error(Msg.describe(err))));
  }

  void logs(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("servercommands.mc_logs_zeilen"));
    int lines = 15;
    if (a.length > 2) {
      try {
        lines = Math.max(1, Math.min(60, Integer.parseInt(a[2])));
      } catch (NumberFormatException e) {
        throw new UserException(I18n.tr("servercommands.zeilenzahl_muss_zahl_sein"));
      }
    }
    mgr.lifecycle().logs(name, lines).whenComplete((text, err) -> {
      if (err != null) {
        src.sendRichMessage(Msg.error(Msg.describe(err)));
        return;
      }
      List<String> l = new ArrayList<>();
      l.add(I18n.tr("servercommands.logs_von", "name", name));
      for (String line : text.split("\\R")) {
        if (!line.isBlank()) {
          String t = line.length() > 220 ? line.substring(0, 220) + "…" : line;
          l.add("<gray>" + Msg.esc(t) + "</gray>");
        }
      }
      CommandSupport.send(src, l);
    });
  }

  void op(CommandSource src, String[] a) {
    String usage = I18n.tr("servercommands.mc_op");
    String server = CommandSupport.arg(a, 1, usage);
    String player = CommandSupport.playerArg(a, 2, usage);
    if (server.equals(mgr.settings().lobbyServer())) {
      throw new UserException(I18n.tr("servercommands.op_in_lobby_vergibst_du"));
    }
    mgr.lifecycle().op(server, player).whenComplete((res, err) -> src.sendRichMessage(err == null
        ? Msg.ok(server + ": " + Msg.esc(res)) : Msg.error(Msg.describe(err))));
  }

  void wizard(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException(I18n.tr("servercommands.nur_fuer_spieler"));
    }
    java.util.UUID id = p.getUniqueId();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "show";
    CreateWizard.Draft d = mc.drafts.computeIfAbsent(id, k -> new CreateWizard.Draft(mgr.settings().defaultRam()));
    switch (op) {
      case "show" -> { }
      case "cancel" -> {
        mc.drafts.remove(id);
        p.sendRichMessage(Msg.info("Abgebrochen."));
        return;
      }
      case "create" -> {
        if (d.name.isEmpty()) {
          throw new UserException(I18n.tr("servercommands.bitte_zuerst_einen_namen_setzen"));
        }
        mc.drafts.remove(id);
        String[] args = d.toCreateArgs();
        create(p, args);
        String[] e = McCommand.auditEntry("create", args);
        mc.audit(p, e[0], e[1], e[2]);
        return;
      }
      default -> {
        String value = a.length > 2 ? a[2] : "";
        d.set(op, value);
      }
    }
    CommandSupport.send(p, CreateWizard.render(d, mgr.settings()));
  }
}
