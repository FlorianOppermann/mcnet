package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebAccounts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Netzwerkweite Einstellungen: Whitelist, Admins, Live-Einstellungen, MOTD, Discord, Chat, Knoten, Dashboard-Zugang,
 * Einrichtung, Discord-Verknüpfung.
 */
final class NetworkCommands {

  private final McCommand mc;
  private final ServerManager mgr;
  private final NetworkState state;
  private final Settings baseSettings;

  NetworkCommands(McCommand mc) {
    this.mc = mc;
    this.mgr = mc.mgr;
    this.state = mc.state;
    this.baseSettings = mc.baseSettings;
  }

  /** /mc setup – Einrichtungs-Assistent: in der Lobby als Menü, sonst Stand + Wege dorthin. */
  void setupCmd(CommandSource src, String[] a) {
    SetupAssistant s = mc.setup;
    if (s == null) {
      throw new UserException(I18n.tr("networkcommands.assistent_nicht_verfuegbar"));
    }
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
    if (op.equals("reset") || op.equals("hide") || op.equals("show")) {
      s.apply(op.equals("hide") ? "dismiss" : op, null);
      src.sendRichMessage(Msg.ok(op.equals("hide") ? I18n.tr("networkcommands.einrichtung_ausgeblendet_zurueck_mit_mc")
          : op.equals("show") ? I18n.tr("networkcommands.einrichtung_wird_wieder_angezeigt") : I18n.tr("networkcommands.einrichtung_zurueckgesetzt")));
      return;
    }
    if (src instanceof Player p && p.getCurrentServer().map(c -> c.getServerInfo().getName())
        .filter(n -> n.equals(mgr.settings().lobbyServer())).isPresent() && mc.lobbyBridge != null) {
      mc.lobbyBridge.pushEvent(p, "setup");
      return;
    }
    List<String> l = new ArrayList<>();
    l.add(I18n.tr("networkcommands.einrichtung_von_erledigt", "doneCount", s.doneCount(), "size", SetupAssistant.STEPS.size()));
    for (SetupAssistant.Step st : SetupAssistant.STEPS) {
      l.add((s.done(st.id()) ? " <green>✔</green> " : " <gray>○</gray> ") + "<white>" + st.label() + "</white> <dark_gray>– "
          + Msg.esc(st.hint()));
    }
    l.add(I18n.tr("networkcommands.weiter_in_lobby_lobby_dann", "value", (mc.webUrl == null || mc.webUrl.isBlank() ? "" : I18n.tr("networkcommands.oder_im_dashboard_setup", "webUrl", mc.webUrl, "webUrl2", Msg.esc(mc.webUrl)))));
    CommandSupport.send(src, l);
  }

  /** /mc web – Registrierungscode fürs Dashboard; /mc web remove <name> – Konto löschen. */
  void web(CommandSource src, String[] a) {
    WebAccounts acc = mc.webAccounts;
    if (acc == null) {
      throw new UserException(I18n.tr("networkcommands.dashboard_ist_aus_mcnet_web"));
    }
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
    if (op.equals("list")) {
      List<String> names = acc.names();
      src.sendRichMessage(Msg.info(I18n.tr("networkcommands.dashboard_konten", "value", (names.isEmpty() ? I18n.tr("common.none")
          : Msg.esc(String.join(", ", names))))));
      return;
    }
    if (op.equals("remove") || op.equals("delete")) {
      String name = CommandSupport.arg(a, 2, I18n.tr("networkcommands.mc_web_remove"));
      src.sendRichMessage(acc.remove(name) ? Msg.ok(I18n.tr("networkcommands.dashboard_konto_von_geloescht", "name", Msg.esc(name)))
          : Msg.error(I18n.tr("networkcommands.kein_konto_fuer", "name", Msg.esc(name))));
      return;
    }
    if (!(src instanceof Player p)) {
      throw new UserException(I18n.tr("networkcommands.den_code_bekommst_du_nur"));
    }
    String code = acc.createCode(p.getUsername());
    String url = mc.webUrl;
    p.sendRichMessage(Msg.ok(I18n.tr("networkcommands.dein_dashboard_code_10_min", "code", code)));
    p.sendRichMessage(Msg.info(I18n.tr("networkcommands.oeffne_waehle_konto_erstellen_gib", "value", (url == null || url.isBlank()
        ? I18n.tr("networkcommands.dashboard_ueber_tailscale_siehe_readme")
        : I18n.tr("networkcommands.text", "url", url, "url2", Msg.esc(url))))));
  }

