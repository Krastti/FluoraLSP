package fluora.lsp;

import java.nio.charset.StandardCharsets;
import java.util.List;

public final class NativeAnalyzerTest {
  public static void main(String[] args) {
    parsesBothModesAndCopiesImports();
    returnsLexerAndParserDiagnostics();
    validatesWholeIdentifiers();
    verifiesFormatting();
    rejectsNullInput();
  }

  private static void parsesBothModesAndCopiesImports() {
    var imports = "using \"каталог/математика😀.flu\"\r\n"
        + "using native \"./absent.so\"\r\n";
    int firstEnd = utf8(imports.substring(0, imports.indexOf('\r'))).length;
    int secondStart = firstEnd + 2 + "using native ".length();
    var expected = List.of(
        new ImportDirective(ImportDirective.Kind.USING, "каталог/математика😀.flu",
            new SourceRange(6, firstEnd)),
        new ImportDirective(ImportDirective.Kind.USING_NATIVE, "./absent.so",
            new SourceRange(secondStart, utf8(imports).length - 2)));
    var main = NativeAnalyzer.analyze(utf8(imports + "print \"я😀\"\r\n"), false);
    check(main.status() == ParseStatus.COMPLETE && main.imports().equals(expected),
        "Main must preserve UTF-8 paths, import order and native markers");
    var library = NativeAnalyzer.analyze(
        utf8(imports + "function square(x) -> x * x end\n"), true);
    check(library.status() == ParseStatus.COMPLETE && library.imports().equals(expected),
        "Library must accept functions and collect imports without loading them");
    check(library.diagnostics().isEmpty() && library.tokens().get(1).equals(
            new Token("String", expected.get(0).literalRange())),
        "Successful parsing must locate the quoted path in UTF-8 bytes");
    check(NativeAnalyzer.analyze(utf8(imports.repeat(256)), true).imports().size() == 512,
        "Large import lists must fit within the JNI local reference frame");
  }

  private static void returnsLexerAndParserDiagnostics() {
    checkDiagnostic(NativeAnalyzer.analyze(utf8("print \"я😀"), false), Diagnostic.Stage.LEXER);
    var parserError = NativeAnalyzer.analyze(utf8("print \"я😀\" +\r\n"), false);
    checkDiagnostic(parserError, Diagnostic.Stage.PARSER);
    check(parserError.tokens().contains(new Token("String", new SourceRange(6, 14))),
        "A parser error must retain tokens from the current snapshot");
    checkDiagnostic(NativeAnalyzer.analyze(utf8("print 1\n"), true), Diagnostic.Stage.PARSER);
    check(NativeAnalyzer.analyze(utf8("print \"я😀\" + 1\r\n"), false).diagnostics().isEmpty(),
        "A fixed snapshot must clear the previous diagnostic");
  }

  private static void checkDiagnostic(AnalysisResult result, Diagnostic.Stage stage) {
    check(result.status() == ParseStatus.FAILED && result.diagnostics().size() == 1,
        "Invalid text must return a failed snapshot and one diagnostic");
    var diagnostic = result.diagnostics().get(0);
    check(diagnostic.stage() == stage && diagnostic.range() == null
            && diagnostic.message().chars().anyMatch(c -> c >= 'А' && c <= 'я'),
        "Diagnostics must preserve the stage and UTF-8 text without inventing a range");
    check(result.imports().isEmpty(), "Failed parses must not publish imports");
  }

  private static void validatesWholeIdentifiers() {
    check(NativeAnalyzer.isValidIdentifier(utf8("_native1")), "Valid identifier was rejected");
    for (var input : List.of("", "native", "две", "a b", " a", "a ", "a\0", "a// comment", "1a")) {
      check(!NativeAnalyzer.isValidIdentifier(utf8(input)), "Invalid identifier accepted: " + input);
    }
  }

  private static void verifiesFormatting() {
    check(preserves("print 1+2\r\n", "  print 1 + 2\r\n"), "Spacing should be accepted");
    check(preserves("print \"я😀\" // comment\n", "  print \"я😀\" // comment\n"),
        "Indentation should preserve the literal and the attached comment");
    check(!preserves("print \"я😀\"\n", "print \"я\"\n"), "Changed literal was accepted");
    check(!preserves("print 1 // a\n", "print 1 // b\n"), "Changed comment was accepted");
    check(!preserves("print 1 // a\nprint 1\n", "print 1\nprint 1 // a\n"),
        "A comment moved to a different line was accepted");
    check(!preserves("print 1\r\n", "print 1\n"), "Changed line endings were accepted");
    check(!preserves("using \"a\"\nusing \"b\"\n", "using \"b\"\nusing \"a\"\n"),
        "Reordered imports were accepted");
    check(!preserves("print 1 +", "print 1 +"), "Invalid source was accepted");
    check(!NativeAnalyzer.preservesStructure(utf8("print 1"), utf8(" print 1"), true),
        "Library formatting must use Library parsing rules");
  }

  private static void rejectsNullInput() {
    expectNull(() -> NativeAnalyzer.analyze(null, false));
    expectNull(() -> NativeAnalyzer.isValidIdentifier(null));
    expectNull(() -> NativeAnalyzer.preservesStructure(utf8(""), null, false));
  }

  private static void expectNull(Runnable call) {
    try {
      call.run();
      throw new AssertionError("Null input was accepted");
    } catch (NullPointerException expected) {
      // JNI должен передать исключение JVM вызывающему коду
    }
  }

  private static boolean preserves(String original, String formatted) {
    return NativeAnalyzer.preservesStructure(utf8(original), utf8(formatted), false);
  }

  private static byte[] utf8(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
