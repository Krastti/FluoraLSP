package fluora.lsp.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

final class JsonRpc {
  private static final Gson JSON = new GsonBuilder()
      .setStrictness(Strictness.STRICT).serializeNulls().create();

  private JsonRpc() {}

  static JsonElement parse(byte[] body) throws CharacterCodingException {
    String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
    JsonElement message = JSON.fromJson(text, JsonElement.class);
    if (message == null) {
      throw new JsonSyntaxException("Missing JSON value");
    }
    validateStrings(message);
    return message;
  }

  // Исключаем одиночные суррогаты из JSON escape-последовательностей до кодирования текста в UTF-8
  private static void validateStrings(JsonElement value) {
    if (value.isJsonObject()) {
      for (var entry : value.getAsJsonObject().entrySet()) {
        validateUnicode(entry.getKey());
        validateStrings(entry.getValue());
      }
    } else if (value.isJsonArray()) {
      value.getAsJsonArray().forEach(JsonRpc::validateStrings);
    } else if (string(value) != null) {
      validateUnicode(value.getAsString());
    }
  }

  private static void validateUnicode(String value) {
    if (value.codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
      throw new JsonSyntaxException("Unpaired surrogate");
    }
  }

  static String serialize(JsonObject value) {
    return JSON.toJson(value);
  }

  // Имена полей остаются на границе протокола. Java records сериализуются как объекты JSON
  static JsonObject object(Object... fields) {
    var result = new JsonObject();
    for (int i = 0; i < fields.length; i += 2) {
      result.add((String) fields[i], JSON.toJsonTree(fields[i + 1]));
    }
    return result;
  }

  static JsonElement field(JsonElement value, String name) {
    return value != null && value.isJsonObject() ? value.getAsJsonObject().get(name) : null;
  }

  static String string(JsonElement value) {
    return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
        ? value.getAsString() : null;
  }

  static String stringField(JsonElement value, String name) {
    return string(field(value, name));
  }

  static Integer integer(JsonElement value) {
    if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
      return null;
    }
    try {
      return Integer.valueOf(value.getAsString());
    } catch (NumberFormatException invalid) {
      return null;
    }
  }

  static JsonObject result(JsonElement id, JsonElement value) {
    return object("jsonrpc", "2.0", "id", id, "result", value);
  }

  static JsonObject error(JsonElement id, int code, String message) {
    return object("jsonrpc", "2.0", "id", id == null ? JsonNull.INSTANCE : id,
        "error", object("code", code, "message", message));
  }

  static JsonObject notification(String method, JsonObject params) {
    return object("jsonrpc", "2.0", "method", method, "params", params);
  }
}
