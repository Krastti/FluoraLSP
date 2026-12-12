package fluora.lsp.server;

import fluora.lsp.ImportDirective;
import fluora.lsp.ParseStatus;
import fluora.lsp.SourceRange;
import fluora.lsp.Token;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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

  record Suggestion(String label, int kind) {}
  record Help(String text, SourceRange range) {}

  private EditorFeatures() {}

  static List<Suggestion> complete(SourceText source, int offset, int lineStart) {
    var analysis = source.analyze();
    if (analysis.tokens().isEmpty()) {
      return List.of();
    }
    String prefix = "";
    int gapStart = lineStart;
    String previousKind = "";
    for (var token : analysis.tokens()) {
      var range = token.range();
      if (range.startByte() > offset) {
        break;
      }
      if ((token.kind().equals("Identifier") || KEYWORDS.containsKey(token.kind()))
          && offset <= range.endByte()) {
        prefix = source.slice(range.startByte(), offset);
        break;
      }
      if (token.kind().equals("String") && contains(range, offset)) {
        return List.of();
      }
      if (range.endByte() <= offset && range.startByte() >= lineStart
          && !token.kind().equals("EndOfFile")) {
        gapStart = range.endByte();
        previousKind = token.kind();
      }
    }
    if (previousKind.equals("Dot") || source.slice(gapStart, offset).contains("//")) {
      return List.of();
    }
    var items = new ArrayList<Suggestion>();
    String matched = prefix;
    KEYWORDS.keySet().stream().map(kind -> kind.toLowerCase(Locale.ROOT)).sorted()
        .filter(label -> label.startsWith(matched)).forEach(label -> items.add(new Suggestion(label, 14)));
    if (analysis.status() == ParseStatus.COMPLETE) {
      var tokens = analysis.tokens();
      var labels = new HashSet<String>();
      for (int i = 1; i < tokens.size(); ++i) {
        int kind = declarationKind(tokens.get(i - 1), tokens.get(i));
        if (kind >= 0) {
          var range = tokens.get(i).range();
          String label = source.slice(range.startByte(), range.endByte());
          if (label.startsWith(prefix) && labels.add(label)) {
            items.add(new Suggestion(label, kind == 3 ? 3 : 22));
          }
        }
      }
    }
    return items;
  }

  static Help hover(SourceText source, int offset) {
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
      if (analysis.status() == ParseStatus.COMPLETE && i > 0) {
        int kind = declarationKind(tokens.get(i - 1), token);
        if (kind == 3) {
          int end = i + 1;
          while (!tokens.get(end).kind().equals("RightParen")) {
            ++end;
          }
          return new Help(source.slice(tokens.get(i - 1).range().startByte(),
              tokens.get(end).range().endByte()), range);
        }
        if (kind == 4) {
          return new Help("Структура " + source.slice(range.startByte(), range.endByte()), range);
        }
      }
      return null;
    }
    return null;
  }

  // Диапазон пути приходит из снимка успешного разбора. Нативные импорты не открываем
  static String importTarget(SourceText source, String uri, int offset) {
    for (var directive : source.analyze().imports()) {
      var range = directive.literalRange();
      if (directive.kind() != ImportDirective.Kind.USING || range == null || !contains(range, offset)) {
        continue;
      }
      try {
        var document = Path.of(URI.create(uri));
        if (Files.exists(document)) {
          document = document.toRealPath();
        }
        var target = document.resolveSibling(directive.path()).toRealPath();
        return Files.isRegularFile(target) ? target.toUri().toASCIIString() : null;
      } catch (IllegalArgumentException | IOException | FileSystemNotFoundException invalid) {
        return null;
      }
    }
    return null;
  }

  static List<Integer> semanticTokens(SourceText source, SourceText.Encoding encoding) {
    var result = new ArrayList<Integer>();
    var analysis = source.analyze();
    var tokens = analysis.tokens();
    var previous = new SourceText.Position(0, 0);
    int previousOffset = 0;
    for (int i = 0; i < tokens.size(); ++i) {
      var token = tokens.get(i);
      int type = switch (token.kind()) {
        case "String" -> 1;
        case "Number" -> 2;
        default -> KEYWORDS.containsKey(token.kind()) ? 0
            : i > 0 && analysis.status() == ParseStatus.COMPLETE
                ? declarationKind(tokens.get(i - 1), token) : -1;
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

  // В успешно разобранном файле function и struct могут предшествовать имени только в объявлении
  private static int declarationKind(Token previous, Token name) {
    if (!name.kind().equals("Identifier")) {
      return -1;
    }
    return switch (previous.kind()) {
      case "Function" -> 3;
      case "Struct" -> 4;
      default -> -1;
    };
  }

  private static boolean contains(SourceRange range, int offset) {
    return range.startByte() <= offset && offset < range.endByte();
  }
}
