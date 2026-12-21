package dev.leita.bench;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.core.FieldValues;
import dev.leita.search.query.BoolQuery;
import dev.leita.search.query.FuzzyQuery;
import dev.leita.search.query.MatchQuery;
import dev.leita.search.query.PhraseQuery;
import dev.leita.search.query.PrefixQuery;
import dev.leita.search.query.Query;
import dev.leita.search.query.TermQuery;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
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
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

/**
 * The reference engine for the benchmarks: Lucene indexing the very same tokens Leita produces, so
 * the comparison is about the index structures and query execution, not about tokenization.
 */
final class LuceneSupport {

  private LuceneSupport() {}

  /** Replays tokens with Leita's own positions. */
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

  static IndexWriterConfig config() {
    final IndexWriterConfig config = new IndexWriterConfig();
    config.setSimilarity(new BM25Similarity(1.2f, 0.75f));
    return config;
  }

  static Document document(final BenchDoc doc) {
    final Document document = new Document();
    document.add(new StringField("_id", doc.id(), Field.Store.YES));
    document.add(
        new Field(
            "title",
            new Tokens(AnalyzerRegistry.get("english").analyze(doc.title())),
            TextField.TYPE_NOT_STORED));
    document.add(
        new Field(
            "body",
            new Tokens(AnalyzerRegistry.get("english").analyze(doc.body())),
            TextField.TYPE_NOT_STORED));
    document.add(new StringField("category", doc.category(), Field.Store.NO));
    return document;
  }

  static void build(final Path directory, final List<BenchDoc> docs) throws IOException {
    try (Directory dir = FSDirectory.open(directory);
        IndexWriter writer = new IndexWriter(dir, config())) {
      for (final BenchDoc doc : docs) {
        writer.addDocument(document(doc));
      }
      writer.forceMerge(1);
    }
  }

  static IndexSearcher open(final Path directory) throws IOException {
    final IndexSearcher searcher =
        new IndexSearcher(DirectoryReader.open(FSDirectory.open(directory)));
    searcher.setSimilarity(new BM25Similarity(1.2f, 0.75f));
    return searcher;
  }

  static org.apache.lucene.search.Query translate(final Query query) {
    return switch (query) {
      case TermQuery q ->
          new org.apache.lucene.search.TermQuery(
              new Term(q.field(), FieldValues.toKeyword(q.value())));
      case MatchQuery q -> {
        final BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (final Token token : AnalyzerRegistry.get("english").analyze(q.text())) {
          builder.add(
              new org.apache.lucene.search.TermQuery(new Term(q.field(), token.term())),
              q.operator() == MatchQuery.Operator.AND
                  ? BooleanClause.Occur.MUST
                  : BooleanClause.Occur.SHOULD);
        }
        yield builder.build();
      }
      case PhraseQuery q -> {
        final org.apache.lucene.search.PhraseQuery.Builder builder =
            new org.apache.lucene.search.PhraseQuery.Builder();
        for (final Token token : AnalyzerRegistry.get("english").analyze(q.text())) {
          builder.add(new Term(q.field(), token.term()), token.position());
        }
        yield builder.build();
      }
      case PrefixQuery q ->
          new org.apache.lucene.search.PrefixQuery(new Term(q.field(), q.prefix()));
      case FuzzyQuery q ->
          new org.apache.lucene.search.FuzzyQuery(
              new Term(q.field(), q.value()), q.resolvedMaxEdits(), 0, 50, true);
      case BoolQuery q -> {
        final BooleanQuery.Builder builder = new BooleanQuery.Builder();
        q.must().forEach(c -> builder.add(translate(c), BooleanClause.Occur.MUST));
        q.should().forEach(c -> builder.add(translate(c), BooleanClause.Occur.SHOULD));
        q.filter().forEach(c -> builder.add(translate(c), BooleanClause.Occur.FILTER));
        q.mustNot().forEach(c -> builder.add(translate(c), BooleanClause.Occur.MUST_NOT));
        yield builder.build();
      }
      default -> throw new IllegalArgumentException("not used by the workload: " + query);
    };
  }
}
