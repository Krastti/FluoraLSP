package fluora.lsp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Вход JNI для синтаксического анализа одного снимка исходника. */
public final class NativeAnalyzer {
  static {
    System.loadLibrary("fluora_lsp_jni");
  }

  private NativeAnalyzer() {}

  /** Возвращает данные разбора UTF-8. Режимы Main и Library задаются false и true. */
  public static AnalysisResult analyze(byte[] sourceUtf8, boolean library) {
    var strict = analyzeStrict(sourceUtf8, library);
    if (strict.status() == ParseStatus.COMPLETE) {
      return new AnalysisResult(strict.status(), strict.diagnostics(), strict.tokens(),
          strict.scopes(), strict.declarations(), strict.nameUses(), strict.calls(), strict.imports(),
          List.of(new SourceRange(0, sourceUtf8.length)));
    }
    return recover(sourceUtf8, library, strict);
  }

  private static native AnalysisResult analyzeStrict(byte[] sourceUtf8, boolean library);

  /** Проверяет допустимые продолжения строгим парсером FluoraCore в позиции байта UTF-8. */
  public static native String[] completionContext(byte[] sourceUtf8, int offset);

  /** Проверяет, занимает ли один токен-идентификатор весь переданный UTF-8. */
  public static native boolean isValidIdentifier(byte[] nameUtf8);

  /** Проверяет сохранность структуры, литералов, комментариев и порядка импортов. */
  public static native boolean preservesStructure(
      byte[] originalUtf8, byte[] formattedUtf8, boolean library);

  private static final Set<String> BLOCK_STARTS = Set.of("Function", "Struct", "When", "For", "Repeat");
  private static final Set<String> STATEMENT_STARTS = Set.of(
      "Function", "Struct", "When", "For", "Repeat", "Print", "Const", "Remember", "Using",
      "Global", "Return", "Break", "Continue");
  private static final Set<String> OPERATORS = Set.of(
      "Plus", "Minus", "Star", "Slash", "Percent", "Equals", "PlusEquals", "MinusEquals",
      "EqualEqual", "BangEqual", "Less", "LessEqual", "Greater", "GreaterEqual");

  private record Line(int start, int end, List<Token> tokens, Diagnostic lexicalError) {}

  // Строгий API не возвращает частичный AST. Индекс доверяет только фрагментам,
  // которые тот же парсер принял независимо, а не всему тексту ошибочного файла
  private static AnalysisResult recover(byte[] source, boolean library, AnalysisResult strict) {
    var lines = lines(source, strict);
    var allTokens = new ArrayList<Token>();
    var diagnostics = new ArrayList<Diagnostic>();
    var valid = new ArrayList<SourceRange>();
    var imports = new ArrayList<ImportDirective>();
    var fragment = new ArrayList<Line>();
    var delimiters = new ArrayDeque<Token>();
    int blocks = 0;
    boolean declarationsStarted = false;
    for (var line : lines) {
      String first = line.tokens().isEmpty() ? "" : line.tokens().get(0).kind();
      // Новое объявление верхнего уровня — синхронизация даже после пропущенного end
      boolean newTopLevel = (first.equals("Function") || first.equals("Struct"))
          && line.tokens().get(0).range().startByte() == line.start();
      boolean interruptedExpression = !delimiters.isEmpty()
          && (STATEMENT_STARTS.contains(first) || first.equals("End") || first.equals("Otherwise"));
      if (!fragment.isEmpty() && (newTopLevel || interruptedExpression && blocks == 0)) {
        declarationsStarted |= recoverFragment(source, library, fragment, declarationsStarted,
            diagnostics, valid, imports);
        fragment.clear();
        delimiters.clear();
        blocks = 0;
      } else if (interruptedExpression) {
        delimiters.clear();
      }
      allTokens.addAll(line.tokens());
      if (line.end() > line.start() && source[line.end() - 1] == '\n') {
        int startOfNewline = line.end() - 1;
        if (startOfNewline > line.start() && source[startOfNewline - 1] == '\r') --startOfNewline;
        allTokens.add(new Token("Newline", new SourceRange(startOfNewline, line.end())));
      }
      if (line.lexicalError() != null) {
        diagnostics.add(line.lexicalError());
        if (!fragment.isEmpty()) {
          declarationsStarted |= recoverFragment(source, library, fragment, declarationsStarted,
              diagnostics, valid, imports);
          fragment.clear();
        }
        delimiters.clear();
        blocks = 0;
        continue;
      }
      if (line.tokens().isEmpty() && fragment.isEmpty()) continue;
      fragment.add(line);
      if (delimiters.isEmpty() && BLOCK_STARTS.contains(first)) ++blocks;
      for (var token : line.tokens()) {
        if (token.kind().equals("End") && delimiters.isEmpty() && blocks > 0) --blocks;
        updateDelimiters(delimiters, token);
      }
      if (blocks == 0 && delimiters.isEmpty()) {
        declarationsStarted |= recoverFragment(source, library, fragment, declarationsStarted,
            diagnostics, valid, imports);
        fragment.clear();
      }
    }
    if (!fragment.isEmpty()) {
      recoverFragment(source, library, fragment, declarationsStarted, diagnostics, valid, imports);
    }
    if (diagnostics.isEmpty()) {
      // Ошибка может зависеть от контекста между независимыми фрагментами
      diagnostics.add(locate(source, strict.diagnostics().get(0), allTokens, source.length));
      valid.clear();
      imports.clear();
    }
    diagnostics.sort((left, right) -> Integer.compare(left.range().startByte(), right.range().startByte()));
    allTokens.add(new Token("EndOfFile", new SourceRange(source.length, source.length)));
    allTokens.sort((left, right) -> Integer.compare(left.range().startByte(), right.range().startByte()));
    return new AnalysisResult(valid.isEmpty() ? ParseStatus.FAILED : ParseStatus.PARTIAL,
        diagnostics, allTokens, List.of(), List.of(), List.of(), List.of(), imports, valid);
  }

