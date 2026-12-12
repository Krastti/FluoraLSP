package fluora.lsp;

import java.util.List;
import java.util.Objects;

/** Смещения скобок указывают на их первый байт. closeParenByte может быть null. */
public record CallSite(
    SourceRange calleeRange, int openParenByte, List<SourceRange> argumentRanges,
    Integer closeParenByte) {
  public CallSite {
    Objects.requireNonNull(calleeRange, "calleeRange");
    if (openParenByte < 0 || (closeParenByte != null && closeParenByte <= openParenByte)) {
      throw new IllegalArgumentException("Invalid call parentheses offsets");
    }
    argumentRanges = List.copyOf(argumentRanges);
  }
}
