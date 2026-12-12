package fluora.lsp;

import java.util.List;
import java.util.Objects;

/** parameters перечисляет параметры функции. ownerStruct указывает имя структуры для поля. */
public record Declaration(
    String name,
    Kind kind,
    int scopeId,
    SourceRange range,
    SourceRange nameRange,
    List<Parameter> parameters,
    String ownerStruct) {
  public enum Kind {
    VARIABLE,
    CONSTANT,
    FUNCTION,
    STRUCT,
    FIELD,
    PARAMETER,
    LOOP_VARIABLE
  }

  public record Parameter(String name, SourceRange nameRange) {
    public Parameter {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(nameRange, "nameRange");
    }
  }

  public Declaration {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(range, "range");
    Objects.requireNonNull(nameRange, "nameRange");
    parameters = List.copyOf(parameters);
  }
}
