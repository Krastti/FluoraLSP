package fluora.lsp.server;

import fluora.lsp.Declaration.Kind;
import fluora.lsp.ImportDirective;
import fluora.lsp.SourceRange;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class EditorFeatures {
  static final List<String> TOKEN_TYPES = List.of("keyword", "string", "number", "function", "struct");

  private static final Map<String, String> KEYWORDS = Map.ofEntries(
      Map.entry("Remember", "Создаёт переменную или обновляет её значение."),
      Map.entry("Const", "Объявляет имя с неизменяемым значением."),
      Map.entry("Global", "Разрешает функции изменять существующую глобальную переменную."),
      Map.entry("Struct", "Объявляет структуру с именованными полями."),
      Map.entry("Print", "Вычисляет выражение и выводит его значение."),
      Map.entry("When", "Выполняет блок, если условие истинно."),
      Map.entry("Otherwise", "Выполняет блок, если условие в when ложно."),
      Map.entry("Repeat", "Начинает цикл repeat while."),
      Map.entry("While", "Задаёт условие продолжения цикла repeat while."),
      Map.entry("End", "Закрывает блок или однострочную функцию."),
      Map.entry("For", "Начинает цикл по целочисленному диапазону."),
      Map.entry("In", "Отделяет имя счётчика от диапазона в заголовке for."),
      Map.entry("Range", "Задаёт в заголовке for диапазон от нуля до исключённой границы."),
      Map.entry("Function", "Объявляет функцию с именованными параметрами."),
      Map.entry("Return", "Завершает текущий вызов и возвращает значение."),
      Map.entry("Using", "Подключает файл относительно каталога исходного файла."),
      Map.entry("Native", "Указывает, что using подключает нативную библиотеку."),
      Map.entry("Break", "Завершает ближайший цикл."),
      Map.entry("Continue", "Переходит к следующей итерации ближайшего цикла."));

  private static final Map<String, String> BLOCKS = Map.of(
      "function", "function ${1:name}(${2:x}) ->\n\treturn ${3:0}\nend$0",
      "when", "when ${1:1 < 2}\n\t$0\nend",
      "repeat", "repeat while ${1:1 < 2}\n\t$0\nend",
      "for", "for ${1:i} in range(${2:10})\n\t$0\nend");

  record Suggestion(String label, int kind, String filterText, String newText, SourceRange edit, boolean snippet) {
    Suggestion(String label, int kind) {
      this(label, kind, null, null, null, false);
    }
  }
  record Help(String text, SourceRange range) {}

  private EditorFeatures() {}

  static List<Suggestion> complete(SourceText source, SymbolIndex symbols, int offset,
                                   int lineStart, int lineEnd, boolean snippets) {
    int prefixStart = offset;
    int gapStart = lineStart;
    int previous = -1;
    int prefixEnd = offset;
    var tokens = source.analyze().tokens();
    for (int i = 0; i < tokens.size(); ++i) {
      var token = tokens.get(i);
      var range = token.range();
      if (range.startByte() > offset) {
        break;
      }
      if ((token.kind().equals("Identifier") || KEYWORDS.containsKey(token.kind()))
          && offset <= range.endByte() && range.startByte() >= lineStart) {
        prefixStart = range.startByte();
        prefixEnd = range.endByte();
        break;
      }
      if (token.kind().equals("String") && contains(range, offset)) {
        return List.of();
      }
      if (range.endByte() <= offset && range.startByte() >= lineStart
          && !token.kind().equals("EndOfFile")) {
        gapStart = range.endByte();
        previous = i;
      }
    }
    var gap = source.slice(gapStart, offset);
    if (gap.contains("//") || gap.contains("\"")) {
      return List.of();
    }
    var prefix = source.slice(prefixStart, offset);
    if (previous >= 0 && tokens.get(previous).kind().equals("Dot")) {
      return completeFields(source, symbols, tokens, previous, prefix, new SourceRange(prefixStart, prefixEnd));
    }
    var context = source.completionContext(prefixStart);
    var candidates = new LinkedHashMap<String, Suggestion>();
    for (String permitted : context) {
      if (permitted.equals("$statement-call") && "writeText".startsWith(prefix)) {
        candidates.putIfAbsent("writeText", new Suggestion("writeText", 3));
      } else if (!permitted.startsWith("$") && permitted.startsWith(prefix)) {
        candidates.putIfAbsent(permitted, new Suggestion(permitted, permitted.equals("writeText") ? 3 : 14));
      }
    }
    if (context.contains("$value")) {
      for (var symbol : symbols.visibleAt(prefixStart)) {
        if (symbol.name().startsWith(prefix)) {
          int kind = switch (symbol.kind()) {
            case FUNCTION -> 3;
            case STRUCT -> 22;
            case CONSTANT -> 21;
            case FIELD -> 5;
            default -> 6;
          };
          candidates.putIfAbsent(symbol.name(), new Suggestion(symbol.name(), kind));
        }
      }
    }
    if (snippets && offset == prefixEnd && source.slice(lineStart, prefixStart).isBlank()
        && source.slice(offset, lineEnd).isBlank()) {
      for (var entry : BLOCKS.entrySet()) {
        String keyword = entry.getKey();
        if (context.contains(keyword) && keyword.startsWith(prefix)) {
          String label = (keyword.equals("repeat") ? "repeat while" : keyword) + " … end";
          candidates.put(label, new Suggestion(label, 15, keyword, entry.getValue(),
              new SourceRange(prefixStart, offset), true));
        }
      }
    }
    return candidates.values().stream().sorted(Comparator.comparing(Suggestion::label)).toList();
  }

  private static List<Suggestion> completeFields(SourceText source, SymbolIndex symbols,
      List<fluora.lsp.Token> tokens, int dot, String prefix, SourceRange edit) {
    if (dot == 0 || !tokens.get(dot - 1).kind().equals("Identifier")
        || (dot >= 2 && tokens.get(dot - 2).kind().equals("Dot"))) {
      return List.of();
    }
    var receiver = tokens.get(dot - 1).range();
    return symbols.fieldsOf(source.slice(receiver.startByte(), receiver.endByte()), receiver.startByte()).stream()
        .filter(field -> field.startsWith(prefix))
        .sorted()
        .map(field -> new Suggestion(field, 5, null, field, edit, false))
        .toList();
  }

  static Help hover(SourceText source, SymbolIndex symbols, int offset) {
    var analysis = source.analyze();
    var tokens = analysis.tokens();
    for (int i = 0; i < tokens.size(); ++i) {
      var token = tokens.get(i);
      var range = token.range();
      if (!contains(range, offset)) {
        continue;
      }
      var description = KEYWORDS.get(token.kind());
      if (description != null) {
        return new Help(source.slice(range.startByte(), range.endByte()) + "\n\n" + description, range);
      }
      var declaration = symbols.declarationAt(range);
      if (declaration != null) {
        if (declaration.kind() == Kind.FUNCTION && declaration.signature() != null) {
          return new Help(declaration.signature(), range);
        }
        if (declaration.kind() == Kind.STRUCT) {
          return new Help("Структура " + declaration.name(), range);
        }
      }
      return null;
    }
    return null;
  }

  // Только исходные импорты; путь из открытого буфера имеет приоритет над диском
  static String importTarget(SourceText source, DocumentStore documents, String uri, int offset) {
    var document = SymbolIndex.canonicalPath(uri);
    for (var directive : source.analyze().imports()) {
      var range = directive.literalRange();
      if (directive.kind() != ImportDirective.Kind.USING || range == null || !contains(range, offset)) {
        continue;
      }
      var target = SymbolIndex.resolveImport(document, directive.path());
      if (target != null) {
        var open = documents.getFile(target);
        return open != null ? open.uri() : Files.isRegularFile(target) ? target.toUri().toASCIIString() : null;
      }
    }
    return null;
  }

  static List<Integer> semanticTokens(SourceText source, SymbolIndex symbols, SourceText.Encoding encoding) {
    var result = new ArrayList<Integer>();
    var analysis = source.analyze();
    var tokens = analysis.tokens();
    var previous = new SourceText.Position(0, 0);
    int previousOffset = 0;
    for (int i = 0; i < tokens.size(); ++i) {
      var token = tokens.get(i);
      var declaration = symbols.declarationAt(token.range());
      int type = switch (token.kind()) {
        case "String" -> 1;
        case "Number" -> 2;
        default -> KEYWORDS.containsKey(token.kind()) ? 0
            : declaration == null ? -1 : switch (declaration.kind()) {
              case FUNCTION -> 3;
              case STRUCT -> 4;
              default -> -1;
            };
      };
      if (type < 0) {
        continue;
      }
      var start = source.advance(previous, previousOffset, token.range().startByte(), encoding);
      var end = source.advance(start, token.range().startByte(), token.range().endByte(), encoding);
      int deltaLine = start.line() - previous.line();
      result.add(deltaLine);
      result.add(deltaLine == 0 ? start.character() - previous.character() : start.character());
      result.add(end.character() - start.character());
      result.add(type);
      result.add(0);
      previous = start;
      previousOffset = token.range().startByte();
    }
    return result;
  }

  private static boolean contains(SourceRange range, int offset) {
    return range.startByte() <= offset && offset < range.endByte();
  }
}
