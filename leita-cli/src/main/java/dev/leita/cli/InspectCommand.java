package dev.leita.cli;

import dev.leita.codec.LiveDocsFormat;
import dev.leita.core.FieldMapping;
import dev.leita.core.LeitaCorruptionException;
import dev.leita.index.CommitFormat;
import dev.leita.index.CommitPoint;
import dev.leita.index.DiskSegment;
import dev.leita.index.SegmentInfo;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(
    name = "inspect",
    mixinStandardHelpOptions = true,
    description = "Print the segments and fields of an index directory and verify its files.")
public final class InspectCommand implements Callable<Integer> {

  @Spec CommandSpec spec;

  @Parameters(index = "0", description = "the directory of one index, e.g. data/books")
  Path indexDirectory;

  @Override
  public Integer call() throws IOException {
    final PrintWriter out = spec.commandLine().getOut();
    final PrintWriter err = spec.commandLine().getErr();
    final var commit = CommitFormat.readLatest(indexDirectory);
    if (commit.isEmpty()) {
      err.println("no commit found in " + indexDirectory);
      return 1;
    }
    final CommitPoint point = commit.get();
    out.printf(
        "commit generation %d, translog resumes at generation %d, %d segment(s)%n",
        point.generation(), point.translogGeneration(), point.segments().size());
    out.println("mapping:");
    for (final FieldMapping field : point.mapping().fields().values()) {
      out.printf(
          "  %-30s %-8s%s%n",
          field.name(),
          field.type().externalName(),
          field.analyzer() == null ? "" : " analyzer=" + field.analyzer());
    }
    try {
      for (final CommitPoint.SegmentCommit committed : point.segments()) {
        printSegment(out, committed);
      }
    } catch (final LeitaCorruptionException e) {
      err.println("CORRUPTED: " + e.getMessage());
      return 2;
    }
    out.println("all segment files passed their checksums");
    return 0;
  }

  private void printSegment(final PrintWriter out, final CommitPoint.SegmentCommit committed)
      throws IOException {
    final DiskSegment segment = DiskSegment.open(indexDirectory, committed.name(), true);
    try {
      final SegmentInfo info = segment.info();
      int live = info.maxDoc();
      if (committed.deletionGeneration() > 0) {
        final LiveDocsFormat.Bits bits =
            LiveDocsFormat.read(
                indexDirectory.resolve(
                    committed.name() + "." + committed.deletionGeneration() + ".liv"));
        live = 0;
        for (final long word : bits.words()) {
          live += Long.bitCount(word);
        }
        live -= bits.words().length * 64 - bits.maxDoc();
      }
      out.printf(
          "segment %s: %d docs, %d live, %d deleted, %d bytes%n",
          info.name(), info.maxDoc(), live, info.maxDoc() - live, sizeOf(info.name()));
      for (final SegmentInfo.FieldInfo field : info.fields()) {
        final String terms =
            field.dictionary() == null ? "" : ", " + field.dictionary().termCount() + " terms";
        out.printf(
            "  %-30s %-8s %d docs%s%n",
            field.mapping().name(), field.mapping().type().externalName(), field.docCount(), terms);
      }
    } finally {
      segment.decRef();
    }
  }

  private long sizeOf(final String segment) throws IOException {
    long total = 0;
    try (Stream<Path> files = Files.list(indexDirectory)) {
      for (final Path file : (Iterable<Path>) files::iterator) {
        if (file.getFileName().toString().startsWith(segment + ".")
            && !file.getFileName().toString().endsWith(".liv")) {
          total += Files.size(file);
        }
      }
    }
    return total;
  }
}
