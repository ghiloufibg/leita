package dev.leita.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.LeitaMappingException;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalyzerTest {

  private static List<String> terms(final Analyzer analyzer, final String text) {
    return analyzer.analyze(text).stream().map(Token::term).toList();
  }

  @Test
  void tokenizer_splits_on_word_boundaries_and_drops_punctuation() {
    final List<Token> tokens = new WordTokenizer().tokenize("Hello, world! It's 3.14 -- ok");
    assertThat(tokens.stream().map(Token::term))
        .containsExactly("Hello", "world", "It's", "3.14", "ok");
    assertThat(tokens.get(1).startOffset()).isEqualTo(7);
    assertThat(tokens.get(1).endOffset()).isEqualTo(12);
    assertThat(tokens.stream().map(Token::position)).containsExactly(0, 1, 2, 3, 4);
  }

  @Test
  void tokenizer_handles_empty_blank_and_punctuation_only_input() {
    assertThat(new WordTokenizer().tokenize("")).isEmpty();
    assertThat(new WordTokenizer().tokenize("   ")).isEmpty();
    assertThat(new WordTokenizer().tokenize("... !!! ???")).isEmpty();
  }

  @Test
  void tokenizer_handles_unicode_and_very_long_tokens() {
    assertThat(terms(AnalyzerRegistry.standard(), "Été naïve Straße"))
        .containsExactly("ete", "naive", "strasse");
    assertThat(new WordTokenizer().tokenize("a".repeat(100_000))).hasSize(1);
    assertThat(terms(AnalyzerRegistry.standard(), "日本語")).isNotEmpty();
  }

  @Test
  void keyword_analyzer_keeps_the_whole_value_as_one_term() {
    final Analyzer keyword = AnalyzerRegistry.get(AnalyzerRegistry.KEYWORD);
    assertThat(terms(keyword, "Hello World")).containsExactly("Hello World");
    assertThat(terms(keyword, "")).isEmpty();
  }

  @Test
  void english_analyzer_lowercases_folds_removes_stop_words_and_stems() {
    final Analyzer english = AnalyzerRegistry.get(AnalyzerRegistry.ENGLISH);
    assertThat(terms(english, "The Running of the Bulls")).containsExactly("run", "bull");
  }

  @Test
  void stop_words_leave_position_gaps_so_phrases_keep_their_distance() {
    final Analyzer english = AnalyzerRegistry.get(AnalyzerRegistry.ENGLISH);
    final List<Token> tokens = english.analyze("cat of the house");
    assertThat(tokens.stream().map(Token::position)).containsExactly(0, 3);
  }

  @Test
  void ascii_folding_handles_special_letters() {
    assertThat(AsciiFoldingFilter.fold("æøłđþ")).isEqualTo("aeoldth");
    assertThat(AsciiFoldingFilter.fold("plain")).isEqualTo("plain");
    assertThat(AsciiFoldingFilter.fold("café")).isEqualTo("cafe");
  }

  @Test
  void unknown_analyzer_name_is_a_mapping_error() {
    assertThatThrownBy(() -> AnalyzerRegistry.get("klingon"))
        .isInstanceOf(LeitaMappingException.class)
        .hasMessageContaining("klingon");
  }
}
