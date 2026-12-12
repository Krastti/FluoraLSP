package fluora.lsp;

import java.util.Objects;

/** Диагностика разбора с необязательным диапазоном связанного токена. */
public record Diagnostic(String code, Stage stage, String message, SourceRange range,
    SourceRange relatedRange) {
  public enum Stage {
    LEXER,
    PARSER
  }

  public Diagnostic(String code, Stage stage, String message, SourceRange range) {
    this(code, stage, message, range, null);
  }

  public Diagnostic {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(stage, "stage");
    Objects.requireNonNull(message, "message");
  }
}
