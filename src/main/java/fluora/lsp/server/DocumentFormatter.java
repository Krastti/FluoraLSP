package fluora.lsp.server;

import fluora.lsp.ParseStatus;
import fluora.lsp.Token;
import java.util.List;
import java.util.Set;

final class DocumentFormatter {
  private static final Set<String> SPACED_OPERATORS = Set.of(
      "Equals", "EqualEqual", "BangEqual", "Less", "LessEqual", "Greater", "GreaterEqual",
      "Plus", "Star", "Slash", "Percent", "PlusEquals", "MinusEquals", "Arrow");
  private static final Set<String> OPERAND_END = Set.of(
      "Identifier", "Number", "String", "RightParen", "RightBracket", "Increment", "Decrement");
  private static final int MAX_INDENT_OUTPUT = 4 * 1024 * 1024;

  private DocumentFormatter() {}

  static String format(SourceText source, String indent) {
    var analysis = source.analyze();
    if (analysis.status() != ParseStatus.COMPLETE || analysis.tokens().isEmpty()) {
      return null;
    }
    var tokens = analysis.tokens();
    var formatted = new StringBuilder();
    int start = 0;
    int first = 0;
    int depth = 0;
    int indentBudget = MAX_INDENT_OUTPUT;
    for (int i = 0; i < tokens.size(); ++i) {
      var boundary = tokens.get(i);
      if (!boundary.kind().equals("Newline") && !boundary.kind().equals("EndOfFile")) {
        continue;
      }
      var line = tokens.subList(first, i);
      int end = boundary.range().startByte();
      if (line.isEmpty()) {
        formatted.append(source.slice(start, end));
      } else {
        var firstKind = line.get(0).kind();
        if (firstKind.equals("End") || firstKind.equals("Otherwise")) {
          --depth;
        }
        if (depth < 0 || depth > indentBudget / indent.length()) {
          return null;
        }
        indentBudget -= depth * indent.length();
        formatted.append(indent.repeat(depth));
        appendLine(source, line, end, formatted);
        if (opensBlock(firstKind, line.get(line.size() - 1).kind())) {
          ++depth;
        }
      }
      start = boundary.range().endByte();
      formatted.append(source.slice(end, start));
      first = i + 1;
    }
    String candidate = formatted.toString();
    return depth == 0 && !candidate.equals(source.slice(0, source.byteLength()))
        && source.preservesStructure(candidate) ? candidate : null;
  }

  private static boolean opensBlock(String firstKind, String lastKind) {
    return switch (firstKind) {
      case "Struct", "When", "Otherwise", "Repeat", "For" -> true;
      case "Function" -> lastKind.equals("Arrow");
      default -> false;
    };
  }

  // Строки с возможным комментарием сохраняем целиком после отступа
  private static void appendLine(SourceText source, List<Token> tokens, int end,
                                 StringBuilder formatted) {
    var original = source.slice(tokens.get(0).range().startByte(), end);
    if (original.contains("//")) {
      formatted.append(original);
      return;
    }
    for (int i = 0; i < tokens.size(); ++i) {
      var range = tokens.get(i).range();
      if (i > 0) {
        var previous = tokens.get(i - 1).range();
        var gap = separator(tokens, i);
        formatted.append(gap == null ? source.slice(previous.endByte(), range.startByte()) : gap);
      }
      formatted.append(source.slice(range.startByte(), range.endByte()));
    }
  }

  private static String separator(List<Token> tokens, int rightIndex) {
    var left = tokens.get(rightIndex - 1).kind();
    var right = tokens.get(rightIndex).kind();
    if (left.equals("Minus") && !isBinaryMinus(tokens, rightIndex - 1)) {
      return "";
    }
    if (left.equals("Comma") || operator(tokens, rightIndex - 1) || operator(tokens, rightIndex)) {
      return " ";
    }
    return right.equals("Comma") ? "" : null;
  }

  private static boolean operator(List<Token> tokens, int index) {
    String kind = tokens.get(index).kind();
    return SPACED_OPERATORS.contains(kind) || (kind.equals("Minus") && isBinaryMinus(tokens, index));
  }

  private static boolean isBinaryMinus(List<Token> tokens, int index) {
    return index > 0 && OPERAND_END.contains(tokens.get(index - 1).kind());
  }
}