  private static boolean recoverFragment(byte[] source, boolean library, List<Line> lines,
      boolean declarationsStarted, List<Diagnostic> diagnostics, List<SourceRange> valid,
      List<ImportDirective> imports) {
    int start = lines.get(0).start();
    int end = lines.get(lines.size() - 1).end();
    var tokens = lines.stream().flatMap(line -> line.tokens().stream()).toList();
    if (tokens.isEmpty()) return false;
    boolean using = tokens.get(0).kind().equals("Using");
    if (using && declarationsStarted) {
      diagnostics.add(new Diagnostic("parser", Diagnostic.Stage.PARSER,
          "using допускается только перед инструкциями и объявлениями функций", tokens.get(0).range()));
      return false;
    }
    var sample = Arrays.copyOfRange(source, start, end);
    var parsed = analyzeStrict(sample, library);
    if (parsed.status() == ParseStatus.COMPLETE) {
      valid.add(new SourceRange(start, end));
      for (var item : parsed.imports()) {
        imports.add(new ImportDirective(item.kind(), item.path(), shifted(item.literalRange(), start)));
      }
    } else {
      var failure = parsed.diagnostics().get(0);
      if (lines.size() >= 3 && lines.size() <= 32 && sample.length <= 8192
          && BLOCK_STARTS.contains(tokens.get(0).kind()) && tokens.get(tokens.size() - 1).kind().equals("End")
          && recoverBlock(source, library, lines, sample, diagnostics, valid)) {
        return true;
      }
      diagnostics.add(locateFragment(source, failure, tokens, start, end, library));
    }
    return !using;
  }

  private record RepairUnit(int start, int end, List<Token> tokens) {}

  // Сначала проверяем каркас блока без инструкций тела, затем по очереди возвращаем
  // независимые части. Так две ошибки не делают недостоверным весь корректный блок
  private static boolean recoverBlock(byte[] source, boolean library, List<Line> lines,
      byte[] sample, List<Diagnostic> diagnostics, List<SourceRange> valid) {
    var units = new ArrayList<RepairUnit>();
    var delimiters = new ArrayDeque<Token>();
    var buffer = new ArrayList<Token>();
    int unitStart = -1;
    int unitEnd = -1;
    for (int i = 1; i < lines.size(); ++i) {
      var line = lines.get(i);
      if (line.tokens().isEmpty()) continue;
      String first = line.tokens().get(0).kind();
      boolean structural = BLOCK_STARTS.contains(first) || first.equals("End") || first.equals("Otherwise");
      if (unitStart >= 0 && (structural || STATEMENT_STARTS.contains(first))) {
        units.add(new RepairUnit(unitStart, unitEnd, List.copyOf(buffer)));
        unitStart = -1;
        buffer.clear();
        delimiters.clear();
      }
      if (structural || i == lines.size() - 1) continue;
      if (unitStart < 0) unitStart = line.start();
      unitEnd = line.end();
      buffer.addAll(line.tokens());
      for (var token : line.tokens()) updateDelimiters(delimiters, token);
      if (delimiters.isEmpty()) {
        units.add(new RepairUnit(unitStart, unitEnd, List.copyOf(buffer)));
        unitStart = -1;
        buffer.clear();
      }
    }
    if (units.isEmpty()) return false;
    int start = lines.get(0).start();
    byte[] repaired = sample.clone();
    for (var unit : units) hide(repaired, unit.start() - start, unit.end() - start);
    if (analyzeStrict(repaired, library).status() != ParseStatus.COMPLETE) return false;
    var errors = new ArrayList<Diagnostic>();
    var regions = new ArrayList<SourceRange>();
    int cleanFrom = start;
    for (var unit : units) {
      System.arraycopy(source, unit.start(), repaired, unit.start() - start, unit.end() - unit.start());
      var result = analyzeStrict(repaired, library);
      if (result.status() != ParseStatus.COMPLETE) {
        if (unit.start() > cleanFrom) regions.add(new SourceRange(cleanFrom, unit.start()));
        cleanFrom = unit.end();
        errors.add(locate(source, result.diagnostics().get(0), unit.tokens(), unit.end()));
        hide(repaired, unit.start() - start, unit.end() - start);
      }
    }
    if (errors.isEmpty()) return false;
    int end = lines.get(lines.size() - 1).end();
    if (cleanFrom < end) regions.add(new SourceRange(cleanFrom, end));
    diagnostics.addAll(errors);
    valid.addAll(regions);
    return true;
  }

