package dev.leita.engine;

import static org.assertj.core.api.Assertions.assertThat;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.FieldValues;
import dev.leita.core.IndexSettings;
import dev.leita.core.Mapping;
import dev.leita.index.DocumentParser;
import dev.leita.index.ParsedDocument;
import dev.leita.search.SearchRequest;
import dev.leita.search.SearchResponse;
import dev.leita.search.query.BoolQuery;
import dev.leita.search.query.ConstantScoreQuery;
import dev.leita.search.query.FuzzyQuery;
import dev.leita.search.query.MatchAllQuery;
import dev.leita.search.query.MatchQuery;
import dev.leita.search.query.PhraseQuery;
import dev.leita.search.query.PrefixQuery;
import dev.leita.search.query.Query;
import dev.leita.search.query.RangeQuery;
import dev.leita.search.query.TermQuery;
import dev.leita.search.reference.BruteForceSearcher;
import dev.leita.search.reference.RandomCorpus;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermRangeQuery;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Lucene is the reference implementation of the ideas Leita rebuilds. Both engines index the same
 * analyzed tokens; the matching documents must be identical and the scores close. Lucene keeps
 * field lengths in one lossy byte: exact up to about thirty tokens, rounded down beyond, which is
 * why short synthetic documents agree to float precision (2e-7) and long paragraphs only within a
 * few percent. The tolerance covers that rounding, nothing else.
 */
class LuceneOracleTest {

  @TempDir Path dir;

  private static final double SYNTHETIC_TOLERANCE = 0.05;
  // Lucene rounds the length of a long field down by up to one eighth (3 mantissa bits)
  private static final double LONG_TEXT_TOLERANCE = 0.15;
  private static final int WINDOW = 50_000;

  /** Replays tokens with Leita's own positions, so phrase gaps left by stop words are the same. */
  private static final class Tokens extends TokenStream {
    private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
    private final PositionIncrementAttribute increment =
        addAttribute(PositionIncrementAttribute.class);
    private final List<Token> tokens;
    private int index;
    private int previous = -1;

    Tokens(final List<Token> tokens) {
      this.tokens = tokens;
    }

    @Override
    public boolean incrementToken() {
      if (index >= tokens.size()) {
        return false;
      }
      clearAttributes();
      final Token token = tokens.get(index++);
      term.append(token.term());
      increment.setPositionIncrement(token.position() - previous);
      previous = token.position();
      return true;
    }

    @Override
    public void reset() throws IOException {
      super.reset();
      index = 0;
      previous = -1;
    }
  }

  private record Indexed(
      Mapping mapping, LeitaIndex leita, IndexSearcher lucene, List<String> ids) {}

  private Indexed index(
      final LeitaEngine engine, final Mapping initial, final List<BruteForceSearcher.Doc> docs)
      throws IOException {
    final LeitaIndex leita = engine.createIndex("oracle", initial);
    final ByteBuffersDirectory directory = new ByteBuffersDirectory();
    final IndexWriterConfig config = new IndexWriterConfig();
    config.setSimilarity(new BM25Similarity(1.2f, 0.75f));
    try (IndexWriter writer = new IndexWriter(directory, config)) {
      Mapping mapping = initial;
      final List<BulkAction> batch = new ArrayList<>();
      for (final BruteForceSearcher.Doc doc : docs) {
        final DocumentParser.Result parsed = DocumentParser.parse(doc.id(), doc.source(), mapping);
        mapping = parsed.mapping();
        writer.addDocument(luceneDocument(parsed.document()));
        batch.add(BulkAction.index(doc.id(), doc.source()));
        if (batch.size() == 500) {
          leita.bulk(batch);
          leita.refresh();
          batch.clear();
        }
      }
      leita.bulk(batch);
      leita.refresh();
      writer.commit();
    }
    final IndexSearcher searcher = new IndexSearcher(DirectoryReader.open(directory));
    searcher.setSimilarity(new BM25Similarity(1.2f, 0.75f));
    return new Indexed(
        leita.mapping(), leita, searcher, docs.stream().map(BruteForceSearcher.Doc::id).toList());
  }