  /** /mc nodes [reload] – Knoten (Hetzner + Homelab) mit Status. */
  void nodes(CommandSource src, String[] a) {
    if (a.length > 1 && a[1].equalsIgnoreCase("reload")) {
      src.sendRichMessage(Msg.info(Msg.esc(mgr.reloadNodes())));
    }
    if (a.length > 2 && a[1].equalsIgnoreCase("wake")) {
      String n = a[2].toLowerCase(Locale.ROOT);
      src.sendRichMessage(Msg.info(I18n.tr("networkcommands.fahre_hoch", "n", n)));
      mgr.schedules().wakeNode(n).whenComplete((v, err) -> src.sendRichMessage(err == null
          ? Msg.ok(I18n.tr("networkcommands.ist_bereit", "n", n)) : Msg.error(Msg.describe(err))));
      return;
    }
    List<String> l = new ArrayList<>();
    l.add(I18n.tr("networkcommands.knoten"));
    for (NodeRegistry.Node n : mgr.nodes().all()) {
      int count = 0;
      int used = 0;
      for (ManagedServer s : mgr.all()) {
        if (s.node.equals(n.name)) {
          count++;
          if (s.running) {
            used += MinecraftVersions.parseRamMb(s.ram);
          }
        }
      }
      String ram = n.local() ? "" : I18n.tr("networkcommands.ram", "gb", HostStats.gb(used), "gb2", HostStats.gb(n.maxRamMb));
      l.add(I18n.tr("networkcommands.server", "value", (n.online ? "<green>●</green>" : "<red>●</red>"), "name", n.name, "value2", (n.local() ? I18n.tr("networkcommands.dieser_server") : Msg.esc(n.address)), "count", count, "ram", ram, "value3", (n.online || n.lastError == null ? "" : " <red>" + Msg.esc(n.lastError) + "</red>")));
    }
    if (mgr.nodes().remote().isEmpty()) {
      l.add(I18n.tr("networkcommands.noch_kein_homelab_knoten_siehe"));
    } else {
      l.add(I18n.tr("networkcommands.server_dort_anlegen_mc_create", "name", mgr.nodes().remote().get(0).name));
    }
    CommandSupport.send(src, l);
  }

  void link(CommandSource src) {
    if (!(src instanceof Player p)) {
      throw new UserException(I18n.tr("networkcommands.nur_fuer_spieler"));
    }
    DiscordBot d = mc.discordRef;
    if (d == null || !d.isEnabled()) {
      throw new UserException(I18n.tr("networkcommands.discord_ist_nicht_eingerichtet"));
    }
    String code = d.createLinkCode(p.getUsername());
    p.sendRichMessage(Msg.ok(I18n.tr("networkcommands.schreib_in_den_discord_kanal", "code", code)));
  }

