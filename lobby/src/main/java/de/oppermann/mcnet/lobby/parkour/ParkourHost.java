package de.oppermann.mcnet.lobby.parkour;

import de.oppermann.mcnet.lobby.ui.Text;
import java.util.Map;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

/** Was der Parkour vom Lobby-Plugin braucht. Im Test steht hier eine Attrappe statt eines Servers. */
public interface ParkourHost {

  /** Für den Scheduler. */
  Plugin plugin();

  /** Bau-Modus: Parkour-Platten lösen dann nichts aus. */
  boolean isBuilder(Player p);

  /** Normale Lobby-Gegenstände zurückgeben (nach dem Lauf). */
  void restoreItems(Player p);

  /** Etwas einige Ticks später im Hauptthread ausführen. */
  void later(Runnable task, long ticks);

  /** Nachricht an das mcnet-Plugin auf Velocity (z. B. neuer Rekord für Discord). */
  void sendToProxy(Player p, String action, Map<String, Object> params);

  /** Hotbar während eines Laufs: Checkpoint, Neustart, Aufgeben. */
  default void giveRunItems(Player p) {
    PlayerInventory inv = p.getInventory();
    inv.setItem(Parkour.SLOT_CHECKPOINT, Text.item(Parkour.ITEM_CHECKPOINT, "<aqua><b>Zum Checkpoint",
        "Rechtsklick: zurück zum letzten Checkpoint"));
    inv.setItem(Parkour.SLOT_RESTART, Text.item(Parkour.ITEM_RESTART, "<yellow><b>Neu starten",
        "Rechtsklick: zurück zum Start"));
    inv.setItem(Parkour.SLOT_QUIT, Text.item(Parkour.ITEM_QUIT, "<red><b>Aufgeben", "Rechtsklick: Parkour beenden"));
  }
}
