package fluora.lsp;

import java.util.Objects;

/** Диагностика разбора. range может быть null. */
public record Diagnostic(String code, Stage stage, String message, SourceRange range) {
  public enum Stage {
    LEXER,
    PARSER
  }

  public Diagnostic {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(stage, "stage");
    Objects.requireNonNull(message, "message");
  }
}
