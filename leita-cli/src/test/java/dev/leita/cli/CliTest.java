package dev.leita.cli;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.IndexSettings;
import dev.leita.core.Mapping;
import dev.leita.engine.LeitaEngine;
import dev.leita.engine.LeitaIndex;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class CliTest {

  @TempDir Path dir;

  private record Outcome(int exitCode, String out, String err) {}

  private static Outcome run(final String... args) {
    final StringWriter out = new StringWriter();
    final StringWriter err = new StringWriter();
    final CommandLine command = new CommandLine(new Main());
    command.setOut(new PrintWriter(out));
    command.setErr(new PrintWriter(err));
    final int code = command.execute(args);
    return new Outcome(code, out.toString(), err.toString());
  }

  private void createIndex() {
    try (LeitaEngine engine =
        LeitaEngine.open(dir, IndexSettings.defaults().withRefreshIntervalMillis(0))) {
      final LeitaIndex index =
          engine.createIndex("books", Mapping.EMPTY.with(FieldMapping.of("year", FieldType.LONG)));
      for (int i = 0; i < 20; i++) {
        index.index("b" + i, Map.of("title", "book number " + i, "year", 1900 + i));
      }
      index.flush();
      index.delete("b3");
      index.flush();
    }
  }

  @Test
  void inspect_describes_commit_mapping_segments_and_deletions() {
    createIndex();
    final Outcome outcome = run("inspect", dir.resolve("books").toString());
    assertThat(outcome.exitCode()).isZero();
    assertThat(outcome.out())
        .contains("1 segment(s)")
        .contains("year")
        .contains("long")
        .contains("20 docs, 19 live, 1 deleted")
        .contains("title.keyword")
        .contains("passed their checksums");
  }

  @Test
  void inspect_reports_a_corrupted_segment_with_exit_code_two() throws IOException {
    createIndex();
    try (RandomAccessFile file =
        new RandomAccessFile(dir.resolve("books").resolve("s0.doc").toFile(), "rw")) {
      file.seek(file.length() / 2);
      final int value = file.read();
      file.seek(file.length() / 2);
      file.write(value ^ 0x55);
    }
    final Outcome outcome = run("inspect", dir.resolve("books").toString());
    assertThat(outcome.exitCode()).isEqualTo(2);
    assertThat(outcome.err()).contains("CORRUPTED").contains("s0.doc");
  }

  @Test
  void inspect_fails_cleanly_on_a_directory_without_an_index() {
    final Outcome outcome = run("inspect", dir.toString());
    assertThat(outcome.exitCode()).isEqualTo(1);
    assertThat(outcome.err()).contains("no commit found");
  }

  @Test
  void serve_starts_the_rest_server_on_the_data_directory() throws Exception {
    createIndex();
    final ServeCommand serve = new ServeCommand();
    serve.dataDirectory = dir;
    serve.host = "127.0.0.1";
    serve.port = 0;
    serve.refreshIntervalMillis = 0;
    try (ServeCommand.Running running = serve.start()) {
      final HttpResponse<String> response =
          HttpClient.newHttpClient()
              .send(
                  HttpRequest.newBuilder(
                          URI.create("http://127.0.0.1:" + running.port() + "/books/_doc/b5"))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).contains("book number 5");
    }
  }

  @Test
  void the_command_line_has_help_and_rejects_unknown_options() {
    assertThat(run("--help").out()).contains("serve").contains("inspect");
    assertThat(run("serve", "--help").out()).contains("--data-dir").contains("--port");
    assertThat(run("serve", "--nope").exitCode()).isNotZero();
    assertThat(run("--version").out()).contains("leita 0.1.0");
  }
}
