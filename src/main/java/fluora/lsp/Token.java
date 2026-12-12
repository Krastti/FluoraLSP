package fluora.lsp;

import java.util.Objects;

/** kind хранит символьное имя TokenType из FluoraCore. */
public record Token(String kind, SourceRange range) {
  public Token {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(range, "range");
  }
}
