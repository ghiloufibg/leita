package dev.leita.cli;

import dev.leita.core.IndexSettings;
import dev.leita.engine.LeitaEngine;
import dev.leita.rest.RestServer;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(
    name = "serve",
    mixinStandardHelpOptions = true,
    description = "Start the REST server on a data directory.")
public final class ServeCommand implements Callable<Integer> {

  @Option(
      names = "--data-dir",
      defaultValue = "data",
      description = "directory holding the indexes")
  Path dataDirectory;

  @Option(names = "--host", defaultValue = "127.0.0.1", description = "address to listen on")
  String host;

  @Option(
      names = "--port",
      defaultValue = "9200",
      description = "port to listen on, 0 picks a free one")
  int port;

  @Option(
      names = "--refresh-interval-ms",
      defaultValue = "1000",
      description = "how often new writes become searchable, 0 disables the automatic refresh")
  long refreshIntervalMillis;

  /** A running server and the engine behind it; closing it stops both. */
  public static final class Running implements AutoCloseable {
    private final LeitaEngine engine;
    private final RestServer server;

    Running(final LeitaEngine engine, final RestServer server) {
      this.engine = engine;
      this.server = server;
    }

    public int port() {
      return server.port();
    }

    @Override
    public void close() {
      server.close();
      engine.close();
    }
  }

  public Running start() {
    final IndexSettings settings =
        IndexSettings.defaults().withRefreshIntervalMillis(refreshIntervalMillis);
    final LeitaEngine engine = LeitaEngine.open(dataDirectory, settings);
    try {
      return new Running(engine, new RestServer(engine, settings).start(host, port));
    } catch (final RuntimeException e) {
      engine.close();
      throw e;
    }
  }

  @Override
  public Integer call() throws InterruptedException {
    final Running running = start();
    final CountDownLatch stopped = new CountDownLatch(1);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  running.close();
                  stopped.countDown();
                },
                "leita-shutdown"));
    System.out.println(
        "Leita is serving "
            + dataDirectory.toAbsolutePath()
            + " on "
            + host
            + ":"
            + running.port());
    stopped.await();
    return 0;
  }
}