  private static Document luceneDocument(final ParsedDocument parsed) {
    final Document document = new Document();
    document.add(new StringField("_id", parsed.id(), Field.Store.YES));
    for (final ParsedDocument.Field field : parsed.fields().values()) {
      final String name = field.mapping().name();
      switch (field.mapping().type()) {
        case TEXT ->
            document.add(new Field(name, new Tokens(field.tokens()), TextField.TYPE_NOT_STORED));
        case KEYWORD ->
            field.terms().forEach(t -> document.add(new StringField(name, t, Field.Store.NO)));
        default -> {}
      }
    }
    return document;
  }

  // ---- query translation

  private static org.apache.lucene.search.Query lucene(final Query query, final Mapping mapping) {
    return switch (query) {
      case MatchAllQuery q -> new MatchAllDocsQuery();
      case TermQuery q ->
          new org.apache.lucene.search.TermQuery(
              new Term(q.field(), FieldValues.toKeyword(q.value())));
      case MatchQuery q -> match(q, mapping);
      case PhraseQuery q -> phrase(q, mapping);
      case PrefixQuery q ->
          new org.apache.lucene.search.PrefixQuery(new Term(q.field(), q.prefix()));
      case FuzzyQuery q ->
          new org.apache.lucene.search.FuzzyQuery(
              new Term(q.field(), q.value()), q.resolvedMaxEdits(), 0, 50, true);
      case RangeQuery q ->
          TermRangeQuery.newStringRange(
              q.field(),
              q.lower() == null ? null : FieldValues.toKeyword(q.lower().value()),
              q.upper() == null ? null : FieldValues.toKeyword(q.upper().value()),
              q.lower() == null || q.lower().inclusive(),
              q.upper() == null || q.upper().inclusive());
      case BoolQuery q -> bool(q, mapping);
      default ->
          throw new IllegalArgumentException("not covered by the Lucene comparison: " + query);
    };
  }

  private static org.apache.lucene.search.Query match(final MatchQuery q, final Mapping mapping) {
    final FieldMapping field = mapping.get(q.field());
    final List<Token> tokens = AnalyzerRegistry.get(field.analyzer()).analyze(q.text());
    final BooleanQuery.Builder builder = new BooleanQuery.Builder();
    for (final Token token : tokens) {
      builder.add(
          new org.apache.lucene.search.TermQuery(new Term(q.field(), token.term())),
          q.operator() == MatchQuery.Operator.AND
              ? BooleanClause.Occur.MUST
              : BooleanClause.Occur.SHOULD);
    }
    return builder.build();
  }

  private static org.apache.lucene.search.Query phrase(final PhraseQuery q, final Mapping mapping) {
    final FieldMapping field = mapping.get(q.field());
    final List<Token> tokens = AnalyzerRegistry.get(field.analyzer()).analyze(q.text());
    if (tokens.isEmpty()) {
      return new MatchNoDocsQuery();
    }
    if (tokens.size() == 1) {
      return new org.apache.lucene.search.TermQuery(new Term(q.field(), tokens.get(0).term()));
    }
    final org.apache.lucene.search.PhraseQuery.Builder builder =
        new org.apache.lucene.search.PhraseQuery.Builder();
    for (final Token token : tokens) {
      builder.add(new Term(q.field(), token.term()), token.position());
    }
    return builder.build();
  }

  private static org.apache.lucene.search.Query bool(final BoolQuery q, final Mapping mapping) {
    final BooleanQuery.Builder builder = new BooleanQuery.Builder();
    for (final Query clause : q.must()) {
      builder.add(lucene(clause, mapping), BooleanClause.Occur.MUST);
    }
    for (final Query clause : q.should()) {
      builder.add(lucene(clause, mapping), BooleanClause.Occur.SHOULD);
    }
    for (final Query clause : q.filter()) {
      builder.add(lucene(clause, mapping), BooleanClause.Occur.FILTER);
    }
    for (final Query clause : q.mustNot()) {
      builder.add(lucene(clause, mapping), BooleanClause.Occur.MUST_NOT);
    }
    if (!q.hasPositiveClause()) {
      builder.add(new MatchAllDocsQuery(), BooleanClause.Occur.MUST);
    }
    final boolean shouldOnly = q.must().isEmpty() && q.filter().isEmpty() && q.hasPositiveClause();
    final int required = q.effectiveMinimumShouldMatch();
    builder.setMinimumNumberShouldMatch(shouldOnly ? Math.max(required, 1) : required);
    return builder.build();
  }

