package fluora.lsp.server;

import fluora.lsp.AnalysisResult;
import fluora.lsp.NativeAnalyzer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class SourceText {
  enum Encoding {
    UTF8("utf-8"), UTF16("utf-16"), UTF32("utf-32");

    final String name;

    Encoding(String name) {
      this.name = name;
    }
  }

  record Position(int line, int character) {}
  private record Line(int start, int end) {}

  private final byte[] utf8;
  private final List<Line> lines = new ArrayList<>();

  SourceText(String text) {
    utf8 = text.getBytes(StandardCharsets.UTF_8);
    int start = 0;
    for (int i = 0; i < utf8.length; ++i) {
      if (utf8[i] == '\r' || utf8[i] == '\n') {
        lines.add(new Line(start, i));
        if (utf8[i] == '\r' && i + 1 < utf8.length && utf8[i + 1] == '\n') {
          ++i;
        }
        start = i + 1;
      }
    }
    lines.add(new Line(start, utf8.length));
  }

  AnalysisResult analyze() {
    return NativeAnalyzer.analyze(utf8, false);
  }

  int byteLength() {
    return utf8.length;
  }

  // В LSP конец строки стоит перед переводом строки. Середина CRLF и скаляра недопустима
  Position toPosition(int offset, Encoding encoding) {
    if (offset < 0 || offset > utf8.length) {
      return null;
    }
    int low = 0;
    int high = lines.size();
    while (low + 1 < high) {
      int mid = low + (high - low) / 2;
      if (lines.get(mid).start() <= offset) {
        low = mid;
      } else {
        high = mid;
      }
    }
    Line line = lines.get(low);
    if (offset > line.end() || (offset < utf8.length && (utf8[offset] & 0xC0) == 0x80)) {
      return null;
    }
    if (encoding == Encoding.UTF8) {
      return new Position(low, offset - line.start());
    }
    int character = 0;
    for (int i = line.start(); i < offset; ++i) {
      int lead = Byte.toUnsignedInt(utf8[i]);
      if ((lead & 0xC0) != 0x80) {
        character += encoding == Encoding.UTF16 && lead >= 0xF0 ? 2 : 1;
      }
    }
    return new Position(low, character);
  }
}
