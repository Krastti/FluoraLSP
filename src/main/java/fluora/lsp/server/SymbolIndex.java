package fluora.lsp.server;

import fluora.lsp.AnalysisResult;
import fluora.lsp.Declaration.Kind;
import fluora.lsp.ImportDirective;
import fluora.lsp.ParseStatus;
import fluora.lsp.SourceRange;
import fluora.lsp.Token;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SymbolIndex {
  private static final Map<String, Integer> BUILTINS = Map.of(
      "readLine", 0, "readNumber", 0, "readText", 1, "writeText", 2);
  private static final int MAX_IMPORTS = 64;
  private static final int MAX_LIBRARY_BYTES = 2 * 1024 * 1024;
  private static final long MAX_IMPORT_BYTES = 8L * 1024 * 1024;

  record Symbol(String name, Kind kind, String uri, SourceRange range, int visibleFrom,
                Scope scope, Integer arity, String signature, boolean unconditional) {}
  record Related(String uri, SourceText source, SourceRange range, String message) {}
  record Problem(String code, String message, SourceRange range, Related related) {}
  private record Use(String name, SourceRange range, Scope scope, boolean call, boolean global,
                     Integer argumentCount) {}
  private record Frame(Scope scope, String kind) {}

  private static final class Scope {
    final Scope parent;
    final int start;
    final Kind owner;
    final Map<String, List<Symbol>> names = new LinkedHashMap<>();
    final Set<String> globalWrites = new HashSet<>();
    int end;

    Scope(Scope parent, int start, int end, Kind owner) {
      this.parent = parent;
      this.start = start;
      this.end = end;
      this.owner = owner;
    }

    void add(Symbol symbol) {
      names.computeIfAbsent(symbol.name(), ignored -> new ArrayList<>()).add(symbol);
    }
  }

  private final Map<Path, Local> libraries = new LinkedHashMap<>();
  private final Set<Path> dependencies = new LinkedHashSet<>();
  private final Set<Path> visiting = new HashSet<>();
  private final Local local;
  private boolean incompleteImports;
  private long importedBytes;

  private SymbolIndex(String uri, SourceText source) {
    local = new Local(uri, source, source.analyze());
  }

  static SymbolIndex build(DocumentStore documents, String uri, SourceText source) {
    var index = new SymbolIndex(uri, source);
    var root = canonicalPath(uri);
    if (root != null) {
      index.visiting.add(root);
    }
    index.collectImports(documents, index.local, root);
    return index;
  }

  boolean dependsOn(String uri) {
    var path = canonicalPath(uri);
    return path != null && dependencies.contains(path);
  }

  List<Symbol> visibleAt(int position) {
    Scope scope = local.scopeAt(position);
    var values = new LinkedHashMap<String, Symbol>();
    for (Scope here = scope; here != null; here = here.parent) {
      if (here.owner == Kind.STRUCT) {
        continue;
      }
      boolean allowLateGlobals = here == local.root && scope != here && inFunction(scope);
      for (var entry : here.names.entrySet()) {
        var symbol = visible(entry.getValue(), position, allowLateGlobals);
        if (symbol != null) {
          values.putIfAbsent(entry.getKey(), symbol);
        }
      }
    }
    for (var library : libraries.values()) {
      for (var entry : library.root.names.entrySet()) {
        var symbol = visible(entry.getValue(), Integer.MAX_VALUE, true);
        if (symbol != null) {
          values.putIfAbsent(entry.getKey(), symbol);
        }
      }
    }
    BUILTINS.keySet().stream().filter(name -> !name.equals("writeText")).sorted().forEach(name ->
        values.putIfAbsent(name, new Symbol(name, Kind.FUNCTION, local.uri, new SourceRange(0, 0), 0,
            local.root, BUILTINS.get(name), null, true)));
    return List.copyOf(values.values());
  }

  // Поддерживаем только прямой вызов локального конструктора, не вычисляя выражения и потоки значений
  List<String> fieldsOf(String name, int position) {
    var scope = local.scopeAt(position);
    var binding = resolve(new Use(name, new SourceRange(position, position), scope, false, false, null));
    if (binding == null || !binding.uri().equals(local.uri) || !binding.unconditional()
        || binding.visibleFrom() > position || local.conditionalWrites
            .getOrDefault(binding.scope(), Set.of()).contains(name)) {
      return List.of();
    }
    if (binding.kind() == Kind.VARIABLE && binding.scope() == local.root
        && (inFunction(scope) || local.possibleGlobalWrites.contains(name))) {
      return List.of();
    }
    var constructor = local.constructors.get(binding.range().startByte());
    if (constructor == null || incompleteImports || callableCount(constructor) != 1) {
      return List.of();
    }
    var target = preceding(local.root.names.get(constructor.name()), constructor.range().startByte(), false, true);
    var fields = target == null ? null : local.structFields.get(target.range().startByte());
    if (fields == null || fields.end == local.source.byteLength()
        || fields.end >= constructor.range().startByte()) {
      return List.of();
    }
    return List.copyOf(fields.names.keySet());
  }

  Symbol declarationAt(SourceRange range) {
    return local.declarations.get(range.startByte());
  }

  List<Problem> problems() {
    var output = new ArrayList<>(local.problems);
    for (var declaration : local.root.names.values()) {
      for (var symbol : declaration) {
        if (!isCallable(symbol)) {
          continue;
        }
        var previous = imported(symbol.name(), true);
        if (previous != null) {
          output.add(new Problem("duplicate-declaration", "Имя уже объявлено: " + symbol.name(),
              symbol.range(), related(previous, "Предыдущее объявление")));
        } else if (BUILTINS.containsKey(symbol.name())) {
          output.add(new Problem("duplicate-declaration", "Имя занято встроенной функцией: " + symbol.name(),
              symbol.range(), null));
        }
      }
    }
    for (var use : local.uses) {
      var resolved = resolve(use);
      if (resolved == null) {
        if (use.call() && BUILTINS.containsKey(use.name())) {
          arity(output, use, BUILTINS.get(use.name()), null);
        } else if (!incompleteImports && local.analysis.status() == ParseStatus.COMPLETE) {
          output.add(new Problem("unknown-name", "Неизвестное имя: " + use.name(), use.range(), null));
        }
      } else if (use.call() && resolved.arity() != null && resolved.kind() == Kind.FUNCTION
          && callableCount(use) == 1) {
        arity(output, use, resolved.arity(), related(resolved, "Объявление функции"));
      }
    }
    output.sort(Comparator.comparingInt(problem -> problem.range().startByte()));
    return output;
  }

  private int callableCount(Use use) {
    int count = 0;
    for (var library : libraries.values()) {
      for (var candidate : library.root.names.getOrDefault(use.name(), List.of())) {
        if (isCallable(candidate)) {
          ++count;
        }
      }
    }
    for (var candidate : local.root.names.getOrDefault(use.name(), List.of())) {
      if (isCallable(candidate)
          && (inFunction(use.scope()) || candidate.visibleFrom() <= use.range().startByte())) {
        ++count;
      }
    }
    return count + (BUILTINS.containsKey(use.name()) ? 1 : 0);
  }

  private static void arity(List<Problem> output, Use use, int arity, Related related) {
    if (use.argumentCount() != null && use.argumentCount() != arity) {
      output.add(new Problem("wrong-argument-count",
          "Функция " + use.name() + " ожидает " + arity + " арг., передано " + use.argumentCount(),
          use.range(), related));
    }
  }

  private Related related(Symbol symbol, String message) {
    if (symbol.uri().equals(local.uri)) {
      return new Related(local.uri, local.source, symbol.range(), message);
    }
    for (var library : libraries.values()) {
      if (library.uri.equals(symbol.uri())) {
        return new Related(library.uri, library.source, symbol.range(), message);
      }
    }
    return null;
  }

  private Symbol resolve(Use use) {
    Scope here = use.call() || use.global() ? local.root : use.scope();
    for (; here != null; here = here.parent) {
      boolean allowLateGlobals = here == local.root && inFunction(use.scope());
      var symbol = preceding(here.names.get(use.name()), use.range().startByte(), allowLateGlobals, use.call());
      if (symbol != null) {
        return symbol;
      }
    }
    return imported(use.name(), use.call());
  }

  private Symbol imported(String name, boolean callable) {
    Symbol symbol = null;
    for (var library : libraries.values()) {
      var next = preceding(library.root.names.get(name), Integer.MAX_VALUE, true, callable);
      if (next != null) {
        symbol = next;
      }
    }
    return symbol;
  }

  private static boolean inFunction(Scope scope) {
    for (Scope here = scope; here != null; here = here.parent) {
      if (here.owner == Kind.FUNCTION) {
        return true;
      }
    }
    return false;
  }

  private static Symbol preceding(List<Symbol> symbols, int position, boolean allowLate, boolean callable) {
    if (symbols == null) {
      return null;
    }
    Symbol answer = null;
    for (var symbol : symbols) {
      if ((allowLate || symbol.visibleFrom() <= position) && isCallable(symbol) == callable) {
        answer = symbol;
      }
    }
    return answer;
  }

  private static boolean isCallable(Symbol symbol) {
    return symbol.kind() == Kind.FUNCTION || symbol.kind() == Kind.STRUCT;
  }

  private static Symbol visible(List<Symbol> group, int position, boolean allowLate) {
    var value = preceding(group, position, allowLate, false);
    return value == null ? preceding(group, position, allowLate, true) : value;
  }

  private void collectImports(DocumentStore documents, Local from, Path sourcePath) {
    for (var directive : from.analysis.imports()) {
      if (directive.kind() == ImportDirective.Kind.USING_NATIVE) {
        // Нативный модуль не загружаем: его экспорт до исполнения неизвестен
        incompleteImports = true;
        continue;
      }
      Path target = resolveImport(sourcePath, directive.path());
      if (target == null) {
        incompleteImports = true;
        continue;
      }
      if (!dependencies.contains(target) && dependencies.size() >= MAX_IMPORTS) {
        incompleteImports = true;
        break;
      }
      dependencies.add(target);
      if (visiting.contains(target)) {
        incompleteImports = true;
        continue;
      }
      if (libraries.containsKey(target)) {
        continue;
      }
      try {
        var open = documents.getFile(target);
        var source = open == null ? readLibrary(target, MAX_IMPORT_BYTES - importedBytes) : open.source();
        if (source == null || source.byteLength() > MAX_IMPORT_BYTES - importedBytes) {
          incompleteImports = true;
          continue;
        }
        importedBytes += source.byteLength();
        var library = new Local(open == null ? target.toUri().toASCIIString() : open.uri(),
            source, source.analyzeLibrary());
        incompleteImports |= library.analysis.status() != ParseStatus.COMPLETE;
        visiting.add(target);
        collectImports(documents, library, target);
        visiting.remove(target);
        libraries.put(target, library);
      } catch (IOException | SecurityException invalid) {
        incompleteImports = true;
      }
    }
  }

  private static SourceText readLibrary(Path path, long budget) throws IOException {
    if (budget <= 0 || !Files.isRegularFile(path)) {
      return null;
    }
    int allowed = (int) Math.min(budget, MAX_LIBRARY_BYTES);
    try (var input = Files.newInputStream(path)) {
      byte[] content = input.readNBytes(allowed + 1);
      if (content.length > allowed) {
        return null;
      }
      var text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(content));
      return new SourceText(text.toString(), true);
    }
  }

  static Path canonicalPath(String uri) {
    try {
      return canonical(Path.of(URI.create(uri)));
    } catch (IllegalArgumentException | FileSystemNotFoundException | SecurityException invalid) {
      return null;
    }
  }

  static Path resolveImport(Path source, String relative) {
    try {
      Path path = Path.of(relative);
      if (path.isAbsolute()) {
        return canonical(path);
      }
      return source == null ? null : canonical(source.resolveSibling(path));
    } catch (IllegalArgumentException | SecurityException invalid) {
      return null;
    }
  }

  private static Path canonical(Path path) {
    try {
      return path.toRealPath();
    } catch (IOException missing) {
      // Так новый файл, открытый без записи на диск, тоже находит свой буфер
      return path.toAbsolutePath().normalize();
    }
  }

  private static final class Local {
    final String uri;
    final SourceText source;
    final AnalysisResult analysis;
    final Scope root;
    final List<Scope> scopes = new ArrayList<>();
    final Map<Integer, Symbol> declarations = new HashMap<>();
    final List<Use> uses = new ArrayList<>();
    final List<Problem> problems = new ArrayList<>();
    final Map<Integer, Scope> structFields = new HashMap<>();
    final Map<Integer, Use> constructors = new HashMap<>();
    final Map<Scope, Set<String>> conditionalWrites = new HashMap<>();
    final Set<String> possibleGlobalWrites = new HashSet<>();

    Local(String uri, SourceText source, AnalysisResult analysis) {
      this.uri = uri;
      this.source = source;
      this.analysis = analysis;
      root = new Scope(null, 0, source.byteLength(), null);
      scopes.add(root);
      // Индексируем только независимо проверенные ядром области, не пытаясь распознать повреждённый код
      var regions = analysis.status() == ParseStatus.COMPLETE
          ? List.of(new SourceRange(0, source.byteLength())) : analysis.validRegions();
      var tokens = analysis.tokens();
      for (int i = 0; i + 1 < tokens.size(); ++i) {
        if (kind(tokens, i).equals("Global") && kind(tokens, i + 1).equals("Identifier")) {
          possibleGlobalWrites.add(text(tokens.get(i + 1)));
        }
      }
      var verified = new ArrayList<Token>();
      int first = 0;
      for (var region : regions) {
        while (first < tokens.size() && tokens.get(first).range().startByte() < region.startByte()) {
          ++first;
        }
        int end = first;
        while (end < tokens.size() && tokens.get(end).range().startByte() < region.endByte()
            && tokens.get(end).range().endByte() <= region.endByte()) {
          ++end;
        }
        verified.addAll(tokens.subList(first, end));
        first = end;
      }
      // Допустимые участки восстановленного блока могут быть разделены ошибочной строкой
      scan(verified, source.byteLength());
    }

    Scope scopeAt(int position) {
      for (int i = scopes.size() - 1; i > 0; --i) {
        var scope = scopes.get(i);
        if (scope.start <= position && position < scope.end) {
          return scope;
        }
      }
      return root;
    }

    private void scan(List<Token> tokens, int end) {
      var stack = new ArrayDeque<Frame>();
      stack.push(new Frame(root, ""));
      int first = 0;
      // Токены валидного кода используются только для привязки имён к диапазонам и областям
      for (int i = 0; i <= tokens.size(); ++i) {
        if (i == tokens.size() || kind(tokens, i).equals("Newline")) {
          int boundary = i == tokens.size() ? end : tokens.get(i).range().startByte();
          int next = i == tokens.size() ? end : tokens.get(i).range().endByte();
          scanLine(tokens.subList(first, i), boundary, next, stack);
          first = i + 1;
        }
      }
    }

    private void scanLine(List<Token> line, int boundary, int next, ArrayDeque<Frame> stack) {
      if (line.isEmpty()) {
        return;
      }
      Scope scope = stack.peek().scope();
      String initial = kind(line, 0);
      if (initial.equals("Using")) {
        return;
      }
      if (initial.equals("End")) {
        closeScope(stack, line.get(0).range().startByte());
        return;
      }
      if (initial.equals("Function") && kind(line, 1).equals("Identifier")) {
        int right = indexOf(line, "RightParen", 2);
        int arrow = indexOf(line, "Arrow", right + 1);
        if (right < 0 || arrow < 0) {
          return;
        }
        var body = new Scope(scope, line.get(arrow).range().endByte(), source.byteLength(), Kind.FUNCTION);
        scopes.add(body);
        int count = 0;
        for (int i = 3; i < right; ++i) {
          if (kind(line, i).equals("Identifier")) {
            define(body, line.get(i), Kind.PARAMETER, body.start, null, null);
            ++count;
          }
        }
        var signature = source.slice(line.get(0).range().startByte(), line.get(right).range().endByte());
        define(scope, line.get(1), Kind.FUNCTION, line.get(0).range().startByte(), count, signature);
        if (kind(line, line.size() - 1).equals("End")) {
          body.end = line.get(line.size() - 1).range().startByte();
          indexUses(line, arrow + 1, line.size() - 1, body);
        } else {
          stack.push(new Frame(body, initial));
        }
        return;
      }
      if (initial.equals("Struct") && kind(line, 1).equals("Identifier")) {
        define(scope, line.get(1), Kind.STRUCT, boundary, null, null);
        var fields = new Scope(scope, next, source.byteLength(), Kind.STRUCT);
        structFields.put(line.get(1).range().startByte(), fields);
        scopes.add(fields);
        stack.push(new Frame(fields, initial));
        return;
      }
      if (stack.peek().kind().equals("Struct")) {
        if (initial.equals("Identifier")) {
          define(scope, line.get(0), Kind.FIELD, boundary, null, null);
          // Значения по умолчанию вычисляются в окружении места вызова конструктора
        }
        return;
      }
      if (initial.equals("For") && kind(line, 1).equals("Identifier")) {
        indexUses(line, 2, line.size(), scope);
        var loop = new Scope(scope, next, source.byteLength(), Kind.LOOP_VARIABLE);
        scopes.add(loop);
        define(loop, line.get(1), Kind.LOOP_VARIABLE, next, null, null);
        stack.push(new Frame(loop, initial));
        return;
      }
      if (initial.equals("When") || initial.equals("Repeat")) {
        indexUses(line, 1, line.size(), scope);
        stack.push(new Frame(scope, initial));
        return;
      }
      boolean unconditional = stack.stream().noneMatch(frame ->
          frame.kind().equals("When") || frame.kind().equals("Repeat") || frame.kind().equals("For"));
      if (initial.equals("Global") && kind(line, 1).equals("Identifier")) {
        var token = line.get(1);
        var name = text(token);
        uses.add(new Use(name, token.range(), scope, false, true, null));
        // Привязка живёт в кадре функции, а не в области счётчика for
        for (var here = scope; here != null; here = here.parent) {
          if (here.owner == Kind.FUNCTION) {
            if (unconditional) {
              here.globalWrites.add(name);
            }
            break;
          }
        }
        return;
      }
      int start = 0;
      if ((initial.equals("Remember") || initial.equals("Const")) && kind(line, 1).equals("Identifier")
          && (kind(line, 2).equals("Equals") || kind(line, 2).equals("LeftBracket"))) {
        Token token = line.get(1);
        String name = text(token);
        Scope owner = declarationOwner(scope, name);
        if (owner == null && !initial.equals("Const")) {
          // remember с global меняет существующую переменную, но не создаёт новое глобальное имя
          uses.add(new Use(name, token.range(), scope, false, true, null));
        } else if (owner != null) {
          define(owner, token, initial.equals("Const") ? Kind.CONSTANT : Kind.VARIABLE,
              boundary, null, null, unconditional);
          if (!unconditional) {
            conditionalWrites.computeIfAbsent(owner, ignored -> new HashSet<>()).add(name);
          } else if (isDirectConstructor(line)) {
            var callable = line.get(3);
            constructors.put(token.range().startByte(), new Use(text(callable), callable.range(),
                scope, true, false, null));
          }
        } else {
          problems.add(new Problem("duplicate-declaration", "Имя уже связано через global: " + name,
              token.range(), null));
        }
        start = 2;
      }
      indexUses(line, start, line.size(), scope);
    }

    private static Scope declarationOwner(Scope scope, String name) {
      Scope current = scope;
      while (current.parent != null) {
        if (current.owner == Kind.FUNCTION) {
          return current.globalWrites.contains(name) ? null : current;
        }
        if (current.owner == Kind.LOOP_VARIABLE && current.names.containsKey(name)) {
          return current;
        }
        current = current.parent;
      }
      return current;
    }

    private void closeScope(ArrayDeque<Frame> stack, int end) {
      if (stack.size() > 1) {
        Scope scope = stack.pop().scope();
        if (stack.peek().scope() != scope) {
          scope.end = end;
        }
      }
    }

    private void define(Scope scope, Token token, Kind kind, int visibleFrom, Integer arity, String signature) {
      define(scope, token, kind, visibleFrom, arity, signature, true);
    }

    private void define(Scope scope, Token token, Kind kind, int visibleFrom, Integer arity,
                        String signature, boolean unconditional) {
      var name = text(token);
      var symbol = new Symbol(name, kind, uri, token.range(), visibleFrom, scope, arity, signature, unconditional);
      var prior = scope.names.getOrDefault(name, List.of());
      boolean rejected = false;
      for (var previous : prior) {
        if ((isCallable(symbol) && isCallable(previous)) || kind == Kind.FIELD || kind == Kind.PARAMETER
            || (kind == Kind.CONSTANT && unconditional && previous.unconditional() && !isCallable(previous))) {
          problems.add(new Problem("duplicate-declaration", "Имя уже объявлено: " + name,
              symbol.range(), new Related(uri, source, previous.range(), "Предыдущее объявление")));
          rejected = true;
          break;
        }
      }
      declarations.put(token.range().startByte(), symbol);
      if (!rejected || isCallable(symbol)) {
        scope.add(symbol);
      }
    }

    private void indexUses(List<Token> tokens, int start, int end, Scope scope) {
      // Скобки уже подтверждены ядром; стек считает только диапазоны и число аргументов
      var callArguments = new HashMap<Integer, Integer>();
      var delimiters = new ArrayDeque<int[]>();
      for (int i = start; i < end; ++i) {
        switch (kind(tokens, i)) {
          case "LeftParen", "LeftBracket", "LeftBrace" -> delimiters.push(new int[]{i, 0});
          case "Comma" -> {
            if (!delimiters.isEmpty()) {
              ++delimiters.peek()[1];
            }
          }
          case "RightParen", "RightBracket", "RightBrace" -> {
            if (!delimiters.isEmpty()) {
              int[] group = delimiters.pop();
              if (kind(tokens, group[0]).equals("LeftParen")) {
                callArguments.put(group[0], i == group[0] + 1 ? 0 : group[1] + 1);
              }
            }
          }
          default -> {}
        }
      }
      for (int i = start; i < end; ++i) {
        if (kind(tokens, i).equals("Identifier") && !kind(tokens, i - 1).equals("Dot")) {
          var token = tokens.get(i);
          boolean call = kind(tokens, i + 1).equals("LeftParen");
          uses.add(new Use(text(token), token.range(), scope, call, false, callArguments.get(i + 1)));
        }
      }
    }

    private String text(Token token) {
      return source.slice(token.range().startByte(), token.range().endByte());
    }
  }

  private static boolean isDirectConstructor(List<Token> line) {
    if (!kind(line, 2).equals("Equals") || !kind(line, 3).equals("Identifier")
        || !kind(line, 4).equals("LeftParen")) {
      return false;
    }
    int depth = 0;
    for (int i = 4; i < line.size(); ++i) {
      if (kind(line, i).equals("LeftParen")) {
        ++depth;
      } else if (kind(line, i).equals("RightParen") && --depth == 0) {
        return i == line.size() - 1;
      }
    }
    return false;
  }

  private static int indexOf(List<Token> tokens, String value, int start) {
    for (int i = Math.max(start, 0); i < tokens.size(); ++i) {
      if (kind(tokens, i).equals(value)) {
        return i;
      }
    }
    return -1;
  }

  private static String kind(List<Token> tokens, int index) {
    return index >= 0 && index < tokens.size() ? tokens.get(index).kind() : "";
  }
}
