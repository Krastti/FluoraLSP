#include "fluora_lsp_NativeAnalyzer.h"

#include "fluora/lexer/lexer.h"
#include "fluora/parser/parser.h"

#include <algorithm>
#include <cstddef>
#include <limits>
#include <new>
#include <stdexcept>
#include <string>
#include <string_view>

namespace {

struct PendingJavaException {};

void checkJavaException(JNIEnv* env) {
  if (env->ExceptionCheck()) {
    throw PendingJavaException{};
  }
}

void raiseJavaException(JNIEnv* env, const char* type, const char* message) {
  if (auto exceptionClass = env->FindClass(type)) {
    env->ThrowNew(exceptionClass, message);
  }
}

// Исключение JVM уже установлено, а сбои C++ переводим в исключения Java
void reportNativeException(JNIEnv* env) {
  try {
    throw;
  } catch (const PendingJavaException&) {
  } catch (const std::bad_alloc&) {
    raiseJavaException(env, "java/lang/OutOfMemoryError", "FluoraCore allocation failed");
  } catch (...) {
    raiseJavaException(env, "java/lang/IllegalStateException", "FluoraCore analysis failed");
  }
}

std::string readSource(JNIEnv* env, jbyteArray bytes, const char* parameter) {
  if (bytes == nullptr) {
    raiseJavaException(env, "java/lang/NullPointerException", parameter);
    throw PendingJavaException{};
  }
  const auto size = env->GetArrayLength(bytes);
  std::string source(static_cast<std::size_t>(size), '\0');
  if (size != 0) {
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(source.data()));
    checkJavaException(env);
  }
  return source;
}

jbyteArray copyBytes(JNIEnv* env, std::string_view value) {
  if (value.size() > static_cast<std::size_t>(std::numeric_limits<jsize>::max())) {
    throw std::length_error("JNI byte array size overflow");
  }
  const auto size = static_cast<jsize>(value.size());
  const auto bytes = env->NewByteArray(size);
  checkJavaException(env);
  if (size != 0) {
    env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte*>(value.data()));
    checkJavaException(env);
  }
  return bytes;
}

const char* tokenKind(TokenType type) {
#define FLUORA_TOKEN_KIND(name) case TokenType::name: return #name
  switch (type) {
    FLUORA_TOKEN_KIND(Remember);
    FLUORA_TOKEN_KIND(Const);
    FLUORA_TOKEN_KIND(Global);
    FLUORA_TOKEN_KIND(Print);
    FLUORA_TOKEN_KIND(Identifier);
    FLUORA_TOKEN_KIND(Number);
    FLUORA_TOKEN_KIND(String);
    FLUORA_TOKEN_KIND(Plus);
    FLUORA_TOKEN_KIND(Minus);
    FLUORA_TOKEN_KIND(Star);
    FLUORA_TOKEN_KIND(Slash);
    FLUORA_TOKEN_KIND(Percent);
    FLUORA_TOKEN_KIND(Equals);
    FLUORA_TOKEN_KIND(EqualEqual);
    FLUORA_TOKEN_KIND(BangEqual);
    FLUORA_TOKEN_KIND(Less);
    FLUORA_TOKEN_KIND(LessEqual);
    FLUORA_TOKEN_KIND(Greater);
    FLUORA_TOKEN_KIND(GreaterEqual);
    FLUORA_TOKEN_KIND(LeftBracket);
    FLUORA_TOKEN_KIND(RightBracket);
    FLUORA_TOKEN_KIND(LeftBrace);
    FLUORA_TOKEN_KIND(RightBrace);
    FLUORA_TOKEN_KIND(LeftParen);
    FLUORA_TOKEN_KIND(RightParen);
    FLUORA_TOKEN_KIND(Newline);
    FLUORA_TOKEN_KIND(EndOfFile);
    FLUORA_TOKEN_KIND(When);
    FLUORA_TOKEN_KIND(Otherwise);
    FLUORA_TOKEN_KIND(Repeat);
    FLUORA_TOKEN_KIND(While);
    FLUORA_TOKEN_KIND(End);
    FLUORA_TOKEN_KIND(For);
    FLUORA_TOKEN_KIND(In);
    FLUORA_TOKEN_KIND(Range);
    FLUORA_TOKEN_KIND(Function);
    FLUORA_TOKEN_KIND(Arrow);
    FLUORA_TOKEN_KIND(Comma);
    FLUORA_TOKEN_KIND(Return);
    FLUORA_TOKEN_KIND(Increment);
    FLUORA_TOKEN_KIND(Decrement);
    FLUORA_TOKEN_KIND(PlusEquals);
    FLUORA_TOKEN_KIND(MinusEquals);
    FLUORA_TOKEN_KIND(Using);
    FLUORA_TOKEN_KIND(Native);
    FLUORA_TOKEN_KIND(Break);
    FLUORA_TOKEN_KIND(Continue);
    FLUORA_TOKEN_KIND(Struct);
    FLUORA_TOKEN_KIND(Dot);
  }
#undef FLUORA_TOKEN_KIND
  throw std::logic_error("Unknown Fluora token kind");
}

