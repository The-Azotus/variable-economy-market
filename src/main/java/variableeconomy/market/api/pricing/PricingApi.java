package variableeconomy.market.api.pricing;

/** The pricing provider API's version. */
public final class PricingApi {
    /**
     * The version of this package's contract. A provider built against a version the running market doesn't know (a
     * newer one) is refused at registration; providers built against an older version keep working.
     */
    public static final int VERSION = 1;

    private PricingApi() {
    }
}
