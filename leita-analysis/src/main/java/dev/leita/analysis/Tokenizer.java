package dev.leita.analysis;

import java.util.List;

public interface Tokenizer {

  List<Token> tokenize(String text);
}
