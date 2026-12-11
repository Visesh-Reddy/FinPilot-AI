import java.io.IOException;
import java.util.regex.Pattern;

final class JsonString {
    private JsonString() {}

    static String quote(String value) {
        var result = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                default -> result.append(ch < 32 ? String.format("\\u%04x", (int) ch) : String.valueOf(ch));
            }
        }
        return result.append('"').toString();
    }

    static String field(String document, String key) throws IOException {
        var pattern = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        var matcher = pattern.matcher(document);
        if (!matcher.find()) throw new IOException("Missing JSON string: " + key);
        String value = matcher.group(1);
        var result = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch != '\\') {
                result.append(ch);
                continue;
            }
            switch (value.charAt(++index)) {
                case '"', '\\', '/' -> result.append(value.charAt(index));
                case 'n' -> result.append('\n');
                case 'r' -> result.append('\r');
                case 't' -> result.append('\t');
                case 'b' -> result.append('\b');
                case 'f' -> result.append('\f');
                case 'u' -> {
                    if (index + 4 >= value.length()) throw new IOException("Truncated Unicode escape");
                    result.append((char) Integer.parseInt(value.substring(index + 1, index + 5), 16));
                    index += 4;
                }
                default -> throw new IOException("Invalid JSON escape");
            }
        }
        return result.toString();
    }
}

