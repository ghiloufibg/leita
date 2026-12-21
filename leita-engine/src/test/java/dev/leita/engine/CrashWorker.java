package dev.leita.engine;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.IndexSettings;
import dev.leita.core.Mapping;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Child process of the crash test: writes until it is killed, logging before and after each batch
 * which ids it was changing and what the engine answered. Lines are written straight to the
 * operating system, so everything logged survives the kill.
 *
 * <p>Log lines: {@code BEGIN seq id:op:v ...} before a batch, {@code ACK seq id:op:v:outcome ...}
 * after it returned.
 */
public final class CrashWorker {

  public static final int ID_SPACE = 400;

  private CrashWorker() {}

  public static void main(final String[] args) throws IOException {
    final Path data = Path.of(args[0]);
    final Path log = Path.of(args[1]);
    final long seed = Long.parseLong(args[2]);
    long sequence = Long.parseLong(args[3]);
    final Random random = new Random(seed);

    final IndexSettings settings =
        IndexSettings.defaults().withRefreshIntervalMillis(60).withMergeFactor(3);
    final LeitaEngine engine = LeitaEngine.open(data, settings);
    final LeitaIndex index =
        engine.exists("crash")
            ? engine.index("crash")
            : engine.createIndex(
                "crash", Mapping.EMPTY.with(FieldMapping.of("v", FieldType.LONG)), settings);

    try (OutputStream out =
        Files.newOutputStream(log, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
      long value = seed * 1_000_000L;
      for (int batch = 0; ; batch++) {
        final List<BulkAction> actions = new ArrayList<>();
        final StringBuilder begin = new StringBuilder("BEGIN " + sequence);
        for (int i = 0, size = 1 + random.nextInt(25); i < size; i++) {
          final String id = "k" + random.nextInt(ID_SPACE);
          final int kind = random.nextInt(20);
          value++;
          if (kind < 14) {
            actions.add(BulkAction.index(id, source(value, random)));
            begin.append(' ').append(id).append(":index:").append(value);
          } else if (kind < 17) {
            actions.add(BulkAction.delete(id));
            begin.append(' ').append(id).append(":delete:0");
          } else {
            actions.add(BulkAction.update(id, Map.of("v", value)));
            begin.append(' ').append(id).append(":update:").append(value);
          }
        }
        write(out, begin.toString());
        final List<BulkResult> results = index.bulk(actions);
        final StringBuilder ack = new StringBuilder("ACK " + sequence);
        for (int i = 0; i < actions.size(); i++) {
          ack.append(' ')
              .append(results.get(i).id())
              .append(':')
              .append(actions.get(i).type().name().toLowerCase())
              .append(':')
              .append(
                  actions.get(i).type() == BulkAction.Type.DELETE
                      ? 0
                      : actions.get(i).source().get("v"))
              .append(':')
              .append(results.get(i).outcome());
        }
        write(out, ack.toString());
        sequence++;
        if (batch % 7 == 6) {
          index.flush();
        }
        if (batch % 31 == 30) {
          index.forceMerge(2);
        }
      }
    }
  }

  private static Map<String, Object> source(final long value, final Random random) {
    final Map<String, Object> source = new LinkedHashMap<>();
    source.put("v", value);
    source.put("text", "token" + random.nextInt(50) + " filler words for a document " + value);
    source.put("pad", "x".repeat(random.nextInt(2000)));
    return source;
  }

  private static void write(final OutputStream out, final String line) throws IOException {
    out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
  }
}
