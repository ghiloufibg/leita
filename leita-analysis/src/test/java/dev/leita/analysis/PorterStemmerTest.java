package dev.leita.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class PorterStemmerTest {

  @Test
  void stems_the_official_porter_vocabulary_exactly() throws IOException {
    final List<String> words = lines("/porter/voc.txt");
    final List<String> expected = lines("/porter/output.txt");
    assertThat(words).hasSameSizeAs(expected);
    for (int i = 0; i < words.size(); i++) {
      assertThat(PorterStemmer.stem(words.get(i)))
          .as("stem of %s", words.get(i))
          .isEqualTo(expected.get(i));
    }
  }

  @Test
  void leaves_short_and_non_lowercase_ascii_words_untouched() {
    assertThat(PorterStemmer.stem("is")).isEqualTo("is");
    assertThat(PorterStemmer.stem("Running")).isEqualTo("Running");
    assertThat(PorterStemmer.stem("route66")).isEqualTo("route66");
    assertThat(PorterStemmer.stem("")).isEmpty();
  }

  private static List<String> lines(final String resource) throws IOException {
    try (InputStream in = PorterStemmerTest.class.getResourceAsStream(resource)) {
      return new String(in.readAllBytes(), StandardCharsets.US_ASCII).lines().toList();
    }
  }
}
