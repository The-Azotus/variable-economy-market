package variableeconomy.market.pricing.expr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * A pricing formula, parsed once and evaluated many times. The grammar is small and fixed: numbers, the variables in
 * {@link #VARIABLES}, {@code + - * / ^} ({@code ^} binds tightest and to the right, so {@code -2^2} is −4 and
 * {@code 2^3^2} is 512), unary {@code - + !}, parentheses, comparisons {@code < <= > >= == !=}, {@code && ||}, the
 * conditional {@code c ? a : b}, and the functions in {@link #FUNCTIONS}. True is 1 and false 0; any number other than
 * 0 counts as true. Nothing else is accepted: no assignments, strings, loops or calls into Java, so a formula can only
 * compute a number.
 * <p>
 * Evaluation is in {@code double}. A result or step that isn't a number (division by zero, {@code sqrt(-1)}) shows up
 * as NaN or infinity, which the pricing engine refuses.
 */
public final class Formula {
    /** The longest formula accepted, in characters. */
    public static final int MAX_LENGTH = 1000;
    /** The deepest nesting accepted (parentheses, function arguments, operators). */
    public static final int MAX_DEPTH = 64;

    /** The variables a formula may read, with what each means, for errors and docs. */
    public static final Map<String, String> VARIABLES = Map.ofEntries(
            Map.entry("base_price", "the item's base price"),
            Map.entry("price_factor", "the formula's supply-and-demand factor, 1.0 at rest"),
            Map.entry("markup", "the item's markup"),
            Map.entry("sell_fee", "the item's sell fee"),
            Map.entry("floor", "the item's floor"),
            Map.entry("ceiling", "the item's ceiling"),
            Map.entry("min_price", "the item's min_price, 0 if unset"),
            Map.entry("max_price", "the item's max_price, 0 if unset"),
            Map.entry("stock", "the market's stock"),
            Map.entry("start_stock", "the item's start_stock"),
            Map.entry("min_stock", "the item's min_stock"),
            Map.entry("max_stock", "the item's max_stock, 0 if none"),
            Map.entry("target_stock", "the item's target_stock, 0 if unset"),
            Map.entry("stock_ratio", "stock ÷ max_stock, else ÷ target_stock, else 1"),
            Map.entry("unlimited", "1 if the stock is unlimited, else 0"),
            Map.entry("recent_bought", "units bought in the item's window"),
            Map.entry("recent_sold", "units sold in the item's window"),
            Map.entry("net_volume", "recent_bought − recent_sold"),
            Map.entry("last_buy_price", "a unit's average cost in the last purchase, base price if none"),
            Map.entry("last_sell_price", "a unit's average payout in the last sale, base price if none"),
            Map.entry("ticks_since_trade", "game ticks since the item's price last moved"),
            Map.entry("is_buy", "1 when pricing a purchase, 0 for a sale"));

    /** The functions, with their argument counts (-2: two or more). */
    public static final Map<String, Integer> FUNCTIONS = Map.ofEntries(
            Map.entry("min", -2), Map.entry("max", -2), Map.entry("clamp", 3), Map.entry("abs", 1), Map.entry("sqrt", 1),
            Map.entry("log", 1), Map.entry("log10", 1), Map.entry("exp", 1), Map.entry("pow", 2), Map.entry("floor", 1),
            Map.entry("ceil", 1), Map.entry("round", 1), Map.entry("if", 3), Map.entry("bought", 1), Map.entry("sold", 1));

    /** What a formula reads when it's evaluated. */
    public interface Env {
        /** A variable's value; only names in {@link #VARIABLES} are asked for. */
        double variable(String name);

        /** Units bought in the last {@code minutes} minutes. */
        double bought(double minutes);

        /** Units sold in the last {@code minutes} minutes. */
        double sold(double minutes);
    }

    private final String text;
    private final Node root;
    private final Set<String> names;

    private Formula(String text, Node root, Set<String> names) {
        this.text = text;
        this.root = root;
        this.names = Collections.unmodifiableSet(names);
    }

    /** Parses a formula. Throws {@link FormulaException} naming the position of the first problem. */
    public static Formula parse(String text) {
        if (text == null || text.isBlank()) {
            throw new FormulaException("the formula is empty", 0);
        }
        if (text.length() > MAX_LENGTH) {
            throw new FormulaException("the formula is longer than " + MAX_LENGTH + " characters", MAX_LENGTH);
        }
        Parser parser = new Parser(text);
        Node root = parser.expression(0);
        parser.skipSpace();
        if (parser.pos < text.length()) {
            throw new FormulaException("unexpected \"" + text.charAt(parser.pos) + "\"", parser.pos);
        }
        return new Formula(text, root, parser.names);
    }

    public String text() {
        return text;
    }

    /** The variables and functions it uses. */
    public Set<String> names() {
        return names;
    }

    /** Whether it reads recent trading. */
    public boolean readsActivity() {
        return names.contains("recent_bought") || names.contains("recent_sold") || names.contains("net_volume")
                || names.contains("bought") || names.contains("sold") || names.contains("last_buy_price")
                || names.contains("last_sell_price");
    }

    public double evaluate(Env env) {
        return root.eval(env);
    }

    @Override
    public String toString() {
        return text;
    }

    // ---- The tree ----------------------------------------------------------------------------------------------------

    private interface Node {
        double eval(Env env);
    }

    private static boolean truth(double value) {
        return value != 0 && !Double.isNaN(value);
    }

    private static double bool(boolean value) {
        return value ? 1 : 0;
    }

    private record Constant(double value) implements Node {
        public double eval(Env env) {
            return value;
        }
    }

    private record Variable(String name) implements Node {
        public double eval(Env env) {
            return env.variable(name);
        }
    }

    private record Unary(char op, Node operand) implements Node {
        public double eval(Env env) {
            double value = operand.eval(env);
            return switch (op) {
                case '-' -> -value;
                case '!' -> bool(!truth(value));
                default -> value;
            };
        }
    }

    private record Binary(String op, Node left, Node right) implements Node {
        public double eval(Env env) {
            switch (op) {
                case "&&":
                    return bool(truth(left.eval(env)) && truth(right.eval(env)));
                case "||":
                    return bool(truth(left.eval(env)) || truth(right.eval(env)));
                default:
                    break;
            }
            double a = left.eval(env);
            double b = right.eval(env);
            return switch (op) {
                case "+" -> a + b;
                case "-" -> a - b;
                case "*" -> a * b;
                case "/" -> a / b;
                case "^" -> Math.pow(a, b);
                case "<" -> bool(a < b);
                case "<=" -> bool(a <= b);
                case ">" -> bool(a > b);
                case ">=" -> bool(a >= b);
                case "==" -> bool(a == b);
                case "!=" -> bool(a != b);
                default -> throw new IllegalStateException(op);
            };
        }
    }

    private record Conditional(Node condition, Node then, Node otherwise) implements Node {
        public double eval(Env env) {
            return truth(condition.eval(env)) ? then.eval(env) : otherwise.eval(env);
        }
    }

    private record Call(String name, List<Node> args) implements Node {
        public double eval(Env env) {
            if (name.equals("if")) {
                return truth(args.get(0).eval(env)) ? args.get(1).eval(env) : args.get(2).eval(env);
            }
            double a = args.get(0).eval(env);
            return switch (name) {
                case "min" -> {
                    double result = a;
                    for (int i = 1; i < args.size(); i++) {
                        result = Math.min(result, args.get(i).eval(env));
                    }
                    yield result;
                }
                case "max" -> {
                    double result = a;
                    for (int i = 1; i < args.size(); i++) {
                        result = Math.max(result, args.get(i).eval(env));
                    }
                    yield result;
                }
                case "clamp" -> {
                    double low = args.get(1).eval(env);
                    double high = args.get(2).eval(env);
                    yield low > high ? Double.NaN : Math.max(low, Math.min(high, a));
                }
                case "abs" -> Math.abs(a);
                case "sqrt" -> Math.sqrt(a);
                case "log" -> Math.log(a);
                case "log10" -> Math.log10(a);
                case "exp" -> Math.exp(a);
                case "pow" -> Math.pow(a, args.get(1).eval(env));
                case "floor" -> Math.floor(a);
                case "ceil" -> Math.ceil(a);
                case "round" -> (double) Math.round(a);
                case "bought" -> env.bought(a);
                case "sold" -> env.sold(a);
                default -> throw new IllegalStateException(name);
            };
        }
    }

    // ---- The parser --------------------------------------------------------------------------------------------------

    private static final class Parser {
        private final String text;
        private int pos;
        private final Set<String> names = new TreeSet<>();

        Parser(String text) {
            this.text = text;
        }

        void skipSpace() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        private boolean take(String token) {
            skipSpace();
            if (text.startsWith(token, pos)) {
                // "<" isn't "<=", "!" isn't "!=", "=" alone is never a token.
                if ((token.equals("<") || token.equals(">") || token.equals("!")) && text.startsWith("=", pos + 1)) {
                    return false;
                }
                pos += token.length();
                return true;
            }
            return false;
        }

        private void expect(String token, String what) {
            if (!take(token)) {
                throw new FormulaException("expected " + what, Math.min(pos, text.length()));
            }
        }

        private void deeper(int depth) {
            if (depth > MAX_DEPTH) {
                throw new FormulaException("the formula is nested more than " + MAX_DEPTH + " levels deep", pos);
            }
        }

        /** expression := or ('?' expression ':' expression)? */
        Node expression(int depth) {
            deeper(depth);
            Node condition = or(depth);
            if (take("?")) {
                Node then = expression(depth + 1);
                expect(":", "\":\" of a \"? :\"");
                Node otherwise = expression(depth + 1);
                return new Conditional(condition, then, otherwise);
            }
            return condition;
        }

        private Node or(int depth) {
            Node left = and(depth);
            while (take("||")) {
                left = new Binary("||", left, and(depth));
            }
            return left;
        }

        private Node and(int depth) {
            Node left = comparison(depth);
            while (take("&&")) {
                left = new Binary("&&", left, comparison(depth));
            }
            return left;
        }

        private Node comparison(int depth) {
            Node left = sum(depth);
            for (String op : List.of("<=", ">=", "==", "!=", "<", ">")) {
                if (take(op)) {
                    Node right = sum(depth);
                    skipSpace();
                    for (String again : List.of("<", ">", "==", "!=")) {
                        if (text.startsWith(again, pos)) {
                            throw new FormulaException("comparisons can't be chained; use &&", pos);
                        }
                    }
                    return new Binary(op, left, right);
                }
            }
            return left;
        }

        private Node sum(int depth) {
            Node left = product(depth);
            while (true) {
                if (take("+")) {
                    left = new Binary("+", left, product(depth));
                } else if (take("-")) {
                    left = new Binary("-", left, product(depth));
                } else {
                    return left;
                }
            }
        }

        private Node product(int depth) {
            Node left = unary(depth);
            while (true) {
                if (take("*")) {
                    left = new Binary("*", left, unary(depth));
                } else if (take("/")) {
                    left = new Binary("/", left, unary(depth));
                } else {
                    return left;
                }
            }
        }

        private Node unary(int depth) {
            deeper(depth);
            if (take("-")) {
                return new Unary('-', unary(depth + 1));
            }
            if (take("+")) {
                return unary(depth + 1);
            }
            if (take("!")) {
                return new Unary('!', unary(depth + 1));
            }
            return power(depth);
        }

        /** power := primary ('^' unary)?, so the exponent binds to the right and may be negative. */
        private Node power(int depth) {
            Node base = primary(depth);
            if (take("^")) {
                return new Binary("^", base, unary(depth + 1));
            }
            return base;
        }

        private Node primary(int depth) {
            skipSpace();
            if (pos >= text.length()) {
                throw new FormulaException("the formula ends too soon", pos);
            }
            int start = pos;
            char c = text.charAt(pos);
            if (take("(")) {
                Node inner = expression(depth + 1);
                expect(")", "\")\"");
                return inner;
            }
            if (Character.isDigit(c) || c == '.') {
                while (pos < text.length() && (Character.isDigit(text.charAt(pos)) || text.charAt(pos) == '.')) {
                    pos++;
                }
                if (pos < text.length() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
                    int mark = pos;
                    pos++;
                    if (pos < text.length() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
                        pos++;
                    }
                    if (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                        while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                            pos++;
                        }
                    } else {
                        pos = mark;
                    }
                }
                try {
                    return new Constant(Double.parseDouble(text.substring(start, pos)));
                } catch (NumberFormatException e) {
                    throw new FormulaException("\"" + text.substring(start, pos) + "\" isn't a number", start);
                }
            }
            if (Character.isLetter(c) || c == '_') {
                while (pos < text.length() && (Character.isLetterOrDigit(text.charAt(pos)) || text.charAt(pos) == '_')) {
                    pos++;
                }
                String name = text.substring(start, pos);
                if (take("(")) {
                    Integer arity = FUNCTIONS.get(name);
                    if (arity == null) {
                        throw new FormulaException("unknown function \"" + name + "\" (functions: "
                                + String.join(", ", new TreeSet<>(FUNCTIONS.keySet())) + ")", start);
                    }
                    List<Node> args = new ArrayList<>();
                    if (!take(")")) {
                        do {
                            args.add(expression(depth + 1));
                        } while (take(","));
                        expect(")", "\")\" or \",\" in " + name + "(…)");
                    }
                    if (arity >= 0 ? args.size() != arity : args.size() < -arity) {
                        throw new FormulaException(name + " takes " + (arity >= 0 ? arity : (-arity) + " or more")
                                + " argument" + (arity == 1 ? "" : "s") + ", got " + args.size(), start);
                    }
                    names.add(name);
                    return new Call(name, List.copyOf(args));
                }
                if (!VARIABLES.containsKey(name)) {
                    throw new FormulaException("unknown variable \"" + name + "\" (variables: "
                            + String.join(", ", new TreeSet<>(VARIABLES.keySet())) + ")", start);
                }
                names.add(name);
                return new Variable(name);
            }
            throw new FormulaException("unexpected \"" + c + "\"", pos);
        }
    }
}
