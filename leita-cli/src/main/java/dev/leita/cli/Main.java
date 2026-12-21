package dev.leita.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(
    name = "leita",
    mixinStandardHelpOptions = true,
    version = "leita 0.1.0",
    description = "A full-text search engine written from scratch for the JVM.",
    subcommands = {ServeCommand.class, InspectCommand.class})
public final class Main implements Runnable {

  @Override
  public void run() {
    new CommandLine(this).usage(System.out);
  }

  public static void main(final String[] args) {
    System.exit(new CommandLine(new Main()).execute(args));
  }
}
