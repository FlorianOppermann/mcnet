package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * Spielregeln, Schwierigkeit, Zeit und Wetter eines Servers – Velocity setzt sie per RCON, das geht
 * also auf jedem Server (auch Vanilla/Fabric). Für Admins und den Besitzer eines Spieler-Servers.
 */
final class RulesMenu {

  private static final List<String> DIFFICULTIES = List.of("peaceful", "easy", "normal", "hard");

  private final Menus menus;

  RulesMenu(Menus menus) {
    this.menus = menus;
  }

  /** back: wohin "Zurück" führt. */
  void open(Player p, String server, Gui.Action back) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("server", server);
    menus.bridge().request(p, "rules", params, data -> show(p, server, data, back));
  }

  private void set(Player p, String server, String what, Object value, Gui.Action back) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("server", server);
    params.put("what", what);
    params.put("value", value);
    menus.bridge().request(p, "ruleset", params, data -> show(p, server, data, back));
  }

  private void show(Player p, String server, Map<String, Object> data, Gui.Action back) {
    Gui gui = new Gui(6, I18n.tr("rulesmenu.title", "name", server));
    String diff = String.valueOf(data.get("difficulty"));
    int di = Math.max(0, DIFFICULTIES.indexOf(diff));
    String next = DIFFICULTIES.get((di + 1) % DIFFICULTIES.size());
    gui.set(1, Text.item(Material.IRON_SWORD, I18n.tr("rulesmenu.difficulty", "value", I18n.tr("rulesmenu.difficulty." + diff)),
        I18n.tr("rulesmenu.click_next", "value", I18n.tr("rulesmenu.difficulty." + next))),
        pl -> set(pl, server, "difficulty", next, back));
    gui.set(3, Text.item(Material.SUNFLOWER, I18n.tr("rulesmenu.time.day")), pl -> set(pl, server, "time", "day", back));
    gui.set(4, Text.item(Material.CLOCK, I18n.tr("rulesmenu.time.noon")), pl -> set(pl, server, "time", "noon", back));
    gui.set(5, Text.item(Material.BLACK_DYE, I18n.tr("rulesmenu.time.night")), pl -> set(pl, server, "time", "night", back));
    gui.set(7, Text.item(Material.LIGHT_BLUE_DYE, I18n.tr("rulesmenu.weather.clear")), pl -> set(pl, server, "weather", "clear", back));
    gui.set(8, Text.item(Material.WATER_BUCKET, I18n.tr("rulesmenu.weather.rain")), pl -> set(pl, server, "weather", "rain", back));
    int slot = 9;
    for (Object o : Json.arr(data.get("rules"))) {
      if (slot >= 45) {
        break;
      }
      Map<String, Object> r = Json.obj(o);
      String id = String.valueOf(r.get("id"));
      String label = String.valueOf(r.get("label"));
      String value = String.valueOf(r.get("value"));
      String def = String.valueOf(r.get("default"));
      String defLine = value.equals(def) ? "" : I18n.tr("rulesmenu.default", "value", def);
      if ("flag".equals(r.get("type"))) {
        boolean on = "true".equals(value);
        gui.set(slot++, Text.item(on ? Material.LIME_DYE : Material.GRAY_DYE,
            (on ? "<green>" : "<gray>") + Text.esc(label),
            on ? I18n.tr("rulesmenu.on") : I18n.tr("rulesmenu.off"), I18n.tr("rulesmenu.click_toggle"), defLine),
            pl -> set(pl, server, id, !on, back));
      } else {
        gui.set(slot++, Text.item(Material.COMPARATOR, "<aqua>" + Text.esc(label),
            I18n.tr("rulesmenu.value", "value", value), I18n.tr("rulesmenu.click_number", "max", r.get("max")), defLine),
            pl -> {
              pl.closeInventory();
              menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta),
                  label, I18n.tr("rulesmenu.number_label", "max", r.get("max")),
                  "/mc rules " + server + " " + id + " ", v -> set(pl, server, id, v.strip(), back)));
            });
      }
    }
    gui.set(49, Text.item(Material.ARROW, I18n.tr("rulesmenu.back")), back);
    gui.set(53, Text.item(Material.CLOCK, I18n.tr("rulesmenu.refresh")), pl -> open(pl, server, back));
    gui.open(p);
  }
}