  private static void hide(byte[] text, int start, int end) {
    for (int i = start; i < end; i++) {
      if (text[i] != '\r' && text[i] != '\n') text[i] = ' ';
    }
  }

  private static List<Line> lines(byte[] source, AnalysisResult strict) {
    var lines = new ArrayList<Line>();
    boolean retryLexer = strict.diagnostics().get(0).stage() == Diagnostic.Stage.LEXER;
    int index = 0;
    for (int start = 0; start < source.length; ) {
      int end = start;
      while (end < source.length && source[end++] != '\n') {}
      var tokens = new ArrayList<Token>();
      Diagnostic lexicalError = null;
      if (retryLexer) {
        var line = analyzeStrict(Arrays.copyOfRange(source, start, end), false);
        if (!line.diagnostics().isEmpty() && line.diagnostics().get(0).stage() == Diagnostic.Stage.LEXER) {
          int lineEnd = contentEnd(source, end);
          var original = line.diagnostics().get(0);
          // Закрытая пробной кавычкой строка подтверждает её открывающий токен в лексере ядра
          byte[] withQuote = Arrays.copyOf(Arrays.copyOfRange(source, start, lineEnd), lineEnd - start + 1);
          withQuote[withQuote.length - 1] = '"';
          var probe = analyzeStrict(withQuote, false);
          SourceRange opener = null;
          for (var token : probe.tokens()) {
            if (token.kind().equals("String") && token.range().endByte() == withQuote.length) {
              int offset = start + token.range().startByte();
              opener = new SourceRange(offset, offset + 1);
            }
          }
          var range = opener != null ? new SourceRange(lineEnd, lineEnd)
              : locateLexer(source, start, lineEnd);
          lexicalError = new Diagnostic(original.code(), original.stage(), original.message(), range, opener);
        } else {
          for (var token : line.tokens()) {
            if (!token.kind().equals("EndOfFile")) tokens.add(new Token(token.kind(), shifted(token.range(), start)));
          }
        }
      } else {
        while (index < strict.tokens().size() && strict.tokens().get(index).range().startByte() < end) {
          tokens.add(strict.tokens().get(index++));
        }
      }
      tokens.removeIf(token -> token.kind().equals("Newline") || token.kind().equals("EndOfFile"));
      lines.add(new Line(start, end, tokens, lexicalError));
      end = Math.max(end, start + 1);
      start = end;
    }
    return lines;
  }

  private static SourceRange shifted(SourceRange range, int offset) {
    return range == null ? null : new SourceRange(range.startByte() + offset, range.endByte() + offset);
  }

  private static int contentEnd(byte[] source, int end) {
    while (end > 0 && (source[end - 1] == '\n' || source[end - 1] == '\r')) --end;
    while (end > 0 && (source[end - 1] == ' ' || source[end - 1] == '\t')) --end;
    return end;
  }

  private static void updateDelimiters(ArrayDeque<Token> delimiters, Token token) {
    switch (token.kind()) {
      case "LeftParen", "LeftBracket", "LeftBrace" -> delimiters.push(token);
      case "RightParen", "RightBracket", "RightBrace" -> {
        if (!delimiters.isEmpty()
            && matching(delimiters.peek().kind()).equals(token.kind())) delimiters.pop();
      }
      default -> { }
    }
  }

  private static String matching(String kind) {
    return switch (kind) {
      case "LeftParen" -> "RightParen";
      case "LeftBracket" -> "RightBracket";
      case "LeftBrace" -> "RightBrace";
      default -> "";
    };
  }

  // Подмена одного символа служит пробой лексера и не меняет исходный буфер
  private static SourceRange locateLexer(byte[] source, int start, int end) {
    if (end - start <= 256) {
      for (int cursor = start; cursor < end; ) {
        int position = cursor++;
        while (cursor < end && (source[cursor] & 0xC0) == 0x80) ++cursor;
        if (source[position] == ' ' || source[position] == '\t') continue;
        var probe = Arrays.copyOfRange(source, start, end);
        Arrays.fill(probe, position - start, cursor - start, (byte) ' ');
        var parsed = analyzeStrict(probe, false);
        if (parsed.diagnostics().isEmpty() || parsed.diagnostics().get(0).stage() != Diagnostic.Stage.LEXER) {
          return new SourceRange(position, cursor);
        }
      }
    }
    return new SourceRange(end, end);
  }

