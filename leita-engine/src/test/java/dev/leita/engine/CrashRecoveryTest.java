package dev.leita.engine;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.core.LeitaNotFoundException;
import dev.leita.search.SearchResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Kills a writing process at random moments (mid-bulk, mid-flush, mid-merge) and reopens the
 * directory. Every write the process acknowledged must be there; nothing may be corrupted.
 */
class CrashRecoveryTest {

  @TempDir Path dir;

  private static final int ROUNDS = 8;

  /** What the child logged, replayed into the state every acknowledged write must have produced. */
  private static final class Model {
    final Map<String, Long> values = new HashMap<>();
    final Set<String> uncertain = new HashSet<>();
    final Map<String, Set<Long>> uncertainValues = new HashMap<>();
    long nextSequence;
    int acknowledgedBatches;

    void replay(final Path log) throws IOException {
      uncertain.clear();
      uncertainValues.clear();
      // The kill can cut the last line in half. Only newline-terminated lines count: a torn ACK
      // must not be applied (the engine applied the whole batch, the line lists a prefix of it),
      // and a torn BEGIN means the batch never started.
      final String[] lines = Files.readString(log).split("\n", -1);
      String pending = null;
      for (int i = 0; i < lines.length - 1; i++) {
        final String line = lines[i];
        if (line.startsWith("BEGIN ")) {
          if (pending != null) {
            // the previous worker died inside this batch: its effects may stay forever, until a
            // later acknowledged write on the same id settles the value
            markUncertain(pending);
          }
          pending = line;
        } else if (line.startsWith("ACK ") && pending != null) {
          apply(line);
          acknowledgedBatches++;
          pending = null;
        }
      }
      if (pending != null) {
        markUncertain(pending);
        nextSequence = Long.parseLong(pending.split(" ")[1]);
      }
    }

    private void apply(final String ack) {
      final String[] parts = ack.split(" ");
      nextSequence = Long.parseLong(parts[1]) + 1;
      for (int i = 2; i < parts.length; i++) {
        final String[] item = parts[i].split(":");
        final String id = item[0];
        final String outcome = item[3];
        uncertain.remove(id);
        uncertainValues.remove(id);
        switch (item[1]) {
          case "index" -> values.put(id, Long.parseLong(item[2]));
          case "update" -> {
            if (!outcome.equals("FAILED")) {
              values.put(id, Long.parseLong(item[2]));
            }
          }
          default -> values.remove(id);
        }
      }
    }

    private void markUncertain(final String begin) {
      final String[] parts = begin.split(" ");
      for (int i = 2; i < parts.length; i++) {
        final String[] item = parts[i].split(":");
        uncertain.add(item[0]);
        // a delete that was in flight may or may not have happened: absent is a legal outcome
        final Long possible = item[1].equals("delete") ? null : Long.parseLong(item[2]);
        uncertainValues.computeIfAbsent(item[0], k -> new HashSet<>()).add(possible);
      }
    }
  }

  private static Path copyOf(final Path source, final Path target) throws IOException {
    try (Stream<Path> files = Files.walk(source)) {
      for (final Path file : (Iterable<Path>) files::iterator) {
        final Path copy = target.resolve(source.relativize(file).toString());
        if (file.getFileName().toString().equals("write.lock")) {
          continue;
        }
        if (Files.isDirectory(file)) {
          Files.createDirectories(copy);
        } else {
          Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
    return target;
  }

  private Process startWorker(final Path data, final Path log, final long seed, final long sequence)
      throws IOException {
    final String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    final String classpath =
        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    return new ProcessBuilder(
            java,
            "-Xmx512m",
            "-cp",
            classpath,
            "dev.leita.engine.CrashWorker",
            data.toString(),
            log.toString(),
            Long.toString(seed),
            Long.toString(sequence))
        .redirectErrorStream(true)
        .redirectOutput(dir.resolve("worker-" + seed + ".out").toFile())
        .start();
  }

  private static void verify(final Path directory, final Model model, final String round) {
    try (LeitaEngine engine = LeitaEngine.open(directory)) {
      if (!engine.exists("crash")) {
        assertThat(model.values)
            .as("%s: nothing was acknowledged, so nothing is owed", round)
            .isEmpty();
        return;
      }
      final LeitaIndex index = engine.index("crash");
      int present = 0;
      for (int n = 0; n < CrashWorker.ID_SPACE; n++) {
        final String id = "k" + n;
        Long actual = null;
        try {
          actual = ((Number) index.get(id).get("v")).longValue();
          present++;
        } catch (final LeitaNotFoundException absent) {
          // stays null
        }
        final Long expected = model.values.get(id);
        if (model.uncertain.contains(id)) {
          final Set<Long> allowed = new HashSet<>(model.uncertainValues.getOrDefault(id, Set.of()));
          allowed.add(expected);
          assertThat(allowed)
              .as("%s: in-flight id %s may hold its old or a new value", round, id)
              .contains(actual);
        } else {
          assertThat(actual).as("%s: acknowledged state of %s", round, id).isEqualTo(expected);
        }
      }

      index.refresh();
      final SearchResponse all =
          index.search(Map.of("size", 0, "query", Map.of("match_all", Map.of())));
      assertThat(all.totalHits()).as("%s: searchable documents", round).isEqualTo(present);

      final Random random = new Random(round.hashCode());
      final List<String> ids = new ArrayList<>(model.values.keySet());
      for (int i = 0; i < Math.min(15, ids.size()); i++) {
        final String id = ids.get(random.nextInt(ids.size()));
        if (model.uncertain.contains(id)) {
          continue;
        }
        final SearchResponse byValue =
            index.search(Map.of("query", Map.of("term", Map.of("v", model.values.get(id)))));
        assertThat(byValue.hits()).as("%s: search by value of %s", round, id).hasSize(1);
        assertThat(byValue.hits().get(0).id()).isEqualTo(id);
      }
      index.forceMerge(1);
      assertThat(index.search(Map.of("size", 0)).totalHits()).isEqualTo(present);
    }
  }

  @Test
  void every_acknowledged_write_survives_repeated_process_kills() throws Exception {
    final Path data = dir.resolve("data");
    final Path log = dir.resolve("ack.log");
    Files.createDirectories(data);
    Files.createFile(log);
    final Random timing = new Random(2024);
    final Model model = new Model();
    long acknowledged = 0;
    for (int round = 1; round <= ROUNDS; round++) {
      final Process worker = startWorker(data, log, round, model.nextSequence);
      TimeUnit.MILLISECONDS.sleep(900 + timing.nextInt(1600));
      assertThat(worker.isAlive()).as("round %d: the worker must still be running", round).isTrue();
      worker.destroyForcibly();
      worker.waitFor();

      model.replay(log);
      assertThat(model.acknowledgedBatches)
          .as("round %d made progress", round)
          .isGreaterThan((int) acknowledged);
      acknowledged = model.acknowledgedBatches;

      // check a copy so the original keeps its crash state for the next worker to recover
      final Path copy = copyOf(data, dir.resolve("verify-" + round));
      verify(copy, model, "round " + round);
    }
    System.out.println(
        "acknowledged batches across " + ROUNDS + " kills: " + model.acknowledgedBatches);
    verify(data, model, "final");
  }
}