// Сопоставляем лексемы последовательно. Пропуски допустимы только для отступов и комментариев
Array<jint> tokenRanges(std::string_view source, const Array<Token>& tokens) {
  Array<jint> ranges;
  std::size_t offset = 0;
  for (const auto& token : tokens) {
    while (offset < source.size()) {
      if (source[offset] == ' ' || source[offset] == '\t') {
        ++offset;
      } else if (source.substr(offset).starts_with("//")) {
        const auto end = source.find_first_of("\r\n", offset + 2);
        offset = std::min(end, source.size());
      } else {
        break;
      }
    }
    if (!source.substr(offset).starts_with(token.lexeme) ||
        (token.type == TokenType::EndOfFile && offset != source.size())) {
      return {};
    }
    ranges.push_back(static_cast<jint>(offset));
    offset += token.lexeme.size();
    ranges.push_back(static_cast<jint>(offset));
  }
  return ranges;
}

// Списки, строки и records создаёт Java из сырых данных одного разбора
jobject makeResult(JNIEnv* env, jclass analyzerClass, const Parser::ParsedFile* parsed,
                   const char* message, bool lexerError, std::string_view source,
                   const Array<Token>& tokens) {
  const auto factory = env->GetStaticMethodID(analyzerClass, "createResult",
      "([BZ[[B[Z[Ljava/lang/String;[I)Lfluora/lsp/AnalysisResult;");
  checkJavaException(env);

  jbyteArray error = nullptr;
  jobjectArray paths = nullptr;
  jbooleanArray nativeImports = nullptr;
  if (message) {
    error = copyBytes(env, message);
  } else {
    const auto byteArrayClass = env->FindClass("[B");
    checkJavaException(env);
    const auto count = static_cast<jsize>(parsed->imports.size());
    paths = env->NewObjectArray(count, byteArrayClass, nullptr);
    checkJavaException(env);
    nativeImports = env->NewBooleanArray(count);
    checkJavaException(env);
    for (jsize i = 0; i < count; ++i) {
      const auto index = static_cast<std::size_t>(i);
      const auto path = copyBytes(env, parsed->imports[index]);
      env->SetObjectArrayElement(paths, i, path);
      checkJavaException(env);
      env->DeleteLocalRef(path);

      const auto isNative = static_cast<jboolean>(parsed->nativeImports[index]);
      env->SetBooleanArrayRegion(nativeImports, i, 1, &isNative);
      checkJavaException(env);
    }
  }

  const auto ranges = tokenRanges(source, tokens);
  if (ranges.size() > static_cast<std::size_t>(std::numeric_limits<jsize>::max())) {
    throw std::length_error("JNI token range array size overflow");
  }
  const auto stringClass = env->FindClass("java/lang/String");
  checkJavaException(env);
  const auto rangeCount = static_cast<jsize>(ranges.size());
  const auto kinds = env->NewObjectArray(rangeCount / 2, stringClass, nullptr);
  checkJavaException(env);
  const auto offsets = env->NewIntArray(rangeCount);
  checkJavaException(env);
  if (rangeCount != 0) {
    env->SetIntArrayRegion(offsets, 0, rangeCount, &ranges[0]);
    checkJavaException(env);
  }
  for (jsize i = 0; i < rangeCount / 2; ++i) {
    const auto kind = env->NewStringUTF(tokenKind(tokens[static_cast<std::size_t>(i)].type));
    checkJavaException(env);
    env->SetObjectArrayElement(kinds, i, kind);
    checkJavaException(env);
    env->DeleteLocalRef(kind);
  }
  const jvalue args[] = {
    {.l = error}, {.z = static_cast<jboolean>(lexerError)}, {.l = paths}, {.l = nativeImports},
    {.l = kinds}, {.l = offsets}
  };
  const auto snapshot = env->CallStaticObjectMethodA(analyzerClass, factory, args);
  checkJavaException(env);
  return snapshot;
}

