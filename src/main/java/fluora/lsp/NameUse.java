package fluora.lsp;

import java.util.Objects;

/** receiverRange описывает доступное из AST выражение слева от точки. */
public record NameUse(
    String name, Kind kind, SourceRange nameRange, int scopeId, SourceRange receiverRange) {
  public enum Kind {
    READ,
    WRITE,
    READ_WRITE,
    CALL,
    FIELD_READ,
    FIELD_WRITE,
    FIELD_READ_WRITE,
    GLOBAL
  }

  public NameUse {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(nameRange, "nameRange");
  }
}
