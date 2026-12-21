package dev.leita.analysis;

import java.util.Arrays;

public final class PorterStemmer {

  private char[] b;
  private int j;
  private int k;

  private PorterStemmer(final char[] word) {
    this.b = word;
    this.k = word.length - 1;
  }

  public static String stem(final String word) {
    if (word.length() < 3 || !isLowercaseAscii(word)) {
      return word;
    }
    final PorterStemmer stemmer = new PorterStemmer(word.toCharArray());
    stemmer.step1ab();
    stemmer.step1c();
    stemmer.step2();
    stemmer.step3();
    stemmer.step4();
    stemmer.step5();
    return new String(stemmer.b, 0, stemmer.k + 1);
  }

  private static boolean isLowercaseAscii(final String word) {
    for (int i = 0; i < word.length(); i++) {
      final char c = word.charAt(i);
      if (c < 'a' || c > 'z') {
        return false;
      }
    }
    return true;
  }

  private boolean isConsonant(final int i) {
    return switch (b[i]) {
      case 'a', 'e', 'i', 'o', 'u' -> false;
      case 'y' -> i == 0 || !isConsonant(i - 1);
      default -> true;
    };
  }

  // Counts the vowel-consonant sequences m in the form [C](VC){m}[V] over b[0..j].
  private int measure() {
    int n = 0;
    int i = 0;
    while (true) {
      if (i > j) {
        return n;
      }
      if (!isConsonant(i)) {
        break;
      }
      i++;
    }
    i++;
    while (true) {
      while (true) {
        if (i > j) {
          return n;
        }
        if (isConsonant(i)) {
          break;
        }
        i++;
      }
      i++;
      n++;
      while (true) {
        if (i > j) {
          return n;
        }
        if (!isConsonant(i)) {
          break;
        }
        i++;
      }
      i++;
    }
  }

  private boolean vowelInStem() {
    for (int i = 0; i <= j; i++) {
      if (!isConsonant(i)) {
        return true;
      }
    }
    return false;
  }

  private boolean doubleConsonant(final int i) {
    return i >= 1 && b[i] == b[i - 1] && isConsonant(i);
  }

  // consonant-vowel-consonant where the last consonant is not w, x or y
  private boolean cvc(final int i) {
    if (i < 2 || !isConsonant(i) || isConsonant(i - 1) || !isConsonant(i - 2)) {
      return false;
    }
    final char ch = b[i];
    return ch != 'w' && ch != 'x' && ch != 'y';
  }

  private boolean ends(final String s) {
    final int length = s.length();
    final int offset = k - length + 1;
    if (offset < 0) {
      return false;
    }
    for (int i = 0; i < length; i++) {
      if (b[offset + i] != s.charAt(i)) {
        return false;
      }
    }
    j = k - length;
    return true;
  }

  private void setTo(final String s) {
    final int length = s.length();
    final int needed = j + 1 + length;
    if (needed > b.length) {
      b = Arrays.copyOf(b, needed);
    }
    for (int i = 0; i < length; i++) {
      b[j + 1 + i] = s.charAt(i);
    }
    k = j + length;
  }

  private void replaceIfMeasured(final String s) {
    if (measure() > 0) {
      setTo(s);
    }
  }

  private void step1ab() {
    if (b[k] == 's') {
      if (ends("sses")) {
        k -= 2;
      } else if (ends("ies")) {
        setTo("i");
      } else if (b[k - 1] != 's') {
        k--;
      }
    }
    if (ends("eed")) {
      if (measure() > 0) {
        k--;
      }
    } else if ((ends("ed") || ends("ing")) && vowelInStem()) {
      k = j;
      if (ends("at")) {
        setTo("ate");
      } else if (ends("bl")) {
        setTo("ble");
      } else if (ends("iz")) {
        setTo("ize");
      } else if (doubleConsonant(k)) {
        k--;
        final char ch = b[k];
        if (ch == 'l' || ch == 's' || ch == 'z') {
          k++;
        }
      } else {
        j = k;
        if (measure() == 1 && cvc(k)) {
          setTo("e");
        }
      }
    }
  }

