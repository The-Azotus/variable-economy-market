package variableeconomy.market.api.pricing;

/** A price couldn't be worked out: the provider failed or gave a value that isn't a price. The trade is refused. */
public final class PricingException extends RuntimeException {
    public PricingException(String message) {
        super(message);
    }

    public PricingException(String message, Throwable cause) {
        super(message, cause);
    }
}
