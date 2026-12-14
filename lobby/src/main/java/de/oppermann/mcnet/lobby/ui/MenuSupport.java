package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Gemeinsame Bausteine der Menüs: Status-Anzeigen, Zeilen für Server, Bestätigen-Dialog, Aktion mit Rückmeldung. */
final class MenuSupport {

  private MenuSupport() {
  }

  static Material statusMaterial(String status) {
    return switch (status) {
      case "running" -> Material.LIME_CONCRETE;
      case "starting" -> Material.YELLOW_CONCRETE;
      case "busy" -> Material.ORANGE_CONCRETE;
      default -> Material.GRAY_CONCRETE;
    };
  }

  static String statusText(String status) {
    return switch (status) {
      case "running" -> I18n.tr("menusupport.laeuft");
      case "starting" -> I18n.tr("menusupport.startet");
      case "busy" -> I18n.tr("menusupport.wird_gestoppt");
      default -> I18n.tr("menusupport.schlaeft_startet_beim_beitreten");
    };
  }

  static List<Map<String, Object>> servers(Map<String, Object> data) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (Object o : Json.arr(data.get("servers"))) {
      out.add(Json.obj(o));
    }
    return out;
  }

  static String s(Map<String, Object> m, String key) {
    return String.valueOf(m.getOrDefault(key, ""));
  }

  /** "RAM 3,1/7,5 GB · CPU 40 %" oder leer. */
  static String usageLine(Map<String, Object> srv) {
    if (!srv.containsKey("memMb")) {
      return "";
    }
    return String.format(java.util.Locale.GERMANY, I18n.tr("menusupport.ram_1f_1f_gb_cpu"),
        ((Number) srv.get("memMb")).doubleValue() / 1024, ((Number) srv.get("limitMb")).doubleValue() / 1024,
        srv.get("cpu"));
  }

  /** Version zum Anzeigen – bei "LATEST" mit echter Version, z. B. "latest (1.21.4)". */
  static String ver(Map<String, Object> srv) {
    String label = s(srv, "versionLabel");
    return label.isEmpty() ? s(srv, "version") : label;
  }

  /** "paper 1.21.4" bzw. "Modpack craftoria (neoforge 1.21.1)". */
  static String typeLine(Map<String, Object> srv) {
    if (srv.containsKey("software")) {
      return I18n.tr("menusupport.eigene_jar", "s", Text.esc(s(srv, "software")), "ver", ver(srv));
    }
    if (srv.containsKey("experimental")) {
      return I18n.tr("menusupport.experimental", "s", s(srv, "type"), "ver", ver(srv));
    }
    if (srv.containsKey("modded") && !srv.containsKey("pack")) {
      return I18n.tr("menusupport.mod_server", "s", s(srv, "loader"), "ver", ver(srv));
    }
    if (srv.containsKey("pack")) {
      String pack = s(srv, "pack");
      int slash = pack.lastIndexOf('/');
      int colon = pack.indexOf(':');
      String shortName = slash >= 0 ? pack.substring(slash + 1) : colon >= 0 ? pack.substring(colon + 1) : pack;
      return I18n.tr("menusupport.modpack", "shortName", Text.esc(shortName), "s", s(srv, "loader"), "ver", ver(srv));
    }
    return s(srv, "type") + " " + ver(srv);
  }

  /** "⚠ Wartung bis 18:00 – Grund" oder leer. */
  static String maintLine(Map<String, Object> srv) {
    if (srv.get("maintenance") == null) {
      return "";
    }
    Map<String, Object> m = Json.obj(srv.get("maintenance"));
    return I18n.tr("menusupport.wartung", "s", Text.esc(s(m, "untilText")), "value", (m.get("reason") == null ? "" : " – " + Text.esc(s(m, "reason"))));
  }

  static boolean dialogs(Map<String, Object> meta) {
    return Boolean.TRUE.equals(meta.get("dialogs"));
  }

  static boolean stepDone(Map<String, Object> data, String id) {
    for (Object o : (List<?>) data.getOrDefault("steps", List.of())) {
      if (o instanceof Map<?, ?> m && id.equals(m.get("id"))) {
        return Boolean.TRUE.equals(m.get("done"));
      }
    }
    return false;
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> extra(Map<String, Object> data, String key) {
    Object e = data.get("extras") instanceof Map<?, ?> m ? m.get(key) : null;
    return e instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
  }

  static List<String> durations() {
    return Menus.DURATIONS;
  }

  interface Change {
    String run();
  }

  /** Führt eine Änderung aus, meldet das Ergebnis und öffnet das Menü wieder. */
  static void act(Player p, Change change, Gui.Action then) {
    try {
      p.sendRichMessage(Text.PREFIX + I18n.tr("menusupport.text", "run", change.run()));
    } catch (IllegalArgumentException e) {
      p.sendRichMessage(Text.PREFIX + I18n.tr("menusupport.text_2", "message", Text.esc(e.getMessage())));
    }
    then.run(p);
  }

  static void confirm(Player p, String question, Gui.Action yes, Gui.Action no) {
    Gui c = new Gui(3, "<dark_red>" + Text.esc(question));
    c.set(11, Text.item(Material.RED_CONCRETE, I18n.tr("menusupport.ja")), yes);
    c.set(15, Text.item(Material.LIME_CONCRETE, I18n.tr("menusupport.nein")), no);
    c.open(p);
  }
}
