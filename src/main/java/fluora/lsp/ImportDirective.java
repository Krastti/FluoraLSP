package fluora.lsp;

import java.util.Objects;

/** path хранит путь из директивы. literalRange может быть null. */
public record ImportDirective(Kind kind, String path, SourceRange literalRange) {
  public enum Kind {
    USING,
    USING_NATIVE
  }

  public ImportDirective {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(path, "path");
  }
}
