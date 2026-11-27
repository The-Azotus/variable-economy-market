package variableeconomy.market.pricing.expr;

/** A formula that can't be parsed: what's wrong, and where (a character position from 0). */
public final class FormulaException extends RuntimeException {
    private final int position;

    public FormulaException(String message, int position) {
        super(message + " at character " + (position + 1));
        this.position = position;
    }

    /** Where the problem is, counting from 0. */
    public int position() {
        return position;
    }
}
