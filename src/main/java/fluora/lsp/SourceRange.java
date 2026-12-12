package fluora.lsp;

/** Полуоткрытый диапазон байтов в исходном UTF-8. */
public record SourceRange(int startByte, int endByte) {
  public SourceRange {
    if (startByte < 0 || endByte < startByte) {
      throw new IllegalArgumentException("Invalid UTF-8 source range");
    }
  }
}
