package fluora.lsp.server;

import fluora.lsp.AnalysisResult;
import fluora.lsp.NativeAnalyzer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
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
  private final AnalysisResult analysis;
  private final boolean library;
  private AnalysisResult libraryAnalysis;

  SourceText(String text) {
    this(text, false);
  }

  SourceText(String text, boolean library) {
    this.library = library;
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
    analysis = NativeAnalyzer.analyze(utf8, library);
  }

  AnalysisResult analyze() {
    return analysis;
  }

  AnalysisResult analyzeLibrary() {
    if (library) {
      return analysis;
    }
    if (libraryAnalysis == null) {
      libraryAnalysis = NativeAnalyzer.analyze(utf8, true);
    }
    return libraryAnalysis;
  }

  List<String> completionContext(int offset) {
    return Arrays.asList(NativeAnalyzer.completionContext(utf8, offset));
  }

  String slice(int start, int end) {
    return new String(utf8, start, end - start, StandardCharsets.UTF_8);
  }

  int lineStart(int line) {
    return lines.get(line).start();
  }

  int lineEnd(int line) {
    return lines.get(line).end();
  }

  boolean preservesStructure(String formatted) {
    return NativeAnalyzer.preservesStructure(utf8, formatted.getBytes(StandardCharsets.UTF_8), false);
  }

  // Кодировка позиции задаёт ширину скаляра. Координата внутри скаляра недопустима
  int toOffset(Position position, Encoding encoding) {
    if (position.line() < 0 || position.line() >= lines.size() || position.character() < 0) {
      return -1;
    }
    var line = lines.get(position.line());
    int character = position.character();
    int offset = line.start();
    while (offset < line.end() && character > 0) {
      int lead = Byte.toUnsignedInt(utf8[offset]);
      int bytes = lead < 0x80 ? 1 : lead < 0xE0 ? 2 : lead < 0xF0 ? 3 : 4;
      character -= switch (encoding) {
        case UTF8 -> bytes;
        case UTF16 -> bytes == 4 ? 2 : 1;
        case UTF32 -> 1;
      };
      offset += bytes;
    }
    return character == 0 ? offset : -1;
  }

  int byteLength() {
    return utf8.length;
  }

  // Для последовательных токенов считаем только новый отрезок строки
  Position advance(Position previous, int previousOffset, int offset, Encoding encoding) {
    if (offset > lines.get(previous.line()).end()) {
      return toPosition(offset, encoding);
    }
    return new Position(previous.line(), previous.character() + width(previousOffset, offset, encoding));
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
    return new Position(low, width(line.start(), offset, encoding));
  }

  private int width(int start, int end, Encoding encoding) {
    if (encoding == Encoding.UTF8) {
      return end - start;
    }
    int character = 0;
    for (int i = start; i < end; ++i) {
      int lead = Byte.toUnsignedInt(utf8[i]);
      if ((lead & 0xC0) != 0x80) {
        character += encoding == Encoding.UTF16 && lead >= 0xF0 ? 2 : 1;
      }
    }
    return character;
  }
}
