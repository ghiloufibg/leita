package dev.leita.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.analysis.Token;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.LeitaMappingException;
import dev.leita.core.Mapping;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DocumentParserTest {

  private static Mapping mapping() {
    return Mapping.EMPTY
        .with(FieldMapping.text("title", "english"))
        .with(FieldMapping.of("count", FieldType.LONG))
        .with(FieldMapping.of("tag", FieldType.KEYWORD));
  }

  @Test
  void text_values_are_analyzed_and_multi_values_are_separated_by_a_position_gap() {
    final DocumentParser.Result result =
        DocumentParser.parse("1", Map.of("title", List.of("red apples", "green pears")), mapping());
    final List<Token> tokens = result.document().fields().get("title").tokens();
    assertThat(tokens).extracting(Token::term).containsExactly("red", "appl", "green", "pear");
    assertThat(tokens.get(2).position() - tokens.get(1).position())
        .isGreaterThan(DocumentParser.POSITION_GAP);
  }

  @Test
  void keywords_are_deduplicated_and_numbers_are_sorted() {
    final DocumentParser.Result result =
        DocumentParser.parse(
            "1", Map.of("tag", List.of("b", "a", "b"), "count", List.of(9, 2, 5)), mapping());
    assertThat(result.document().fields().get("tag").terms()).containsExactlyInAnyOrder("a", "b");
    assertThat(result.document().fields().get("count").numbers()).containsExactly(2, 5, 9);
  }

  @Test
  void unseen_fields_are_mapped_dynamically_and_reported_in_the_new_mapping() {
    final DocumentParser.Result result =
        DocumentParser.parse(
            "1", Map.of("note", "hello", "price", 2.5, "nested", Map.of("flag", true)), mapping());
    assertThat(result.mapping().get("note").type()).isEqualTo(FieldType.TEXT);
    assertThat(result.mapping().get("note.keyword").type()).isEqualTo(FieldType.KEYWORD);
    assertThat(result.mapping().get("price").type()).isEqualTo(FieldType.DOUBLE);
    assertThat(result.mapping().get("nested.flag").type()).isEqualTo(FieldType.BOOLEAN);
    assertThat(result.document().fields())
        .containsKeys("note", "note.keyword", "price", "nested.flag");
  }

  @Test
  void a_dynamic_keyword_subfield_ignores_very_long_values() {
    final String longValue = "x".repeat(300);
    final DocumentParser.Result result =
        DocumentParser.parse("1", Map.of("note", longValue), mapping());
    assertThat(result.document().fields()).containsKey("note").doesNotContainKey("note.keyword");
  }

  @Test
  void empty_values_are_not_indexed() {
    final DocumentParser.Result result =
        DocumentParser.parse("1", Map.of("title", "the of and", "tag", List.of()), mapping());
    assertThat(result.document().fields()).isEmpty();
  }

  @Test
  void a_value_of_the_wrong_type_is_a_mapping_error_naming_the_field() {
    assertThatThrownBy(() -> DocumentParser.parse("1", Map.of("count", "many"), mapping()))
        .isInstanceOf(LeitaMappingException.class)
        .hasMessageContaining("[count]")
        .hasMessageContaining("long");
    assertThatThrownBy(() -> DocumentParser.parse("1", Map.of("count", 1.5), mapping()))
        .isInstanceOf(LeitaMappingException.class);
  }

  @Test
  void a_field_first_seen_as_a_number_cannot_later_hold_text() {
    final DocumentParser.Result first =
        DocumentParser.parse("1", Map.of("value", 5), Mapping.EMPTY);
    assertThatThrownBy(() -> DocumentParser.parse("2", Map.of("value", "five"), first.mapping()))
        .isInstanceOf(LeitaMappingException.class);
  }

  @Test
  void live_docs_track_deletions_and_round_trip_through_words() {
    final MutableLiveDocs live = new MutableLiveDocs(70);
    assertThat(live.delete(3)).isTrue();
    assertThat(live.delete(3)).isFalse();
    assertThat(live.delete(69)).isTrue();
    assertThat(live.liveCount()).isEqualTo(68);
    final LiveDocs snapshot = live.snapshot();
    live.delete(10);
    assertThat(snapshot.isLive(10)).isTrue();
    assertThat(snapshot.liveCount()).isEqualTo(68);
    assertThat(snapshot.hasDeletes()).isTrue();
    final MutableLiveDocs restored = MutableLiveDocs.fromWords(live.words(), 70);
    assertThat(restored.liveCount()).isEqualTo(67);
    assertThat(restored.isLive(3)).isFalse();
    assertThat(restored.isLive(4)).isTrue();
    assertThat(new MutableLiveDocs(10).snapshot().hasDeletes()).isFalse();
  }
}
