package fluora.lsp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Вход JNI для синтаксического анализа одного снимка исходника. */
public final class NativeAnalyzer {
  static {
    System.loadLibrary("fluora_lsp_jni");
  }

  private NativeAnalyzer() {}

  /** Возвращает данные разбора UTF-8. Режимы Main и Library задаются false и true. */
  public static native AnalysisResult analyze(byte[] sourceUtf8, boolean library);

  /** Проверяет, занимает ли один токен-идентификатор весь переданный UTF-8. */
  public static native boolean isValidIdentifier(byte[] nameUtf8);

  /** Проверяет сохранность структуры, литералов, комментариев и порядка импортов. */
  public static native boolean preservesStructure(
      byte[] originalUtf8, byte[] formattedUtf8, boolean library);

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