  private void step1c() {
    if (ends("y") && vowelInStem()) {
      b[k] = 'i';
    }
  }

  private void step2() {
    if (k == 0) {
      return;
    }
    switch (b[k - 1]) {
      case 'a' -> {
        if (ends("ational")) {
          replaceIfMeasured("ate");
        } else if (ends("tional")) {
          replaceIfMeasured("tion");
        }
      }
      case 'c' -> {
        if (ends("enci")) {
          replaceIfMeasured("ence");
        } else if (ends("anci")) {
          replaceIfMeasured("ance");
        }
      }
      case 'e' -> {
        if (ends("izer")) {
          replaceIfMeasured("ize");
        }
      }
      case 'l' -> {
        if (ends("bli")) {
          replaceIfMeasured("ble");
        } else if (ends("alli")) {
          replaceIfMeasured("al");
        } else if (ends("entli")) {
          replaceIfMeasured("ent");
        } else if (ends("eli")) {
          replaceIfMeasured("e");
        } else if (ends("ousli")) {
          replaceIfMeasured("ous");
        }
      }
      case 'o' -> {
        if (ends("ization")) {
          replaceIfMeasured("ize");
        } else if (ends("ation")) {
          replaceIfMeasured("ate");
        } else if (ends("ator")) {
          replaceIfMeasured("ate");
        }
      }
      case 's' -> {
        if (ends("alism")) {
          replaceIfMeasured("al");
        } else if (ends("iveness")) {
          replaceIfMeasured("ive");
        } else if (ends("fulness")) {
          replaceIfMeasured("ful");
        } else if (ends("ousness")) {
          replaceIfMeasured("ous");
        }
      }
      case 't' -> {
        if (ends("aliti")) {
          replaceIfMeasured("al");
        } else if (ends("iviti")) {
          replaceIfMeasured("ive");
        } else if (ends("biliti")) {
          replaceIfMeasured("ble");
        }
      }
      case 'g' -> {
        if (ends("logi")) {
          replaceIfMeasured("log");
        }
      }
      default -> {}
    }
  }

  private void step3() {
    switch (b[k]) {
      case 'e' -> {
        if (ends("icate")) {
          replaceIfMeasured("ic");
        } else if (ends("ative")) {
          replaceIfMeasured("");
        } else if (ends("alize")) {
          replaceIfMeasured("al");
        }
      }
      case 'i' -> {
        if (ends("iciti")) {
          replaceIfMeasured("ic");
        }
      }
      case 'l' -> {
        if (ends("ical")) {
          replaceIfMeasured("ic");
        } else if (ends("ful")) {
          replaceIfMeasured("");
        }
      }
      case 's' -> {
        if (ends("ness")) {
          replaceIfMeasured("");
        }
      }
      default -> {}
    }
  }

  private void step4() {
    if (k == 0) {
      return;
    }
    final boolean matched =
        switch (b[k - 1]) {
          case 'a' -> ends("al");
          case 'c' -> ends("ance") || ends("ence");
          case 'e' -> ends("er");
          case 'i' -> ends("ic");
          case 'l' -> ends("able") || ends("ible");
          case 'n' -> ends("ant") || ends("ement") || ends("ment") || ends("ent");
          case 'o' -> (ends("ion") && j >= 0 && (b[j] == 's' || b[j] == 't')) || ends("ou");
          case 's' -> ends("ism");
          case 't' -> ends("ate") || ends("iti");
          case 'u' -> ends("ous");
          case 'v' -> ends("ive");
          case 'z' -> ends("ize");
          default -> false;
        };
    if (matched && measure() > 1) {
      k = j;
    }
  }

  private void step5() {
    j = k;
    if (b[k] == 'e') {
      final int a = measure();
      if (a > 1 || a == 1 && !cvc(k - 1)) {
        k--;
      }
    }
    if (b[k] == 'l' && doubleConsonant(k) && measure() > 1) {
      k--;
    }
  }
}
