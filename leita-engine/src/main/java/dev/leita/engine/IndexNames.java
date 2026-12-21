package dev.leita.engine;

import dev.leita.core.LeitaIndexException;
import java.util.regex.Pattern;

final class IndexNames {

  private static final Pattern VALID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,254}");

  private IndexNames() {}

  static void validate(final String name) {
    if (name == null || !VALID.matcher(name).matches()) {
      throw new LeitaIndexException(
          "invalid index name ["
              + name
              + "]: use lowercase letters, digits, '-', '_' and '.', starting with a letter or digit");
    }
  }
}
