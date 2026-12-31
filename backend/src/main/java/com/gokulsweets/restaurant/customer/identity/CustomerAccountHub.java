package com.gokulsweets.restaurant.customer.identity;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/** Account data is scoped to the exact verified subject, never recovered by phone. */
@Service
@RequiredArgsConstructor
public class CustomerAccountHub {

    private final JdbcTemplate jdbc;

    /**
     * Immutable address data contract.
     *
     * @param id the id
     * @param label the label
     * @param addressLine the address line
     * @param locality the locality
     * @param postalCode the postal code
     */
    public record Address(
            long id,
            String label,
            String addressLine,
            String locality,
            String postalCode,
            Double latitude,
            Double longitude) {
        public Address(
                long id, String label, String addressLine, String locality, String postalCode) {
            this(id, label, addressLine, locality, postalCode, null, null);
        }
    }

    /** A pin is saved against the exact address text the customer selected. */
    public record AddressPin(
            String addressLine,
            String locality,
            String postalCode,
            Double latitude,
            Double longitude,
            String expectedCheckoutScope) {
        public AddressPin(
                String addressLine,
                String locality,
                String postalCode,
                Double latitude,
                Double longitude) {
            this(addressLine, locality, postalCode, latitude, longitude, null);
        }
    }

    /**
     * Immutable preferences data contract.
     *
     * @param dietaryNotes the dietary notes
     * @param preferredBranchId the preferred branch id
     */
    public record Preferences(String dietaryNotes, Long preferredBranchId) {}

    /**
     * Immutable snapshot data contract.
     *
     * @param paidOrders the paid orders
     * @param favouriteProductIds the favourite product ids
     * @param addresses the addresses
     * @param preferences the preferences
     * @param completedOrders the completed orders
     */
    public record Snapshot(
            long paidOrders,
            List<Long> favouriteProductIds,
            List<Address> addresses,
            Preferences preferences,
            long completedOrders) {}

    /**
     * Immutable address input data contract.
     *
     * @param label the label
     * @param addressLine the address line
     * @param locality the locality
     * @param postalCode the postal code
     */
    public record AddressInput(
            String label,
            String addressLine,
            String locality,
            String postalCode,
            String expectedCheckoutScope) {
        public AddressInput(String label, String addressLine, String locality, String postalCode) {
            this(label, addressLine, locality, postalCode, null);
        }
    }

    /**
     * Rejects an address mutation if the session changed after the checkout observed its owner.
     * Older account-hub callers may omit the optional scope; checkout supplies it on every write.
     */
    private static void requireAddressScope(String environment, UUID subject, String expected) {
        long started =
                MethodTiming.start(
                        CustomerAccountHub.class, "requireAddressScope(String,UUID,String)");
        try {
            if (expected != null && !expected.equals(checkoutScope(environment, subject)))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Your account changed. Review your delivery address again.");
        } finally {
            MethodTiming.finish(
                    started, CustomerAccountHub.class, "requireAddressScope(String,UUID,String)");
        }
    }

