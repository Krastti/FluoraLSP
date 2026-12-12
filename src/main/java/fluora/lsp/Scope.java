package fluora.lsp;

import java.util.Objects;

/** Идентификаторы областей локальны для результата. У корневой области parentId равен null. */
public record Scope(int id, Integer parentId, SourceRange range) {
  public Scope {
    Objects.requireNonNull(range, "range");
  }
}
