package dev.leita.analysis;

import dev.leita.core.LeitaMappingException;
import java.util.List;
import java.util.Map;

public final class AnalyzerRegistry {

  public static final String STANDARD = "standard";
  public static final String ENGLISH = "english";
  public static final String KEYWORD = "keyword";

  private static final Map<String, Analyzer> ANALYZERS =
      Map.of(
          STANDARD,
          new Analyzer(
              STANDARD,
              new WordTokenizer(),
              List.of(new LowercaseFilter(), new AsciiFoldingFilter())),
          ENGLISH,
          new Analyzer(
              ENGLISH,
              new WordTokenizer(),
              List.of(
                  new LowercaseFilter(),
                  new AsciiFoldingFilter(),
                  new StopFilter(StopFilter.ENGLISH),
                  new PorterStemFilter())),
          KEYWORD,
          new Analyzer(KEYWORD, new KeywordTokenizer(), List.of()));

  private AnalyzerRegistry() {}

  public static Analyzer get(final String name) {
    final Analyzer analyzer = ANALYZERS.get(name);
    if (analyzer == null) {
      throw new LeitaMappingException(
          "unknown analyzer [" + name + "], expected one of " + ANALYZERS.keySet());
    }
    return analyzer;
  }

  public static Analyzer standard() {
    return ANALYZERS.get(STANDARD);
  }
}
