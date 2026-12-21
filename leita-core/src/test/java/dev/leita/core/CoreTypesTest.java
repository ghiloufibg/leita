package dev.leita.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class CoreTypesTest {

  @Test
  void numbers_are_coerced_but_lossy_conversions_are_refused() {
    assertThat(FieldValues.toLong(5)).isEqualTo(5L);
    assertThat(FieldValues.toLong(5.0)).isEqualTo(5L);
    assertThat(FieldValues.toLong("42")).isEqualTo(42L);
    assertThat(FieldValues.toDouble("2.5")).isEqualTo(2.5);
    assertThat(FieldValues.toDouble(3)).isEqualTo(3.0);
    assertThatThrownBy(() -> FieldValues.toLong(2.5)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FieldValues.toLong("many"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FieldValues.toLong(BigInteger.TWO.pow(70)))
        .isInstanceOf(ArithmeticException.class);
    assertThatThrownBy(() -> FieldValues.toDouble("NaN"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FieldValues.toDouble(List.of(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void booleans_and_keywords_are_coerced_from_scalars_only() {
    assertThat(FieldValues.toBoolean("true")).isTrue();
    assertThat(FieldValues.toBoolean(false)).isFalse();
    assertThatThrownBy(() -> FieldValues.toBoolean("yes"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(FieldValues.toKeyword(7)).isEqualTo("7");
    assertThat(FieldValues.toKeyword(7.0)).isEqualTo("7");
    assertThat(FieldValues.toKeyword(7.25)).isEqualTo("7.25");
    assertThat(FieldValues.toKeyword(true)).isEqualTo("true");
    assertThatThrownBy(() -> FieldValues.toKeyword(Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void dates_accept_epoch_millis_and_the_iso_formats() {
    final long expected = 1_577_836_800_000L;
    assertThat(FieldValues.toDateMillis(expected)).isEqualTo(expected);
    assertThat(FieldValues.toDateMillis("1577836800000")).isEqualTo(expected);
    assertThat(FieldValues.toDateMillis("2020-01-01")).isEqualTo(expected);
    assertThat(FieldValues.toDateMillis("2020-01-01T00:00:00")).isEqualTo(expected);
    assertThat(FieldValues.toDateMillis("2020-01-01T00:00:00Z")).isEqualTo(expected);
    assertThat(FieldValues.toDateMillis("2020-01-01T01:00:00+01:00")).isEqualTo(expected);
    assertThatThrownBy(() -> FieldValues.toDateMillis("last tuesday"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(FieldValues.looksLikeDate("2020-01-01")).isTrue();
    assertThat(FieldValues.looksLikeDate("2020-13-45")).isFalse();
    assertThat(FieldValues.looksLikeDate("hello world")).isFalse();
  }

  @Test
  void the_encoded_form_of_doubles_sorts_like_the_doubles() {
    final double[] values = {
      Double.NEGATIVE_INFINITY, -1e300, -2.5, -0.0, 0.0, 1e-300, 0.1, 2.5, 1e300
    };
    for (int i = 1; i < values.length; i++) {
      assertThat(FieldValues.doubleToSortable(values[i - 1]))
          .isLessThanOrEqualTo(FieldValues.doubleToSortable(values[i]));
    }
    for (final double value : values) {
      assertThat(FieldValues.sortableToDouble(FieldValues.doubleToSortable(value)))
          .isEqualTo(value);
    }
    assertThat(
            FieldValues.decodeNumeric(
                FieldType.BOOLEAN, FieldValues.encodeNumeric(FieldType.BOOLEAN, true)))
        .isEqualTo(true);
  }

  @Test
  void term_order_is_code_point_order_even_for_supplementary_characters() {
    final List<String> terms = new ArrayList<>(List.of("a", "～", "😀", "", "b", "", "ab", "é"));
    final Random random = new Random(1);
    for (int i = 0; i < 5; i++) {
      Collections.shuffle(terms, random);
      terms.sort(TermOrder.COMPARATOR);
      assertThat(terms).containsExactly("", "a", "ab", "b", "é", "", "～", "😀");
    }
    for (final String a : terms) {
      for (final String b : terms) {
        final int bytes =
            Integer.signum(
                java.util.Arrays.compareUnsigned(
                    a.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    b.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(Integer.signum(TermOrder.compare(a, b))).as("%s vs %s", a, b).isEqualTo(bytes);
      }
    }
  }

  @Test
  void nested_objects_and_arrays_are_flattened_to_dotted_fields_and_nulls_dropped() {
    final Map<String, Object> source =
        Map.of(
            "a",
            Map.of("b", List.of(1, 2, Map.of("c", "x")), "n", Collections.singletonList(null)),
            "z",
            "end");
    final Map<String, List<Object>> flat = SourceFlattener.flatten(source);
    assertThat(flat.get("a.b")).containsExactly(1, 2);
    assertThat(flat.get("a.b.c")).containsExactly("x");
    assertThat(flat.get("z")).containsExactly("end");
    assertThat(flat).doesNotContainKey("a.n");
  }

  @Test
  void dynamic_mapping_infers_types_and_adds_a_keyword_subfield_for_strings() {
    assertThat(DynamicMapping.create("n", 3))
        .extracting(FieldMapping::type)
        .containsExactly(FieldType.LONG);
    assertThat(DynamicMapping.create("d", 2.5))
        .extracting(FieldMapping::type)
        .containsExactly(FieldType.DOUBLE);
    assertThat(DynamicMapping.create("b", true))
        .extracting(FieldMapping::type)
        .containsExactly(FieldType.BOOLEAN);
    assertThat(DynamicMapping.create("when", "2021-05-06"))
        .extracting(FieldMapping::type)
        .containsExactly(FieldType.DATE);
    final List<FieldMapping> text = DynamicMapping.create("title", "hello");
    assertThat(text).extracting(FieldMapping::name).containsExactly("title", "title.keyword");
    assertThat(text.get(1).ignoreAbove()).isEqualTo(FieldMapping.DYNAMIC_IGNORE_ABOVE);
    assertThatThrownBy(() -> DynamicMapping.create("x", new Object()))
        .isInstanceOf(LeitaMappingException.class);
  }

  @Test
  void adding_a_field_with_a_different_type_is_a_mapping_conflict() {
    final Mapping mapping = Mapping.EMPTY.with(FieldMapping.of("n", FieldType.LONG));
    assertThat(mapping.with(FieldMapping.of("n", FieldType.LONG))).isSameAs(mapping);
    assertThatThrownBy(() -> mapping.with(FieldMapping.of("n", FieldType.KEYWORD)))
        .isInstanceOf(LeitaMappingException.class)
        .hasMessageContaining("mapping conflict")
        .hasMessageContaining("[n]");
    assertThatThrownBy(() -> FieldType.parse("blob")).isInstanceOf(LeitaMappingException.class);
    assertThatThrownBy(() -> FieldMapping.of(" ", FieldType.TEXT))
        .isInstanceOf(LeitaMappingException.class);
  }
}
