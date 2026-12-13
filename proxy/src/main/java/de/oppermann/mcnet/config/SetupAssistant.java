package de.oppermann.mcnet.config;

import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Einrichtungs-Assistent: vier Schritte, deren Fortschritt sich Lobby (Menü) und Dashboard teilen.
 * "Erster Server" gilt automatisch als erledigt, sobald es einen Server gibt; die anderen Schritte
 * hakt man ab (oder überspringt sie).
 */
public final class SetupAssistant {

  public record Step(String id, String label, String hint) {
  }

  public static final List<Step> STEPS = List.of(
      new Step("server", "Ersten Server anlegen", "Typ, Version und RAM wählen – danach kannst du direkt drauf"),
      new Step("rules", "Regeln & Grenzen", "Wer darf rein und Server anlegen, RAM-Grenzen, Schlafmodus"),
      new Step("lobby", "Lobby gestalten", "Spawn setzen, NPCs oder Portale zu deinen Servern, Text in der Serverliste"),
      new Step("extras", "Extras verbinden", "Dashboard, Discord, Bedrock-Crossplay, Live-Karte"));

  private final ServerManager mgr;
  private final NetworkState state;
  private final Supplier<String> webUrl;
  private final BooleanSupplier discord;
  private final Path pluginsDir;

  public SetupAssistant(ServerManager mgr, NetworkState state, Supplier<String> webUrl, BooleanSupplier discord, Path pluginsDir) {
    this.mgr = mgr;
    this.state = state;
    this.webUrl = webUrl;
    this.discord = discord;
    this.pluginsDir = pluginsDir;
  }

  static boolean known(String step) {
    return STEPS.stream().anyMatch(s -> s.id().equals(step));
  }

  public boolean done(String step) {
    if (state.setupDone().contains(step)) {
      return true;
    }
    return step.equals("server") && !mgr.all().isEmpty();
  }

  public int doneCount() {
    int n = 0;
    for (Step s : STEPS) {
      if (done(s.id())) {
        n++;
      }
    }
    return n;
  }

  /** Soll der Assistent (Willkommens-Hinweis, Banner) noch erscheinen? */
  public boolean show() {
    return !state.setupDismissed() && doneCount() < STEPS.size();
  }

  /** Bedrock-Crossplay installiert? (Geyser/Floodgate liegen neben dem mcnet-Plugin) */
  public boolean bedrock() {
    if (pluginsDir == null || !Files.isDirectory(pluginsDir)) {
      return false;
    }
    try (Stream<Path> s = Files.list(pluginsDir)) {
      return s.map(p -> p.getFileName().toString().toLowerCase(Locale.ROOT))
          .anyMatch(f -> f.startsWith("geyser") && f.endsWith(".jar"));
    } catch (IOException e) {
      return false;
    }
  }

  /** Änderung: done/undo/skip &lt;Schritt&gt;, dismiss, show, reset. */
  public void apply(String op, String step) {
    switch (op == null ? "" : op) {
      case "done", "skip" -> {
        requireStep(step);
        state.setSetupDone(step, true);
      }
      case "undo" -> {
        requireStep(step);
        state.setSetupDone(step, false);
      }
      case "dismiss" -> state.setSetupDismissed(true);
      case "show" -> state.setSetupDismissed(false);
      case "reset" -> state.resetSetup();
      case "", "status" -> {
        // nur lesen
      }
      default -> throw new UserException("Unbekannt: " + op);
    }
  }

  private static void requireStep(String step) {
    if (step == null || !known(step)) {
      throw new UserException("Schritt gibt es nicht: " + step);
    }
  }

  /** Alles, was Lobby-Menü und Dashboard für den Assistenten brauchen. */
  public Map<String, Object> status() {
    Map<String, Object> out = new LinkedHashMap<>();
    List<Object> steps = new ArrayList<>();
    for (Step s : STEPS) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", s.id());
      m.put("label", s.label());
      m.put("hint", s.hint());
      m.put("done", done(s.id()));
      steps.add(m);
    }
    out.put("steps", steps);
    out.put("done", doneCount());
    out.put("total", STEPS.size());
    out.put("show", show());
    out.put("dismissed", state.setupDismissed());
    List<String> names = new ArrayList<>();
    for (ManagedServer s : mgr.all()) {
      names.add(s.name);
    }
    out.put("servers", names);

    Settings c = mgr.settings();
    Map<String, Object> rules = new LinkedHashMap<>();
    rules.put("maxrunning", c.maxRunning());
    rules.put("defaultram", c.defaultRam());
    rules.put("maxram", Settings.formatRam(c.maxRamMb()));
    rules.put("idle", c.idleMinutes());
    rules.put("whitelist", state.whitelistOn());
    rules.put("creators", state.creators().size());
    rules.put("playerServers", state.playerServers());
    rules.put("playerRam", Settings.formatRam(state.playerRamMb()));
    out.put("rules", rules);

    String url = webUrl.get();
    Map<String, Object> extras = new LinkedHashMap<>();
    extras.put("dashboard", Map.of("ok", url != null && !url.isBlank(), "url", url == null ? "" : url));
    extras.put("discord", Map.of("ok", discord.getAsBoolean()));
    extras.put("bedrock", Map.of("ok", bedrock()));
    extras.put("map", Map.of("ok", !state.liveMaps().isEmpty(), "servers", state.liveMaps()));
    out.put("extras", extras);
    return out;
  }
}
