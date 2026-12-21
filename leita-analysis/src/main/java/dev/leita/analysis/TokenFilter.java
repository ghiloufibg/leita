package dev.leita.analysis;

import java.util.List;

public interface TokenFilter {

  List<Token> apply(List<Token> tokens);
}
