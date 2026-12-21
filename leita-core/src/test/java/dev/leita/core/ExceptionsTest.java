package dev.leita.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ExceptionsTest {

  @Test
  void all_leita_exceptions_are_unchecked_and_keep_their_cause() {
    final var cause = new IllegalStateException("boom");
    final RuntimeException[] errors = {
      new LeitaMappingException("m", cause),
      new LeitaQueryException("q", cause),
      new LeitaIndexException("i", cause),
      new LeitaCorruptionException("c", cause),
      new LeitaNotFoundException("n", cause)
    };
    for (final RuntimeException error : errors) {
      assertThat(error).hasCause(cause);
    }
  }

  @Test
  void message_only_constructor_keeps_message() {
    assertThat(new LeitaQueryException("bad query")).hasMessage("bad query").hasNoCause();
  }
}
