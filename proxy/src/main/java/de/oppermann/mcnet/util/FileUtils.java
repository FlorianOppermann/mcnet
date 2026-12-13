package de.oppermann.mcnet.util;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Kleine Datei-Helfer (rekursiv kopieren mit Filter, Größe). */
public final class FileUtils {

  private FileUtils() {
  }

  /**
   * Kopiert src rekursiv nach dst. include bekommt den Pfad relativ zu src
   * (mit "/" getrennt) und entscheidet, ob Datei/Ordner kopiert wird.
   */
  public static void copyTree(Path src, Path dst, Predicate<String> include) throws IOException {
    Files.walkFileTree(src, new SimpleFileVisitor<>() {
      @Override
      public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
        String rel = rel(src, dir);
        if (!rel.isEmpty() && !include.test(rel)) {
          return FileVisitResult.SKIP_SUBTREE;
        }
        Files.createDirectories(dst.resolve(src.relativize(dir).toString()));
        return FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        String rel = rel(src, file);
        if (include.test(rel) && !Files.isSymbolicLink(file)) {
          Files.copy(file, dst.resolve(src.relativize(file).toString()),
              StandardCopyOption.REPLACE_EXISTING);
        }
        return FileVisitResult.CONTINUE;
      }
    });
  }

  static String rel(Path base, Path p) {
    return base.relativize(p).toString().replace('\\', '/');
  }

  static long size(Path dir) throws IOException {
    if (!Files.exists(dir)) {
      return 0;
    }
    try (Stream<Path> s = Files.walk(dir)) {
      return s.filter(Files::isRegularFile).mapToLong(p -> {
        try {
          return Files.size(p);
        } catch (IOException e) {
          return 0;
        }
      }).sum();
    }
  }

  /** Ist das ein Welt-Ordner (world, world_nether, world_the_end, …)? */
  public static boolean isWorldDir(String topLevel) {
    return topLevel.equals("world") || topLevel.startsWith("world_") || topLevel.equals("DIM-1")
        || topLevel.equals("DIM1");
  }
}