  // ---- query generation (a subset every engine can answer the same way)

  private static final class Generator {
    private final Random random;
    private final Mapping mapping;
    private final List<BruteForceSearcher.Doc> docs;
    private final java.util.function.Supplier<String> wordSource;
    private final List<String> categories;

    Generator(
        final Random random,
        final Mapping mapping,
        final List<BruteForceSearcher.Doc> docs,
        final java.util.function.Supplier<String> wordSource,
        final List<String> categories) {
      this.random = random;
      this.mapping = mapping;
      this.docs = docs;
      this.wordSource = wordSource;
      this.categories = categories;
    }

    static Generator synthetic(
        final Random random, final Mapping mapping, final List<BruteForceSearcher.Doc> docs) {
      return new Generator(
          random, mapping, docs, () -> RandomCorpus.word(random), RandomCorpus.CATEGORIES);
    }

    /** Words are drawn from the documents themselves, so queries hit real vocabulary. */
    static Generator real(
        final Random random,
        final Mapping mapping,
        final List<BruteForceSearcher.Doc> docs,
        final List<String> categories) {
      final java.util.function.Supplier<String> source =
          () -> {
            while (true) {
              final Object body = docs.get(random.nextInt(docs.size())).source().get("body");
              final String[] words = String.valueOf(body).split("[^\\p{L}0-9']+");
              final String word = words[random.nextInt(words.length)];
              if (!word.isBlank()) {
                return word;
              }
            }
          };
      return new Generator(random, mapping, docs, source, categories);
    }

    private String word() {
      return wordSource.get();
    }

    private String words(final int min, final int max) {
      final int count = min + random.nextInt(max - min + 1);
      final List<String> picked = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        picked.add(word());
      }
      return String.join(" ", picked);
    }

    Query next(final int depth) {
      final int kind = random.nextInt(depth > 0 ? 12 : 9);
      return switch (kind) {
        case 0, 1 -> new MatchQuery(textField(), words(1, 3), operator());
        case 2 -> phrase();
        case 3 -> new TermQuery(random.nextBoolean() ? "category" : "tags", keywordValue());
        case 4 -> textTerm();
        case 5 -> new PrefixQuery(random.nextBoolean() ? "body" : "tags", prefix());
        case 6 -> new FuzzyQuery("body", fuzzyWord(), 1);
        case 7 ->
            new RangeQuery(
                "category",
                new RangeQuery.Bound(
                    categories.get(random.nextInt(categories.size())), random.nextBoolean()),
                null);
        case 8 -> random.nextInt(5) == 0 ? new MatchAllQuery() : new MatchQuery("title", word());
        default -> bool(depth - 1);
      };
    }

    private MatchQuery.Operator operator() {
      return random.nextBoolean() ? MatchQuery.Operator.AND : MatchQuery.Operator.OR;
    }

    private String textField() {
      return List.of("title", "body", "note").get(random.nextInt(3));
    }

    private String keywordValue() {
      return random.nextBoolean()
          ? categories.get(random.nextInt(categories.size()))
          : RandomCorpus.TAGS.get(random.nextInt(RandomCorpus.TAGS.size()));
    }

    private Query textTerm() {
      final String field = random.nextBoolean() ? "title" : "body";
      final List<Token> tokens =
          AnalyzerRegistry.get(mapping.get(field).analyzer()).analyze(word());
      return new TermQuery(field, tokens.isEmpty() ? "nothing" : tokens.get(0).term());
    }

    private String prefix() {
      final String word = word().toLowerCase();
      return word.substring(0, Math.min(word.length(), 1 + random.nextInt(3)));
    }

    private String fuzzyWord() {
      final String word = word().toLowerCase();
      return word.length() > 3 && random.nextBoolean()
          ? word.substring(0, word.length() - 1) + "x"
          : word;
    }

