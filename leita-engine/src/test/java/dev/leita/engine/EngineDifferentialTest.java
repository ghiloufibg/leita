package dev.leita.engine;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.core.IndexSettings;
import dev.leita.index.SourceMerger;
import dev.leita.search.reference.BruteForceSearcher;
import dev.leita.search.reference.DifferentialHarness;
import dev.leita.search.reference.RandomCorpus;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Drives the real write path and checks the search results against the oracle at every stage. */
class EngineDifferentialTest {

  @TempDir Path dir;

  private static IndexSettings settings() {
    return IndexSettings.defaults().withRefreshIntervalMillis(0).withMergeFactor(3);
  }

  private static void check(
      final LeitaIndex index,
      final Map<String, Map<String, Object>> model,
      final long seed,
      final String stage) {
    final List<BruteForceSearcher.Doc> live = new ArrayList<>();
    model.forEach((id, source) -> live.add(new BruteForceSearcher.Doc(id, source)));
    final DifferentialHarness.Summary summary =
        DifferentialHarness.run(index.mapping(), live, index::search, seed, 200);
    System.out.println(stage + ": " + live.size() + " docs, " + summary);
    assertThat(index.stats().documents()).as("%s: document count", stage).isEqualTo(model.size());
  }

  @Test
  void search_matches_the_oracle_through_writes_updates_deletes_merges_and_restart() {
    final Random random = new Random(77);
    final List<BruteForceSearcher.Doc> corpus = RandomCorpus.docs(random, 400);
    final Map<String, Map<String, Object>> model = new LinkedHashMap<>();
    try (LeitaEngine engine = LeitaEngine.open(dir, settings())) {
      LeitaIndex index = engine.createIndex("docs", RandomCorpus.baseMapping());

      for (int from = 0; from < corpus.size(); from += 40) {
        final List<BulkAction> batch = new ArrayList<>();
        for (final BruteForceSearcher.Doc doc : corpus.subList(from, from + 40)) {
          batch.add(BulkAction.index(doc.id(), doc.source()));
          model.put(doc.id(), doc.source());
        }
        index.bulk(batch).forEach(result -> assertThat(result.failed()).isFalse());
        index.refresh();
      }
      check(index, model, 101, "after bulk loading");

      final List<String> ids = new ArrayList<>(model.keySet());
      for (int i = 0; i < 100; i++) {
        final String id = ids.get(random.nextInt(ids.size()));
        final BruteForceSearcher.Doc replacement = RandomCorpus.docs(random, 1).get(0);
        index.index(id, replacement.source());
        model.put(id, replacement.source());
      }
      for (int i = 0; i < 40; i++) {
        final String id = ids.get(random.nextInt(ids.size()));
        if (model.containsKey(id)) {
          final Map<String, Object> partial = Map.of("count", 900 + i, "category", "tools");
          index.update(id, partial);
          model.put(id, SourceMerger.merge(model.get(id), partial));
        }
      }
      for (int i = 0; i < 80; i++) {
        final String id = ids.get(random.nextInt(ids.size()));
        index.delete(id);
        model.remove(id);
      }
      index.refresh();
      check(index, model, 102, "after updates, partial updates and deletes");

      index.forceMerge(1);
      assertThat(index.stats().segments()).isEqualTo(1);
      check(index, model, 103, "after force merge");

      index.flush();
    }

    try (LeitaEngine engine = LeitaEngine.open(dir, settings())) {
      final LeitaIndex index = engine.index("docs");
      check(index, model, 104, "after restart");

      final List<String> ids = new ArrayList<>(model.keySet());
      for (int i = 0; i < 30; i++) {
        final String id = "late-" + i;
        final BruteForceSearcher.Doc doc = RandomCorpus.docs(random, 1).get(0);
        index.index(id, doc.source());
        model.put(id, doc.source());
        index.delete(ids.get(i));
        model.remove(ids.get(i));
      }
      index.refresh();
      check(index, model, 105, "after restart and further writes");
    }
  }
}