    /** Returns the same pseudonymous account scope used by the identity endpoint. */
    static String checkoutScope(String environment, UUID subject) {
        long started = MethodTiming.start(CustomerAccountHub.class, "checkoutScope(String,UUID)");
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            VerifiedCustomerSessionStore.digest(
                                    "checkout:" + environment + ":" + subject));
        } finally {
            MethodTiming.finish(started, CustomerAccountHub.class, "checkoutScope(String,UUID)");
        }
    }

    /**
     * Returns snapshot information for customer account hub.
     *
     * <p>Reads {@code orders}, {@code payments}, {@code verified_customer_account}, {@code
     * verified_customer_addresses}, {@code verified_customer_favourites}, {@code
     * verified_order_ownership}.
     *
     * @param environment the environment supplied to this method
     * @param subject the subject supplied to this method
     * @return the {@code Snapshot} result
     */
    @Transactional(readOnly = true)
    public Snapshot snapshot(String environment, UUID subject) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(CustomerAccountHub.class, "snapshot(String,UUID)");
        try {
            Long paid =
                    jdbc.queryForObject(
                            """
SELECT COUNT(*) FROM verified_order_ownership owner
JOIN orders o ON o.id = owner.order_id
WHERE owner.environment = ? AND owner.verified_subject_id = ?
  AND o.order_status NOT IN ('PENDING_PAYMENT', 'PAYMENT_FAILED', 'CANCELLED')
  AND EXISTS (SELECT 1 FROM payments p WHERE p.order_id = o.id AND p.payment_status = 'PAID')
  AND NOT EXISTS (SELECT 1 FROM payments p WHERE p.order_id = o.id
                  AND p.payment_status IN ('REFUNDED', 'REFUND_PENDING'))
""",
                            Long.class,
                            environment,
                            subject);
            var favourites =
                    jdbc.query(
                            """
SELECT f.product_id FROM verified_customer_favourites f
WHERE f.environment = ? AND f.subject_id = ? ORDER BY f.created_at DESC, f.product_id DESC
""",
                            (rs, row) -> rs.getLong(1),
                            environment,
                            subject);
            var preferences =
                    jdbc
                            .query(
                                    """
SELECT dietary_notes, preferred_branch_id FROM verified_customer_account
WHERE environment = ? AND subject_id = ?
""",
                                    (rs, row) ->
                                            new Preferences(
                                                    rs.getString(1), rs.getObject(2, Long.class)),
                                    environment,
                                    subject)
                            .stream()
                            .findFirst()
                            .orElse(new Preferences(null, null));
            return new Snapshot(
                    paid == null ? 0 : paid,
                    favourites,
                    addresses(environment, subject),
                    preferences,
                    new CustomerVisitPolicy(jdbc).completed(environment, subject));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, CustomerAccountHub.class, "snapshot(String,UUID)");
        }
    }

    /**
     * Lists the saved addresses for the current server-verified customer.
     *
     * @param environment the customer's identity environment
     * @param subject the server-verified customer subject
     * @return saved addresses ordered from newest to oldest
     */
    @Transactional(readOnly = true)
    public List<Address> addresses(String environment, UUID subject) {
        final long started = MethodTiming.start(CustomerAccountHub.class, "addresses(String,UUID)");
        try {
            return jdbc.query(
                    """
SELECT id, label, address_line, locality, postal_code, latitude, longitude FROM verified_customer_addresses
WHERE environment = ? AND subject_id = ? ORDER BY id DESC
""",
                    (rs, row) ->
                            new Address(
                                    rs.getLong(1),
                                    rs.getString(2),
                                    rs.getString(3),
                                    rs.getString(4),
                                    rs.getString(5),
                                    rs.getObject(6, Double.class),
                                    rs.getObject(7, Double.class)),
                    environment,
                    subject);
        } finally {
            MethodTiming.finish(started, CustomerAccountHub.class, "addresses(String,UUID)");
        }
    }

    /**
     * Saves preferences.
     *
     * @param environment the environment
     * @param subject the subject
     * @param value the value
     */
    @Transactional
    public void savePreferences(String environment, UUID subject, Preferences value) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        CustomerAccountHub.class, "savePreferences(String,UUID,Preferences)");
        try {
            if (value == null
                    || value.dietaryNotes() != null && value.dietaryNotes().length() > 300)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Dietary notes must be 300 characters or fewer");
            if (value.preferredBranchId() != null
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS (SELECT 1 FROM branches WHERE id = ? AND active"
                                            + " = TRUE)",
                                    Boolean.class,
                                    value.preferredBranchId())))
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose an active branch");
            lockSubject(environment, subject);
            jdbc.update(
                    """
INSERT INTO verified_customer_account(environment, subject_id, dietary_notes, preferred_branch_id)
VALUES (?, ?, ?, ?) ON CONFLICT (environment, subject_id)
DO UPDATE SET dietary_notes = EXCLUDED.dietary_notes,
              preferred_branch_id = EXCLUDED.preferred_branch_id
""",
                    environment,
                    subject,
                    value.dietaryNotes() == null ? null : value.dietaryNotes().trim(),
                    value.preferredBranchId());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CustomerAccountHub.class,
                    "savePreferences(String,UUID,Preferences)");
        }
    }

    /**
     * Updates favourite.
     *
     * @param environment the environment
     * @param subject the subject
     * @param productId the product id
     * @param saved the saved
     */
    @Transactional
    public void setFavourite(String environment, UUID subject, long productId, boolean saved) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        CustomerAccountHub.class, "setFavourite(String,UUID,long,boolean)");
        try {
            lockSubject(environment, subject);
            if (saved) {
                if (!Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT EXISTS (SELECT 1 FROM products WHERE id = ? AND active ="
                                        + " TRUE)",
                                Boolean.class,
                                productId)))
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                // A unique key makes repeated requests idempotent. Limit per account to avoid
                // unbounded lists.
                if (Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
                                SELECT COUNT(*) >= 30 FROM verified_customer_favourites
                                WHERE environment = ? AND subject_id = ? AND product_id <> ?
                                """,
                                Boolean.class,
                                environment,
                                subject,
                                productId)))
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "Maximum 30 favourites");
                jdbc.update(
                        """
INSERT INTO verified_customer_favourites(environment, subject_id, product_id)
VALUES (?, ?, ?) ON CONFLICT DO NOTHING
""",
                        environment,
                        subject,
                        productId);
            } else
                jdbc.update(
                        """
DELETE FROM verified_customer_favourites WHERE environment = ? AND subject_id = ? AND product_id = ?
""",
                        environment,
                        subject,
                        productId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CustomerAccountHub.class,
                    "setFavourite(String,UUID,long,boolean)");
        }
    }

    /**
     * Adds address.
     *
     * @param environment the environment
     * @param subject the subject
     * @param input the input
     * @return the add address result
     */
    @Transactional
    public Address addAddress(String environment, UUID subject, AddressInput input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        CustomerAccountHub.class, "addAddress(String,UUID,AddressInput)");
        try {
            requireAddressScope(environment, subject, input.expectedCheckoutScope());
            validateAddress(input);
            lockSubject(environment, subject);
            // A response can be lost after commit. Return the same saved place on retry,
            // before enforcing the cap. The subject lock serializes simultaneous creates.
            var existing =
                    jdbc.query(
                            """
SELECT id, label, address_line, locality, postal_code, latitude, longitude
FROM verified_customer_addresses
WHERE environment = ? AND subject_id = ? AND label = ?
  AND address_line = ? AND locality = ? AND postal_code = ?
ORDER BY id DESC LIMIT 1
""",
                            (rs, row) ->
                                    new Address(
                                            rs.getLong(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getString(4),
                                            rs.getString(5),
                                            rs.getObject(6, Double.class),
                                            rs.getObject(7, Double.class)),
                            environment,
                            subject,
                            input.label().trim(),
                            input.addressLine().trim(),
                            input.locality().trim(),
                            input.postalCode());
            if (!existing.isEmpty()) return existing.getFirst();
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT COUNT(*) >= 5 FROM verified_customer_addresses WHERE environment = ? AND subject_id = ?
""",
                            Boolean.class,
                            environment,
                            subject)))
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Maximum five saved addresses");
            return jdbc.queryForObject(
                    """
INSERT INTO verified_customer_addresses(environment, subject_id, label, address_line, locality, postal_code)
VALUES (?, ?, ?, ?, ?, ?) RETURNING id, label, address_line, locality, postal_code, latitude, longitude
""",
                    (rs, row) ->
                            new Address(
                                    rs.getLong(1),
                                    rs.getString(2),
                                    rs.getString(3),
                                    rs.getString(4),
                                    rs.getString(5),
                                    rs.getObject(6, Double.class),
                                    rs.getObject(7, Double.class)),
                    environment,
                    subject,
                    input.label().trim(),
                    input.addressLine().trim(),
                    input.locality().trim(),
                    input.postalCode());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CustomerAccountHub.class,
                    "addAddress(String,UUID,AddressInput)");
        }
    }

    /**
     * Updates address.
     *
     * @param environment the environment
     * @param subject the subject
     * @param addressId the address id
     * @param input the input
     * @return the update address result
     */
    @Transactional
    public Address updateAddress(
            String environment, UUID subject, long addressId, AddressInput input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        CustomerAccountHub.class, "updateAddress(String,UUID,long,AddressInput)");
        try {
            validateAddress(input);
            lockSubject(environment, subject);
            var updated =
                    jdbc.query(
                            """
UPDATE verified_customer_addresses
SET latitude = CASE WHEN address_line = ? AND locality = ? AND postal_code = ? THEN latitude END,
    longitude = CASE WHEN address_line = ? AND locality = ? AND postal_code = ? THEN longitude END,
    label = ?, address_line = ?, locality = ?, postal_code = ?
WHERE id = ? AND environment = ? AND subject_id = ?
RETURNING id, label, address_line, locality, postal_code, latitude, longitude
""",
                            (rs, row) ->
                                    new Address(
                                            rs.getLong(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getString(4),
                                            rs.getString(5),
                                            rs.getObject(6, Double.class),
                                            rs.getObject(7, Double.class)),
                            input.addressLine().trim(),
                            input.locality().trim(),
                            input.postalCode(),
                            input.addressLine().trim(),
                            input.locality().trim(),
                            input.postalCode(),
                            input.label().trim(),
                            input.addressLine().trim(),
                            input.locality().trim(),
                            input.postalCode(),
                            addressId,
                            environment,
                            subject);
            if (updated.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            return updated.getFirst();
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CustomerAccountHub.class,
                    "updateAddress(String,UUID,long,AddressInput)");
        }
    }

    /**
     * Stops a lost or delayed location-picker request from attaching a pin to an address edited in
     * another tab. The database row must still belong to the verified account and match the street,
     * locality and PIN that were displayed when the point was selected.
     */
    @Transactional
    public void saveAddressPin(String environment, UUID subject, long addressId, AddressPin input) {
        long started =
                MethodTiming.start(
                        CustomerAccountHub.class, "saveAddressPin(String,UUID,long,AddressPin)");
        try {
            requireAddressScope(environment, subject, input.expectedCheckoutScope());
            if (input.latitude() == null
                    || input.longitude() == null
                    || !Double.isFinite(input.latitude())
                    || !Double.isFinite(input.longitude())
                    || Math.abs(input.latitude()) > 90
                    || Math.abs(input.longitude()) > 180)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a valid map pin.");
            int updated =
                    jdbc.update(
                            """
UPDATE verified_customer_addresses SET latitude=?, longitude=?
WHERE id=? AND environment=? AND subject_id=? AND address_line=? AND locality=? AND postal_code=?
""",
                            input.latitude(),
                            input.longitude(),
                            addressId,
                            environment,
                            subject,
                            input.addressLine(),
                            input.locality(),
                            input.postalCode());
            if (updated != 1)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Reload your saved address.");
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerAccountHub.class,
                    "saveAddressPin(String,UUID,long,AddressPin)");
        }
    }

    /**
     * Deletes address.
     *
     * @param environment the environment
     * @param subject the subject
     * @param addressId the address id
     */
    @Transactional
    public void deleteAddress(String environment, UUID subject, long addressId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(CustomerAccountHub.class, "deleteAddress(String,UUID,long)");
        try {
            lockSubject(environment, subject);
            if (jdbc.update(
                            """
DELETE FROM verified_customer_addresses WHERE id = ? AND environment = ? AND subject_id = ?
""",
                            addressId,
                            environment,
                            subject)
                    == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CustomerAccountHub.class,
                    "deleteAddress(String,UUID,long)");
        }
    }

    /**
     * Returns valid information for customer account hub.
     *
     * @param text the text supplied to this method
     * @param max the max supplied to this method
     * @return the value of {@code text != null && !text.isBlank() && text.trim().length() <= max}
     */
    private boolean valid(String text, int max) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(CustomerAccountHub.class, "valid(String,int)");
        try {
            return text != null && !text.isBlank() && text.trim().length() <= max;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, CustomerAccountHub.class, "valid(String,int)");
        }
    }

    /**
     * Validates address.
     *
     * @param input the input
     */
    private void validateAddress(AddressInput input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(CustomerAccountHub.class, "validateAddress(AddressInput)");
        try {
            if (input == null
                    || !valid(input.label(), 40)
                    || !valid(input.addressLine(), 180)
                    || !valid(input.locality(), 100)
                    || input.postalCode() == null
                    || !input.postalCode().matches("[0-9]{6}"))
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Enter a valid address and six-digit postal code");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CustomerAccountHub.class,
                    "validateAddress(AddressInput)");
        }
    }

    /**
     * Locks subject.
     *
     * @param environment the environment
     * @param subject the subject
     */
    private void lockSubject(String environment, UUID subject) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(CustomerAccountHub.class, "lockSubject(String,UUID)");
        try {
            // Serializes capped writes and refuses to save details for an obsolete subject.
            if (jdbc.query(
                            """
SELECT 1 FROM verified_customer_subjects WHERE environment = ? AND id = ? FOR UPDATE
""",
                            (rs, row) -> rs.getInt(1),
                            environment,
                            subject)
                    .isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CustomerAccountHub.class,
                    "lockSubject(String,UUID)");
        }
    }
}