  void whitelist(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "on" -> {
        state.setWhitelistOn(true);
        src.sendRichMessage(Msg.ok(I18n.tr("networkcommands.whitelist_ist_an_admins_kommen")));
      }
      case "off" -> {
        state.setWhitelistOn(false);
        src.sendRichMessage(Msg.ok(I18n.tr("networkcommands.whitelist_ist_aus_jeder_kann")));
      }
      case "add" -> {
        String n = CommandSupport.playerArg(a, 2, I18n.tr("networkcommands.mc_whitelist_add"));
        src.sendRichMessage(state.whitelistAdd(n)
            ? Msg.ok(I18n.tr("networkcommands.steht_jetzt_auf_whitelist", "n", n)) : Msg.info(I18n.tr("networkcommands.steht_schon_drauf", "n", n)));
      }
      case "remove" -> {
        String n = CommandSupport.playerArg(a, 2, I18n.tr("networkcommands.mc_whitelist_remove"));
        src.sendRichMessage(state.whitelistRemove(n)
            ? Msg.ok(I18n.tr("networkcommands.wurde_entfernt", "n", n)) : Msg.error(I18n.tr("networkcommands.steht_nicht_drauf", "n", n)));
      }
      default -> {
        List<String> names = state.whitelistNames();
        src.sendRichMessage(Msg.info(I18n.tr("networkcommands.whitelist_ist_spieler", "value", (state.whitelistOn()
            ? I18n.tr("networkcommands.an") : I18n.tr("networkcommands.aus")), "size", names.size())));
        if (!names.isEmpty()) {
          src.sendRichMessage(I18n.tr("networkcommands.text_3", "join", String.join(I18n.tr("networkcommands.text_2"), names)));
        }
      }
    }
  }

  void admins(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        String n = CommandSupport.playerArg(a, 2, I18n.tr("networkcommands.mc_admins_add"));
        src.sendRichMessage(state.addAdmin(n)
            ? Msg.ok(I18n.tr("networkcommands.ist_jetzt_admin", "n", n)) : Msg.info(I18n.tr("networkcommands.ist_schon_admin", "n", n)));
      }
      case "remove" -> {
        String n = CommandSupport.playerArg(a, 2, I18n.tr("networkcommands.mc_admins_remove"));
        if (mgr.settings().admins().contains(n.toLowerCase(Locale.ROOT))) {
          throw new UserException(I18n.tr("networkcommands.steht_in_mcnet_admins_env", "n", n));
        }
        src.sendRichMessage(state.removeAdmin(n)
            ? Msg.ok(I18n.tr("networkcommands.ist_kein_admin_mehr", "n", n)) : Msg.error(I18n.tr("networkcommands.ist_kein_admin", "n", n)));
      }
      default -> {
        src.sendRichMessage(Msg.info(I18n.tr("networkcommands.admins_aus_env", "join", String.join(", ", mgr.settings().admins()))));
        src.sendRichMessage(Msg.info(I18n.tr("networkcommands.im_spiel_ernannt", "value", (state.extraAdmins().isEmpty() ? "–" : String.join(", ", state.extraAdmins())))));
      }
    }
  }

  void showSettings(CommandSource src) {
    Settings c = mgr.settings();
    CommandSupport.send(src, List.of(
        I18n.tr("networkcommands.einstellungen_aendern_mc_set"),
        I18n.tr("networkcommands.maxrunning_gleichzeitig_laufende_server", "maxRunning", c.maxRunning()),
        I18n.tr("networkcommands.defaultram_standard_ram", "defaultRam", c.defaultRam()),
        I18n.tr("networkcommands.maxram_maximal_ram_pro_server", "formatRam", Settings.formatRam(c.maxRamMb())),
        I18n.tr("networkcommands.idle_min_leere_server_schlafen", "idleMinutes", c.idleMinutes()),
        I18n.tr("networkcommands.reserve_ram_beim_starten_immer", "formatRam", Settings.formatRam(c.ramReserveMb())),
        I18n.tr("networkcommands.restart_taeglicher_neustart_laufender_server", "value", (state.restartTime() == null ? I18n.tr("common.off") : state.restartTime())),
        I18n.tr("networkcommands.immer_an", "value", (state.alwaysOn().isEmpty() ? "–" : String.join(", ", state.alwaysOn()))),
        I18n.tr("networkcommands.host", "hostText", hostText()),
        I18n.tr("networkcommands.address_fuer_direktverbindungen_z_b", "value", (state.address() == null ? "–" : state.address())),
        I18n.tr("lang.setting_line", "lang", I18n.defaultLanguage(), "languages", String.join(", ", I18n.languages()))));
  }

  /** Ändert eine Live-Einstellung, speichert sie und wendet sie sofort an. */
  void set(CommandSource src, String[] a) {
    String usage = I18n.tr("networkcommands.mc_set");
    String key = CommandSupport.arg(a, 1, usage);
    String val = CommandSupport.arg(a, 2, usage);
    Settings c = mgr.settings();
    try {
      switch (key) {
        case "maxrunning" -> {
          int v = Integer.parseInt(val);
          if (v < 0 || v > 20) {
            throw new UserException(I18n.tr("networkcommands.maxrunning_muss_zwischen_0_und"));
          }
          state.setSettings(v, null, null, null);
        }
        case "defaultram" -> {
          int mb = MinecraftVersions.parseRamMb(val);
          if (mb < 512 || mb > c.maxRamMb()) {
            throw new UserException(I18n.tr("networkcommands.defaultram_muss_zwischen_512m_und", "formatRam", Settings.formatRam(c.maxRamMb())));
          }
          state.setSettings(null, Settings.formatRam(mb), null, null);
        }
        case "maxram" -> {
          int mb = MinecraftVersions.parseRamMb(val);
          if (mb < 512 || mb > 65536 || mb < MinecraftVersions.parseRamMb(c.defaultRam())) {
            throw new UserException(I18n.tr("networkcommands.maxram_muss_mindestens_defaultram_sein", "defaultRam", c.defaultRam()));
          }
          state.setSettings(null, null, mb, null);
        }
        case "language", "sprache" -> {
          String lang = val.equalsIgnoreCase("reset") ? null : I18n.normalize(val);
          if (lang == null && !val.equalsIgnoreCase("reset")) {
            throw new UserException(I18n.tr("lang.unknown", "lang", val, "languages", String.join(", ", I18n.languages())));
          }
          Languages.setNetworkDefault(lang);
        }
        case "address" -> {
          if (val.equalsIgnoreCase("reset")) {
            state.setAddress(null);
          } else if (!val.matches("[A-Za-z0-9.\\-]{3,100}(:[0-9]{1,5})?")) {
            throw new UserException(I18n.tr("networkcommands.adresse_z_b_203_0"));
          } else {
            state.setAddress(val.toLowerCase(Locale.ROOT));
          }
        }
        case "restart" -> {
          if (val.equalsIgnoreCase("off") || val.equalsIgnoreCase("aus")) {
            state.setRestartTime(null);
          } else if (val.matches("([01][0-9]|2[0-3]):[0-5][0-9]")) {
            state.setRestartTime(val);
          } else {
            throw new UserException(I18n.tr("networkcommands.uhrzeit_als_hh_mm_z"));
          }
        }
        case "reserve" -> {
          int mb = MinecraftVersions.parseRamMb(val);
          if (mb < 0 || mb > 8192) {
            throw new UserException(I18n.tr("networkcommands.reserve_muss_zwischen_0m_und"));
          }
          state.setRamReserve(mb);
        }
        case "idle" -> {
          int v = Integer.parseInt(val.replace("min", ""));
          if (v < 0 || v > 1440) {
            throw new UserException(I18n.tr("networkcommands.idle_muss_zwischen_0_und"));
          }
          state.setSettings(null, null, null, v);
        }
        default -> throw new UserException(I18n.tr("networkcommands.unbekannt", "key", key, "usage", usage));
      }
    } catch (NumberFormatException e) {
      throw new UserException(I18n.tr("networkcommands.ist_keine_zahl", "val", val));
    }
    mgr.applySettings(state.applyTo(baseSettings));
    src.sendRichMessage(Msg.ok(I18n.tr("networkcommands.gespeichert_und_aktiv", "key", key, "val", Msg.esc(val))));
  }

  static String hostText() {
    HostStats.Mem m = HostStats.memory();
    return m == null ? I18n.tr("common.unknown") : I18n.tr("networkcommands.frei_von", "gb", HostStats.gb(m.availableMb()), "gb2", HostStats.gb(m.totalMb()));
  }

  void motd(CommandSource src, String[] a) {
    if (a.length < 2) {
      throw new UserException(I18n.tr("networkcommands.benutzung_mc_motd_oder_mc"));
    }
    String text = String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length));
    if (text.equalsIgnoreCase("reset")) {
      state.setMotd(null);
      src.sendRichMessage(Msg.ok(I18n.tr("networkcommands.motd_zurueckgesetzt_velocity_toml")));
      return;
    }
    if (text.length() > 300) {
      throw new UserException(I18n.tr("networkcommands.motd_ist_zu_lang_max"));
    }
    state.setMotd(text);
    src.sendRichMessage(Msg.ok(I18n.tr("networkcommands.motd_gesetzt")) );
    src.sendRichMessage(text);
  }

  void discord(CommandSource src, String[] a) {
    DiscordBot d = mc.discordRef;
    if (d == null) {
      throw new UserException(I18n.tr("networkcommands.discord_ist_nicht_initialisiert"));
    }
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
    switch (op) {
      case "reload" -> src.sendRichMessage(Msg.info(Msg.esc(d.reload())));
      case "test" -> {
        d.event(I18n.shared(() -> I18n.tr("networkcommands.testnachricht_von_mcnet", "md", DiscordBot.md(CommandSupport.who(src)))), null);
        src.sendRichMessage(Msg.info(I18n.tr("networkcommands.testnachricht_geschickt_status", "statusText", Msg.esc(d.statusText()))));
      }
      default -> src.sendRichMessage(Msg.info(I18n.tr("networkcommands.discord_befehle_mc_discord_reload", "statusText", Msg.esc(d.statusText()))));
    }
  }

  void chat(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    if (op.equals("on") || op.equals("off")) {
      String server = CommandSupport.arg(a, 2, I18n.tr("networkcommands.mc_chat_on_off"));
      if (mgr.get(server) == null && !server.equals(mgr.settings().lobbyServer())) {
        throw new UserException(I18n.tr("networkcommands.server_gibt_es_nicht", "server", server));
      }
      state.setChatExcluded(server, op.equals("off"));
      src.sendRichMessage(Msg.ok(server + (op.equals("off")
          ? I18n.tr("networkcommands.ist_jetzt_vom_netzwerk_chat") : I18n.tr("networkcommands.ist_wieder_im_netzwerk_chat"))));
      return;
    }
    List<String> ex = state.chatExcluded();
    src.sendRichMessage(Msg.info(I18n.tr("networkcommands.netzwerk_chat_ausgeschaltet_fuer", "value", (ex.isEmpty() ? "–" : String.join(", ", ex)))));
    src.sendRichMessage(Msg.info(I18n.tr("networkcommands.aendern_mc_chat_on_off")));
  }
}
