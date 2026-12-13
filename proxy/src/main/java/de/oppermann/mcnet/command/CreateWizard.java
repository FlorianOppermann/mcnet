package de.oppermann.mcnet.command;

import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ModpackInstaller;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Klickbarer Chat-Assistent zum Erstellen eines Servers (Fallback für Clients ohne Dialoge). */
public final class CreateWizard {

  public static final List<String> TYPES = List.of("paper", "purpur", "fabric", "modpack", "neoforge", "forge");
  static final List<String> RAMS = List.of("1G", "2G", "3G", "4G", "6G");
  static final List<String> MODES = List.of("survival", "creative", "adventure");
  static final List<String> DIFFICULTIES = List.of("peaceful", "easy", "normal", "hard");
  static final List<String> LEVELS = List.of("normal", "flat", "amplified", "large_biomes");

  private CreateWizard() {
  }

  public static final class Draft {
    String name = "";
    String type = "paper";
    String version = "latest";
    String ram;
    String mode = "survival";
    String difficulty = "normal";
    String level = "normal";
    String seed = "";
    String pack = "";
    String loader = "neoforge";

    public Draft(String ram) {
      this.ram = ram;
    }

    public void set(String field, String value) {
      String v = value.trim();
      switch (field) {
        case "name" -> {
          String n = v.toLowerCase(Locale.ROOT);
          if (!ServerManager.NAME.matcher(n).matches()) {
            throw new UserException("Name ungültig: nur a-z, 0-9 und '-', max. 24 Zeichen.");
          }
          name = n;
        }
        case "type" -> {
          type = check(v, TYPES);
          if ((type.equals("modpack") || type.equals("neoforge") || type.equals("forge"))
              && version.equals("latest")) {
            version = "1.21.1"; // Modpacks brauchen eine feste Version
          }
        }
        case "version" -> {
          String n = MinecraftVersions.normalize(v);
          version = n.equals("LATEST") ? "latest" : n;
        }
        case "ram" -> {
          MinecraftVersions.parseRamMb(v);
          ram = v.toUpperCase(Locale.ROOT);
        }
        case "mode" -> mode = check(v, MODES);
        case "difficulty" -> difficulty = check(v, DIFFICULTIES);
        case "level" -> level = check(v, LEVELS);
        case "pack" -> {
          ModpackInstaller.parse(v);
          pack = v;
        }
        case "loader" -> loader = ModpackInstaller.checkLoader(v);
        case "seed" -> {
          if (!v.isEmpty() && !ServerManager.OPTION_VALUE.matcher(v).matches()) {
            throw new UserException("Seed ungültig.");
          }
          seed = v;
        }
        default -> throw new UserException("Unbekanntes Feld: " + field);
      }
    }

    private static String check(String v, List<String> allowed) {
      String x = v.toLowerCase(Locale.ROOT);
      if (!allowed.contains(x)) {
        throw new UserException("Möglich: " + String.join(", ", allowed));
      }
      return x;
    }

    public String[] toCreateArgs() {
      List<String> a = new ArrayList<>(List.of("create", name, type, version, "ram=" + ram,
          "mode=" + mode, "difficulty=" + difficulty, "level=" + level));
      if (!seed.isEmpty()) {
        a.add("seed=" + seed);
      }
      if (type.equals("modpack")) {
        a.add("pack=" + pack);
        a.add("loader=" + loader);
      }
      return a.toArray(String[]::new);
    }
  }

  public static List<String> render(Draft d, Settings cfg) {
    List<String> l = new ArrayList<>();
    l.add("<gold><b>Neuer Server</b></gold> <gray>– klick dich durch:</gray>");
    l.add(" <gray>Name:</gray> " + (d.name.isEmpty() ? "<red>(fehlt)</red>" : "<white>" + d.name + "</white>")
        + " " + suggest("/mc wizard name ", "[ändern]"));
    l.add(row("Typ", "type", TYPES, d.type));
    if (d.type.equals("modpack")) {
      l.add(" <gray>Modpack:</gray> " + (d.pack.isEmpty() ? "<red>(fehlt)</red>"
          : "<white>" + Msg.esc(d.pack) + "</white>") + " "
          + suggest("/mc wizard pack curseforge:", "[CurseForge]") + " "
          + suggest("/mc wizard pack modrinth:", "[Modrinth]"));
      l.add(row("Loader", "loader", ModpackInstaller.LOADERS, d.loader));
      l.add(" <dark_gray>Version = Minecraft-Version des Packs (steht auf der Modpack-Seite)</dark_gray>");
    }
    List<String> versions = new ArrayList<>(McCommand.VERSION_HINTS.subList(0, 6));
    if (!versions.contains(d.version)) {
      versions.add(d.version);
    }
    l.add(row("Version", "version", versions, d.version) + " " + suggest("/mc wizard version ", "[andere]"));
    List<String> rams = new ArrayList<>();
    for (String r : RAMS) {
      if (MinecraftVersions.parseRamMb(r) <= cfg.maxRamMb()) {
        rams.add(r);
      }
    }
    if (!rams.contains(d.ram)) {
      rams.add(d.ram);
    }
    l.add(row("RAM", "ram", rams, d.ram));
    l.add(row("Modus", "mode", MODES, d.mode));
    l.add(row("Schwierigkeit", "difficulty", DIFFICULTIES, d.difficulty));
    l.add(row("Welt", "level", LEVELS, d.level));
    l.add(" <gray>Seed:</gray> " + (d.seed.isEmpty() ? "<dark_gray>zufällig</dark_gray>"
        : "<white>" + d.seed + "</white>") + " " + suggest("/mc wizard seed ", "[ändern]"));
    l.add(" <click:run_command:'/mc wizard create'><green><b>[✔ Erstellen]</b></green></click>  "
        + "<click:run_command:'/mc wizard cancel'><red>[✖ Abbrechen]</red></click>");
    return l;
  }

  private static String row(String label, String field, List<String> options, String selected) {
    StringBuilder b = new StringBuilder(" <gray>" + label + ":</gray>");
    for (String o : options) {
      if (o.equals(selected)) {
        b.append(" <green><b>[").append(o).append("]</b></green>");
      } else {
        b.append(" <click:run_command:'/mc wizard ").append(field).append(' ').append(o)
            .append("'><gray>[").append(o).append("]</gray></click>");
      }
    }
    return b.toString();
  }

  private static String suggest(String cmd, String label) {
    return "<click:suggest_command:'" + cmd + "'><aqua>" + label + "</aqua></click>";
  }
}