  private static Diagnostic locateFragment(byte[] source, Diagnostic failure, List<Token> tokens,
      int start, int end, boolean library) {
    if (!tokens.isEmpty() && tokens.size() <= 32 && end - start <= 2048) {
      var last = tokens.get(tokens.size() - 1);
      // Место закрытия скобки и последний оператор полезнее удаления произвольного токена
      var delimiters = new ArrayDeque<Token>();
      for (var token : tokens) updateDelimiters(delimiters, token);
      if (delimiters.isEmpty() && !OPERATORS.contains(last.kind())) {
        for (int i = 1; i < tokens.size(); ++i) {
          var range = tokens.get(i).range();
          var probe = Arrays.copyOfRange(source, start, end);
          Arrays.fill(probe, range.startByte() - start, range.endByte() - start, (byte) ' ');
          if (analyzeStrict(probe, library).status() == ParseStatus.COMPLETE) {
            return new Diagnostic(failure.code(), failure.stage(), failure.message(), range);
          }
        }
      }
    }
    return locate(source, failure, tokens, end);
  }

  private static Diagnostic locate(byte[] source, Diagnostic failure, List<Token> tokens, int end) {
    var delimiters = new ArrayDeque<Token>();
    for (var token : tokens) updateDelimiters(delimiters, token);
    if (!tokens.isEmpty()) {
      var last = tokens.get(tokens.size() - 1);
      if (OPERATORS.contains(last.kind())) {
        var operator = new String(source, last.range().startByte(),
            last.range().endByte() - last.range().startByte(), StandardCharsets.UTF_8);
        return new Diagnostic(failure.code(), failure.stage(),
            "После оператора " + operator + " ожидается выражение", last.range());
      }
      if (!delimiters.isEmpty()) {
        var opener = delimiters.peek();
        int insertion = Math.max(opener.range().endByte(), contentEnd(source, end));
        return new Diagnostic(failure.code(), failure.stage(), failure.message(),
            new SourceRange(insertion, insertion), opener.range());
      }
      return new Diagnostic(failure.code(), failure.stage(), failure.message(), last.range());
    }
    int insertion = contentEnd(source, end);
    return new Diagnostic(failure.code(), failure.stage(), failure.message(),
        new SourceRange(insertion, insertion));
  }

  // JNI передаёт обычный UTF-8. Java декодирует строки и владеет данными снимка
  private static AnalysisResult createResult(
      byte[] errorUtf8, boolean lexerError, byte[][] pathsUtf8, boolean[] nativeImports,
      String[] tokenKinds, int[] offsets) {
    var tokens = new ArrayList<Token>(tokenKinds.length);
    for (int i = 0; i < tokenKinds.length; ++i) {
      tokens.add(new Token(tokenKinds[i], new SourceRange(offsets[2 * i], offsets[2 * i + 1])));
    }
    if (errorUtf8 != null) {
      var stage = lexerError ? Diagnostic.Stage.LEXER : Diagnostic.Stage.PARSER;
      var diagnostic = new Diagnostic(lexerError ? "lexer" : "parser", stage,
          new String(errorUtf8, StandardCharsets.UTF_8), null);
      return new AnalysisResult(ParseStatus.FAILED, List.of(diagnostic), tokens,
          List.of(), List.of(), List.of(), List.of(), List.of());
    }

    var imports = new ArrayList<ImportDirective>(pathsUtf8.length);
    // Успешный разбор гарантирует порядок директив и их расположение перед инструкциями
    int nextToken = 0;
    for (int i = 0; i < pathsUtf8.length; ++i) {
      var kind = nativeImports[i] ? ImportDirective.Kind.USING_NATIVE : ImportDirective.Kind.USING;
      while (nextToken < tokens.size() && tokens.get(nextToken).kind().equals("Newline")) {
        ++nextToken;
      }
      var literal = nextToken + (nativeImports[i] ? 2 : 1);
      var range = literal < tokens.size() && tokens.get(nextToken).kind().equals("Using")
          && tokens.get(literal).kind().equals("String") ? tokens.get(literal).range() : null;
      imports.add(new ImportDirective(kind, new String(pathsUtf8[i], StandardCharsets.UTF_8), range));
      nextToken = literal + 1;
    }
    return new AnalysisResult(ParseStatus.COMPLETE, List.of(), tokens,
        List.of(), List.of(), List.of(), List.of(), imports);
  }
}
