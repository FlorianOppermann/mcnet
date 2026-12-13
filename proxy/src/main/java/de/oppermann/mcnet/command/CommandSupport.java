package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebCommandSource;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Kleine Helfer für Befehle: Argumente lesen, Optionen parsen, Zeilen senden, Vorschläge filtern. */
final class CommandSupport {

  private CommandSupport() {
  }

  static String joinFrom(String[] a, int from) {
    return a.length <= from ? null : String.join(" ", java.util.Arrays.copyOfRange(a, from, a.length));
  }

  static boolean has(String[] a, int i, String... values) {
    if (a.length <= i) {
      return false;
    }
    for (String v : values) {
      if (a[i].equalsIgnoreCase(v)) {
        return true;
      }
    }
    return false;
  }

  static String arg(String[] a, int i, String usage) {
    if (a.length <= i || a[i].isBlank()) {
      throw new UserException("Benutzung: " + usage);
    }
    return a[i].toLowerCase(Locale.ROOT);
  }

  static String who(CommandSource src) {
    return src instanceof Player p ? p.getUsername() : src instanceof WebCommandSource w ? w.name() : "Konsole";
  }

  static Map<String, String> parseOptions(String[] a, int from) {
    Map<String, String> opts = new LinkedHashMap<>();
    for (int i = from; i < a.length; i++) {
      int eq = a[i].indexOf('=');
      if (eq <= 0 || eq == a[i].length() - 1) {
        throw new UserException("Option '" + a[i] + "' muss die Form key=value haben.");
      }
      opts.put(a[i].substring(0, eq).toLowerCase(Locale.ROOT), a[i].substring(eq + 1));
    }
    return opts;
  }

  static String listOr(List<String> l) {
    return l == null || l.isEmpty() ? "–" : String.join(", ", l);
  }

  static void send(CommandSource src, List<String> lines) {
    for (String line : lines) {
      if (line == null) {
        continue;
      }
      src.sendRichMessage(line);
    }
  }

  static String playerArg(String[] a, int i, String usage) {
    if (a.length <= i || !McCommand.PLAYER_NAME.matcher(a[i]).matches()) {
      throw new UserException("Benutzung: " + usage + " (gültiger Minecraft-Name)");
    }
    return a[i];
  }

  static List<String> filter(List<String> options, String prefix) {
    String p = prefix.toLowerCase(Locale.ROOT);
    return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p)).toList();
  }
}
