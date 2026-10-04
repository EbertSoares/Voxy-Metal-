package me.cortex.voxy.client.core.gpu;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the effective compute workgroup size from GLSL before it is translated to MSL. */
public final class ComputeLocalSizeParser {
    private static final Pattern LAYOUT = Pattern.compile(
            "layout\\s*\\(([^)]*\\blocal_size_x\\b[^)]*)\\)\\s*in\\s*;");
    private static final int MAX_MACRO_DEPTH = 32;

    private ComputeLocalSizeParser() {}

    public record LocalSize(int x, int y, int z) {}

    public static LocalSize parse(String glsl, Map<String, String> defines, String label) {
        if (glsl == null) {
            throw new IllegalArgumentException("ComputeLocalSizeParser[" + label + "]: null GLSL");
        }
        Matcher matcher = LAYOUT.matcher(glsl);
        if (!matcher.find()) {
            throw new IllegalStateException("ComputeLocalSizeParser[" + label
                    + "]: missing layout(local_size_x=...) declaration");
        }

        int x = -1;
        int y = 1;
        int z = 1;
        for (String part : matcher.group(1).split(",")) {
            int equals = part.indexOf('=');
            if (equals < 0) continue;
            String key = part.substring(0, equals).trim();
            String expression = part.substring(equals + 1).trim();
            switch (key) {
                case "local_size_x" -> x = evaluate(expression, defines, glsl, label, 0);
                case "local_size_y" -> y = evaluate(expression, defines, glsl, label, 0);
                case "local_size_z" -> z = evaluate(expression, defines, glsl, label, 0);
                default -> { }
            }
        }
        if (x < 1 || y < 1 || z < 1) {
            throw new IllegalStateException("ComputeLocalSizeParser[" + label
                    + "]: invalid local size " + x + "x" + y + "x" + z);
        }
        return new LocalSize(x, y, z);
    }

    private static int evaluate(String expression, Map<String, String> defines,
                                String glsl, String label, int depth) {
        if (depth > MAX_MACRO_DEPTH) {
            throw new IllegalStateException("ComputeLocalSizeParser[" + label
                    + "]: macro expansion is cyclic or too deep: " + expression);
        }
        return new ExpressionParser(expression, defines, glsl, label, depth).parseFull();
    }

    /** Integer expression subset sufficient for GLSL local-size declarations. */
    private static final class ExpressionParser {
        private final String source;
        private final Map<String, String> defines;
        private final String glsl;
        private final String label;
        private final int depth;
        private int position;

        private ExpressionParser(String source, Map<String, String> defines,
                                 String glsl, String label, int depth) {
            this.source = source;
            this.defines = defines;
            this.glsl = glsl;
            this.label = label;
            this.depth = depth;
        }

        private int parseFull() {
            int value = parseShift();
            skipWhitespace();
            if (this.position != this.source.length()) {
                throw failure("trailing characters at " + this.position);
            }
            return value;
        }

        private int parseShift() {
            int value = parseAdditive();
            while (true) {
                skipWhitespace();
                if (startsWith("<<")) {
                    this.position += 2;
                    value <<= parseAdditive();
                } else if (startsWith(">>")) {
                    this.position += 2;
                    value >>= parseAdditive();
                } else {
                    return value;
                }
            }
        }

        private int parseAdditive() {
            int value = parseMultiplicative();
            while (true) {
                skipWhitespace();
                if (peek() == '+') {
                    this.position++;
                    value += parseMultiplicative();
                } else if (peek() == '-') {
                    this.position++;
                    value -= parseMultiplicative();
                } else {
                    return value;
                }
            }
        }

        private int parseMultiplicative() {
            int value = parseUnary();
            while (true) {
                skipWhitespace();
                if (peek() == '*') {
                    this.position++;
                    value *= parseUnary();
                } else if (peek() == '/') {
                    this.position++;
                    value /= parseUnary();
                } else if (peek() == '%') {
                    this.position++;
                    value %= parseUnary();
                } else {
                    return value;
                }
            }
        }

        private int parseUnary() {
            skipWhitespace();
            if (peek() == '-') {
                this.position++;
                return -parseUnary();
            }
            if (peek() == '+') {
                this.position++;
                return parseUnary();
            }
            return parsePrimary();
        }

        private int parsePrimary() {
            skipWhitespace();
            char current = peek();
            if (current == '(') {
                this.position++;
                int value = parseShift();
                skipWhitespace();
                if (peek() != ')') throw failure("expected ')' at " + this.position);
                this.position++;
                return value;
            }
            if (Character.isDigit(current)) {
                int start = this.position;
                while (this.position < this.source.length()
                        && Character.isLetterOrDigit(this.source.charAt(this.position))) {
                    this.position++;
                }
                String literal = this.source.substring(start, this.position);
                if (literal.endsWith("u") || literal.endsWith("U")) {
                    literal = literal.substring(0, literal.length() - 1);
                }
                try {
                    return literal.startsWith("0x") || literal.startsWith("0X")
                            ? Integer.parseInt(literal.substring(2), 16)
                            : Integer.parseInt(literal);
                } catch (NumberFormatException exception) {
                    throw failure("invalid integer literal '" + literal + "'");
                }
            }
            if (Character.isLetter(current) || current == '_') {
                int start = this.position;
                while (this.position < this.source.length()) {
                    char c = this.source.charAt(this.position);
                    if (!Character.isLetterOrDigit(c) && c != '_') break;
                    this.position++;
                }
                return resolveToken(this.source.substring(start, this.position));
            }
            throw failure("unexpected character '" + current + "' at " + this.position);
        }

        private int resolveToken(String token) {
            String value = this.defines == null ? null : this.defines.get(token);
            if (value == null || value.isBlank()) value = findSourceDefine(token);
            if (value == null || value.isBlank()) {
                throw failure("cannot resolve macro '" + token + "'");
            }
            return evaluate(value.trim(), this.defines, this.glsl, this.label, this.depth + 1);
        }

        private String findSourceDefine(String token) {
            Matcher matcher = Pattern.compile(
                    "(?m)^[ \\t]*#[ \\t]*define[ \\t]+" + Pattern.quote(token)
                            + "(?![\\w])[ \\t]+(.+)$")
                    .matcher(this.glsl);
            if (!matcher.find()) return null;
            String value = matcher.group(1);
            int comment = value.indexOf("//");
            return comment < 0 ? value : value.substring(0, comment);
        }

        private char peek() {
            return this.position < this.source.length() ? this.source.charAt(this.position) : '\0';
        }

        private boolean startsWith(String value) {
            return this.source.startsWith(value, this.position);
        }

        private void skipWhitespace() {
            while (this.position < this.source.length()
                    && Character.isWhitespace(this.source.charAt(this.position))) {
                this.position++;
            }
        }

        private IllegalStateException failure(String message) {
            return new IllegalStateException("ComputeLocalSizeParser[" + this.label + "]: "
                    + message + " in '" + this.source + "'");
        }
    }
}