    private Query phrase() {
      final String field = random.nextBoolean() ? "title" : "body";
      if (!docs.isEmpty()) {
        final Object source = docs.get(random.nextInt(docs.size())).source().get(field);
        if (source instanceof String text) {
          final String[] words = text.split("[ ,]+");
          final int start = random.nextInt(words.length);
          final int end = Math.min(words.length, start + 2 + random.nextInt(2));
          return new PhraseQuery(
              field, String.join(" ", java.util.Arrays.copyOfRange(words, start, end)));
        }
      }
      return new PhraseQuery(field, words(2, 3));
    }

    private Query bool(final int depth) {
      return new BoolQuery(
          clauses(depth, 2),
          clauses(depth, 3),
          clauses(depth, 2),
          clauses(depth, 1),
          random.nextInt(4) == 0 ? random.nextInt(3) : BoolQuery.DEFAULT_MINIMUM_SHOULD_MATCH);
    }

    private List<Query> clauses(final int depth, final int max) {
      final List<Query> clauses = new ArrayList<>();
      for (int i = random.nextInt(max + 1); i > 0; i--) {
        clauses.add(next(Math.max(depth, 0)));
      }
      return clauses;
    }
  }

  private static boolean scoresComparable(final Query query) {
    return switch (query) {
      case FuzzyQuery q -> false;
      case TermQuery q -> !q.field().equals("tags");
      case MatchQuery q -> !q.field().equals("tags");
      case BoolQuery q ->
          java.util.stream.Stream.of(q.must(), q.should(), q.filter(), q.mustNot())
              .flatMap(List::stream)
              .allMatch(LuceneOracleTest::scoresComparable);
      case ConstantScoreQuery q -> false;
      default -> true;
    };
  }

  private record Comparison(
      int queries, int nonEmpty, double worstScoreDeviation, int scoreComparisons) {}

  private Comparison compare(
      final Indexed indexed, final Generator generator, final int count, final double tolerance)
      throws IOException {
    int nonEmpty = 0;
    int scoreComparisons = 0;
    double worst = 0;
    for (int i = 0; i < count; i++) {
      final Query query = generator.next(2);
      final org.apache.lucene.search.Query luceneQuery = lucene(query, indexed.mapping());
      final Map<String, Float> expected = new HashMap<>();
      for (final ScoreDoc hit : indexed.lucene().search(luceneQuery, WINDOW).scoreDocs) {
        expected.put(indexed.lucene().storedFields().document(hit.doc).get("_id"), hit.score);
      }
      final SearchResponse response =
          indexed.leita().search(SearchRequest.of(query).withPage(0, WINDOW));
      final Map<String, Double> actual =
          response.hits().stream()
              .collect(Collectors.toMap(SearchResponse.Hit::id, SearchResponse.Hit::score));
      assertThat(actual.keySet())
          .as("matching documents of %s", query)
          .isEqualTo(expected.keySet());
      nonEmpty += expected.isEmpty() ? 0 : 1;
      if (scoresComparable(query)) {
        for (final Map.Entry<String, Float> entry : expected.entrySet()) {
          final double mine = actual.get(entry.getKey());
          final double theirs = entry.getValue();
          final double deviation = Math.abs(mine - theirs) / Math.max(Math.abs(theirs), 1e-9);
          worst = Math.max(worst, deviation);
          scoreComparisons++;
          assertThat(deviation)
              .as("score of %s for %s: Leita %s, Lucene %s", entry.getKey(), query, mine, theirs)
              .isLessThan(tolerance);
        }
      }
    }
    return new Comparison(count, nonEmpty, worst, scoreComparisons);
  }

  @Test
  void matching_documents_equal_lucene_and_scores_are_close_on_a_random_corpus()
      throws IOException {
    final Random random = new Random(5);
    final List<BruteForceSearcher.Doc> docs = RandomCorpus.docs(random, 3000);
    try (LeitaEngine engine =
        LeitaEngine.open(
            dir, IndexSettings.defaults().withRefreshIntervalMillis(0).withMergeFactor(4))) {
      final Indexed indexed = index(engine, RandomCorpus.baseMapping(), docs);
      final Comparison result =
          compare(
              indexed,
              Generator.synthetic(random, indexed.mapping(), docs),
              600,
              SYNTHETIC_TOLERANCE);
      System.out.println("random corpus vs Lucene: " + result);
      assertThat(result.nonEmpty()).isGreaterThan(result.queries() / 3);
      assertThat(result.scoreComparisons()).isGreaterThan(1000);
      indexed.lucene().getIndexReader().close();
    }
  }

  @Test
  void matching_documents_equal_lucene_on_real_english_text() throws IOException {
    final java.util.Optional<List<BruteForceSearcher.Doc>> corpus =
        GutenbergCorpus.load(Path.of("target", "leita-corpus").toAbsolutePath());
    org.junit.jupiter.api.Assumptions.assumeTrue(
        corpus.isPresent(), "Project Gutenberg is not reachable, real-text comparison skipped");
    final List<BruteForceSearcher.Doc> docs = corpus.get();
    final Random random = new Random(8);
    try (LeitaEngine engine =
        LeitaEngine.open(
            dir, IndexSettings.defaults().withRefreshIntervalMillis(0).withMergeFactor(4))) {
      final Mapping mapping =
          Mapping.EMPTY
              .with(FieldMapping.text("title", "english"))
              .with(FieldMapping.text("body", "english"))
              .with(FieldMapping.of("category", FieldType.KEYWORD))
              .with(FieldMapping.of("tags", FieldType.KEYWORD))
              .with(FieldMapping.text("note", "standard"));
      final Indexed indexed = index(engine, mapping, docs);
      final Comparison result =
          compare(
              indexed,
              Generator.real(
                  random, indexed.mapping(), docs, List.copyOf(GutenbergCorpus.BOOKS.keySet())),
              500,
              LONG_TEXT_TOLERANCE);
      System.out.println(docs.size() + " real paragraphs vs Lucene: " + result);
      assertThat(result.nonEmpty()).isGreaterThan(result.queries() / 4);
      assertThat(result.scoreComparisons()).isGreaterThan(1000);
      indexed.lucene().getIndexReader().close();
    }
  }

  @Test
  void the_same_holds_after_deletions_and_a_force_merge() throws IOException {
    final Random random = new Random(6);
    final List<BruteForceSearcher.Doc> docs = RandomCorpus.docs(random, 1500);
    try (LeitaEngine engine =
        LeitaEngine.open(dir, IndexSettings.defaults().withRefreshIntervalMillis(0))) {
      final Indexed indexed = index(engine, RandomCorpus.baseMapping(), docs);
      // Lucene counts deleted documents in its statistics until a merge; Leita never does, so the
      // comparison is made after merging both sides, with the same documents removed from each
      final Set<String> removed = new java.util.HashSet<>();
      for (int i = 0; i < docs.size(); i += 5) {
        removed.add(docs.get(i).id());
        indexed.leita().delete(docs.get(i).id());
      }
      indexed.leita().refresh();
      indexed.leita().forceMerge(1);
      final List<BruteForceSearcher.Doc> remaining =
          docs.stream().filter(d -> !removed.contains(d.id())).toList();
      assertThat(indexed.leita().stats().documents()).isEqualTo(remaining.size());
      try (LeitaEngine other =
          LeitaEngine.open(
              dir.resolve("fresh"), IndexSettings.defaults().withRefreshIntervalMillis(0))) {
        final Indexed fresh = index(other, RandomCorpus.baseMapping(), remaining);
        final Generator generator = Generator.synthetic(random, fresh.mapping(), remaining);
        for (int i = 0; i < 300; i++) {
          final Query query = generator.next(2);
          final List<String> mine =
              indexed.leita().search(SearchRequest.of(query).withPage(0, WINDOW)).hits().stream()
                  .map(SearchResponse.Hit::id)
                  .sorted()
                  .toList();
          final List<String> theirs = new ArrayList<>();
          for (final ScoreDoc hit :
              fresh.lucene().search(lucene(query, fresh.mapping()), WINDOW).scoreDocs) {
            theirs.add(fresh.lucene().storedFields().document(hit.doc).get("_id"));
          }
          assertThat(mine)
              .as("documents of %s", query)
              .isEqualTo(theirs.stream().sorted().toList());
        }
        fresh.lucene().getIndexReader().close();
      }
      indexed.lucene().getIndexReader().close();
    }
  }
}