// Строгий разбор сообщает первую ошибку без позиции. Токены и AST живут только в этом вызове
jobject analyze(JNIEnv* env, jclass analyzerClass, const std::string& source, Parser::SourceKind kind) {
  Array<Token> tokens;
  bool lexerStage = true;
  try {
    tokens = Lexer::tokenize(source);
    lexerStage = false;
    const auto parsed = Parser::parseFile(tokens, kind);
    return makeResult(env, analyzerClass, &parsed, nullptr, false, source, tokens);
  } catch (const std::invalid_argument& error) {
    return makeResult(env, analyzerClass, nullptr, error.what(), lexerStage, source, tokens);
  }
}

std::string_view withoutIndent(std::string_view line) {
  line.remove_prefix(std::min(line.find_first_not_of(" \t"), line.size()));
  return line;
}

// Лексер пропускает комментарии. На строках с возможным комментарием разрешены только отступы
bool preservesCommentLines(std::string_view original, std::string_view formatted) {
  while (!original.empty() || !formatted.empty()) {
    const auto oldLine = original.substr(0, original.find('\n'));
    const auto newLine = formatted.substr(0, formatted.find('\n'));
    if ((oldLine.find("//") != std::string_view::npos ||
         newLine.find("//") != std::string_view::npos) &&
        withoutIndent(oldLine) != withoutIndent(newLine)) {
      return false;
    }
    original.remove_prefix(std::min(oldLine.size() + 1, original.size()));
    formatted.remove_prefix(std::min(newLine.size() + 1, formatted.size()));
  }
  return true;
}

bool preservesStructure(const std::string& original, const std::string& formatted,
                        Parser::SourceKind kind) {
  try {
    const auto before = Lexer::tokenize(original);
    const auto after = Lexer::tokenize(formatted);
    if (before.size() != after.size()) {
      return false;
    }
    for (std::size_t i = 0; i < before.size(); ++i) {
      if (before[i].type != after[i].type || before[i].lexeme != after[i].lexeme) {
        return false;
      }
    }

    // Одинаковая последовательность токенов даёт одно дерево строгого разбора
    Parser::parseFile(before, kind);
    return preservesCommentLines(original, formatted);
  } catch (const std::invalid_argument&) {
    return false;
  }
}

}

JNIEXPORT jobject JNICALL Java_fluora_lsp_NativeAnalyzer_analyze(
    JNIEnv* env, jclass analyzerClass, jbyteArray sourceUtf8, jboolean library) {
  try {
    const auto source = readSource(env, sourceUtf8, "sourceUtf8");
    const auto kind = library ? Parser::SourceKind::Library : Parser::SourceKind::Main;
    return analyze(env, analyzerClass, source, kind);
  } catch (...) {
    reportNativeException(env);
    return nullptr;
  }
}

JNIEXPORT jboolean JNICALL Java_fluora_lsp_NativeAnalyzer_isValidIdentifier(
    JNIEnv* env, jclass, jbyteArray nameUtf8) {
  try {
    const auto name = readSource(env, nameUtf8, "nameUtf8");
    const auto tokens = Lexer::tokenize(name);
    return tokens.size() == 2 && tokens[0].type == TokenType::Identifier &&
        tokens[0].lexeme == name && tokens[1].type == TokenType::EndOfFile;
  } catch (const std::invalid_argument&) {
    return JNI_FALSE;
  } catch (...) {
    reportNativeException(env);
    return JNI_FALSE;
  }
}

JNIEXPORT jboolean JNICALL Java_fluora_lsp_NativeAnalyzer_preservesStructure(
    JNIEnv* env, jclass, jbyteArray originalUtf8, jbyteArray formattedUtf8, jboolean library) {
  try {
    const auto original = readSource(env, originalUtf8, "originalUtf8");
    const auto formatted = readSource(env, formattedUtf8, "formattedUtf8");
    const auto kind = library ? Parser::SourceKind::Library : Parser::SourceKind::Main;
    return preservesStructure(original, formatted, kind);
  } catch (...) {
    reportNativeException(env);
    return JNI_FALSE;
  }
}
