package de.oppermann.mcnet.node;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.util.FileUtils;
import de.oppermann.mcnet.util.Tar;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Dateien der Server eines Knotens. Pfade sind relativ zum Server-Ordner des Knotens,
 * also "survival/plugins/x.jar". Lokal: direkt aufs Dateisystem. Entfernt: Docker-API.
 */
public interface ServerFiles {

  /** mtime in Millisekunden (0 = unbekannt). */
  record FileInfo(String name, boolean dir, long size, long mtime) {
    FileInfo(String name, boolean dir, long size) {
      this(name, dir, size, 0);
    }
  }

  /** Was beim Klonen nicht mitkommt. */
  List<String> CLONE_EXCLUDES = List.of("logs", "crash-reports", "session.lock", "world/session.lock",
      ".rcon-cli.env", ".rcon-cli.yaml");

  Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_.+\\-\\[\\]() ]{1,120}");

  boolean exists(String rel) throws IOException;

  /** Direkter Inhalt eines Ordners (leer, wenn es ihn nicht gibt). */
  List<FileInfo> list(String rel) throws IOException;

  /** Anfang einer Datei (höchstens max Bytes) oder null, wenn es sie nicht gibt. */
  byte[] read(String rel, int max) throws IOException;

  void write(String rel, InputStream in, long size) throws IOException;

  /** Kopiert den Inhalt von localDir nach rel (überschreibt vorhandene Dateien). */
  void push(Path localDir, String rel) throws IOException;

  /** Holt rel (Ordner) nach localDir; filter bekommt Pfade relativ zu rel. */
  void pull(String rel, Path localDir, Predicate<String> filter) throws IOException;

  void delete(String rel) throws IOException;

  void move(String from, String to) throws IOException;

  /** Kopiert einen Server-Ordner (ohne CLONE_EXCLUDES). */
  void copyServer(String from, String to) throws IOException;

  /** Belegung des Server-Laufwerks in Prozent (0–100). */
  int diskPercent() throws IOException;

  /** Prüft einen relativen Pfad: keine "..", kein absoluter Pfad, nur harmlose Zeichen. */
  static String check(String rel) {
    if (rel == null) {
      throw new UserException(I18n.tr("serverfiles.pfad_fehlt"));
    }
    String r = rel.replace('\\', '/');
    while (r.endsWith("/")) {
      r = r.substring(0, r.length() - 1);
    }
    if (r.isEmpty() || r.startsWith("/")) {
      throw new UserException(I18n.tr("serverfiles.ungueltiger_pfad"));
    }
    for (String seg : r.split("/")) {
      if (seg.equals(".") || seg.equals("..") || !SEGMENT.matcher(seg).matches()) {
        throw new UserException(I18n.tr("serverfiles.ungueltiger_pfad_2", "rel", rel));
      }
    }
    return r;
  }

  // ================================================================ lokal

  final class Local implements ServerFiles {
    private final Path root;

    public Local(Path root) {
      this.root = root;
    }

    Path resolve(String rel) {
      Path p = root.resolve(check(rel)).normalize();
      if (!p.startsWith(root.normalize())) {
        throw new UserException(I18n.tr("serverfiles.ungueltiger_pfad"));
      }
      return p;
    }

    @Override
    public boolean exists(String rel) {
      return Files.exists(resolve(rel), LinkOption.NOFOLLOW_LINKS);
    }

    @Override
    public List<FileInfo> list(String rel) throws IOException {
      Path dir = resolve(rel);
      if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
        return List.of();
      }
      List<FileInfo> out = new ArrayList<>();
      try (Stream<Path> s = Files.list(dir)) {
        for (Path p : s.toList()) {
          if (Files.isSymbolicLink(p)) {
            continue;
          }
          boolean d = Files.isDirectory(p);
          out.add(new FileInfo(p.getFileName().toString(), d, d ? 0 : Files.size(p),
              d ? 0 : Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toMillis()));
        }
      }
      out.sort(Comparator.comparing((FileInfo f) -> !f.dir()).thenComparing(FileInfo::name));
      return out;
    }

    @Override
    public byte[] read(String rel, int max) throws IOException {
      Path p = resolve(rel);
      if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
        return null;
      }
      try (InputStream in = Files.newInputStream(p)) {
        return in.readNBytes(max);
      }
    }

    @Override
    public void write(String rel, InputStream in, long size) throws IOException {
      Path p = resolve(rel);
      Files.createDirectories(p.getParent());
      Path tmp = p.resolveSibling("." + p.getFileName() + ".upload");
      Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
      Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public void push(Path localDir, String rel) throws IOException {
      Path target = resolve(rel);
      if (localDir.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize())) {
        return; // lokal wurde schon direkt im Zielordner gearbeitet
      }
      FileUtils.copyTree(localDir, target, r -> true);
    }

    @Override
    public void pull(String rel, Path localDir, Predicate<String> filter) throws IOException {
      Path src = resolve(rel);
      if (Files.isDirectory(src)) {
        FileUtils.copyTree(src, localDir, filter);
      }
    }

    @Override
    public void delete(String rel) throws IOException {
      ServerManager.deleteRecursively(resolve(rel));
    }

    @Override
    public void move(String from, String to) throws IOException {
      Path t = resolve(to);
      Files.createDirectories(t.getParent());
      Files.move(resolve(from), t);
    }

    @Override
    public void copyServer(String from, String to) throws IOException {
      FileUtils.copyTree(resolve(from), resolve(to), r -> CLONE_EXCLUDES.stream()
          .noneMatch(x -> r.equals(x) || r.startsWith(x + "/")));
    }

    @Override
    public int diskPercent() throws IOException {
      java.nio.file.FileStore fsx = Files.getFileStore(root);
      long total = fsx.getTotalSpace();
      return total <= 0 ? -1 : (int) Math.round(100.0 * (total - fsx.getUsableSpace()) / total);
    }
  }

  // ================================================================ entfernt (Docker-API)

  final class Remote implements ServerFiles {
    static final String HELPER = "mcnet-files";
    public static final String JOB_IMAGE = "alpine:3";

    private final DockerClient docker;
    private final String hostDir;
    private volatile boolean helperReady;

    public Remote(DockerClient docker, String hostDir) {
      this.docker = docker;
      this.hostDir = hostDir;
    }

    /** Gestoppter Container, über den die Archiv-API den Server-Ordner erreicht. */
    private void helper() {
      if (helperReady) {
        return;
      }
      synchronized (this) {
        if (docker.inspect(HELPER) == null) {
          docker.create(HELPER, java.util.Map.of(
              "Image", JOB_IMAGE,
              "Cmd", List.of("true"),
              "Labels", java.util.Map.of("mcnet.helper", "true"),
              "HostConfig", java.util.Map.of("Binds", List.of(hostDir + ":/servers"))), JOB_IMAGE);
        }
        helperReady = true;
      }
    }

    private String job(String script, String... args) throws IOException {
      List<String> cmd = new ArrayList<>(List.of("sh", "-c", script, "sh"));
      cmd.addAll(List.of(args));
      DockerClient.JobResult r = docker.runJob(JOB_IMAGE, cmd, List.of(hostDir + ":/servers"), 600);
      if (r.exitCode() != 0) {
        throw new IOException(I18n.tr("serverfiles.befehl_auf_dem_knoten_fehlgeschlagen", "exitCode", r.exitCode(), "strip", r.output().strip()));
      }
      return r.output();
    }

    @Override
    public boolean exists(String rel) {
      helper();
      return docker.archiveExists(HELPER, "/servers/" + check(rel));
    }

    @Override
    public List<FileInfo> list(String rel) throws IOException {
      String out = job("cd \"/servers/$1\" 2>/dev/null || exit 0; for f in * .[!.]* ..?*; do "
          + "[ -e \"$f\" ] || continue; [ -L \"$f\" ] && continue; "
          + "if [ -d \"$f\" ]; then echo \"d|0|0|$f\"; else echo \"f|$(stat -c '%s|%Y' \"$f\")|$f\"; fi; done",
          check(rel));
      List<FileInfo> l = new ArrayList<>();
      for (String line : out.split("\n")) {
        String[] p = line.split("\\|", 4);
        if (p.length == 4) {
          long size = 0;
          long mtime = 0;
          try {
            size = Long.parseLong(p[1].trim());
            mtime = Long.parseLong(p[2].trim()) * 1000L;
          } catch (NumberFormatException ignored) {
            // egal
          }
          l.add(new FileInfo(p[3], p[0].equals("d"), size, mtime));
        }
      }
      l.sort(Comparator.comparing((FileInfo f) -> !f.dir()).thenComparing(FileInfo::name));
      return l;
    }

    @Override
    public byte[] read(String rel, int max) throws IOException {
      helper();
      try (InputStream in = docker.archiveGet(HELPER, "/servers/" + check(rel))) {
        if (in == null) {
          return null;
        }
        byte[][] out = new byte[1][];
        Tar.read(in, (e, data) -> {
          if (out[0] == null && e.file()) {
            out[0] = data.readNBytes(max);
          }
        });
        return out[0];
      }
    }

    @Override
    public void write(String rel, InputStream in, long size) throws IOException {
      helper();
      String r = check(rel);
      docker.archivePut(HELPER, "/servers", tw -> {
        String[] parts = r.split("/");
        StringBuilder dir = new StringBuilder();
        for (int i = 0; i < parts.length - 1; i++) {
          dir.append(i == 0 ? "" : "/").append(parts[i]);
          tw.dir(dir.toString());
        }
        tw.file(r, size, in);
      });
    }

    @Override
    public void push(Path localDir, String rel) throws IOException {
      helper();
      String r = check(rel);
      docker.archivePut(HELPER, "/servers", tw -> {
        String[] parts = r.split("/");
        StringBuilder dir = new StringBuilder();
        for (String part : parts) {
          dir.append(dir.length() == 0 ? "" : "/").append(part);
          tw.dir(dir.toString());
        }
        tw.tree(localDir, r);
      });
    }

    @Override
    public void pull(String rel, Path localDir, Predicate<String> filter) throws IOException {
      helper();
      String r = check(rel);
      try (InputStream in = docker.archiveGet(HELPER, "/servers/" + r)) {
        if (in == null) {
          return;
        }
        String base = r.contains("/") ? r.substring(r.lastIndexOf('/') + 1) : r;
        Files.createDirectories(localDir);
        Tar.extract(in, localDir, base + "/", filter);
      }
    }

    @Override
    public void delete(String rel) throws IOException {
      job("rm -rf \"/servers/$1\"", check(rel));
    }

    @Override
    public void move(String from, String to) throws IOException {
      job("mkdir -p \"$(dirname \"/servers/$2\")\" && mv \"/servers/$1\" \"/servers/$2\"",
          check(from), check(to));
    }

    @Override
    public void copyServer(String from, String to) throws IOException {
      StringBuilder rm = new StringBuilder();
      for (String x : CLONE_EXCLUDES) {
        rm.append(" \"/servers/$2/").append(x).append('"');
      }
      job("mkdir -p \"/servers/$2\" && cp -a \"/servers/$1/.\" \"/servers/$2/\" && rm -rf" + rm,
          check(from), check(to));
    }

    @Override
    public int diskPercent() throws IOException {
      String out = job("df -P /servers | tail -n 1");
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9]+)%").matcher(out);
      return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    /** Ordner anlegen und dem Minecraft-Benutzer (1000) geben. */
    void prepare(String rel) throws IOException {
      job("mkdir -p \"/servers/$1\" && chown -R 1000:1000 \"/servers/$1\"", check(rel));
    }

    void chown(String rel) throws IOException {
      job("chown -R 1000:1000 \"/servers/$1\"", check(rel));
    }
  }
}
