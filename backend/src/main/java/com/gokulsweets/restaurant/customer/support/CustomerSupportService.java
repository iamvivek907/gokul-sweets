package com.gokulsweets.restaurant.customer.support;

import com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership.Subject;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;
import com.gokulsweets.restaurant.staff.notification.StaffOrderAlerts;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Maintains owner-scoped case history and branch-scoped support actions. */
@Service
@RequiredArgsConstructor
public class CustomerSupportService {
    private static final String SNAPSHOT =
            """
SELECT c.id AS "reference", c.request_key AS "creationRequestKey", c.category, c.state, c.priority, c.version,
       c.created_at AS "createdAt", c.updated_at AS "updatedAt", o.order_number AS "orderNumber"
FROM customer_support_cases c LEFT JOIN orders o ON o.id=c.order_id
""";
    private static final String ACTIVE_CASE_MESSAGE =
            "This order already has an open case. Please continue in the open case.";
    private static final Set<String> CATEGORIES = Set.of("LATE", "ITEMS", "PAYMENT", "GENERAL");
    private static final Set<String> STATES =
            Set.of("NEW", "ASSIGNED", "WAITING", "RESOLVED", "REOPENED");

    private final JdbcTemplate jdbc;
    private final StaffAuthorizationService authorization;
    private final StaffOrderAlerts staffAlerts;

    @Value("${gokul.customer-support.backup-after-minutes:30}")
    private int backupAfterMinutes;

    /** Customer-provided case details and stable retry key, scoped by the authenticated subject. */
    public record Create(UUID requestKey, String orderNumber, String category, String message) {}

    /**
     * Versioned staff or customer action. Branch is used only by the owner to route a general case.
     */
    public record Change(long version, String action, String message, Long branchId) {}

    /**
     * Creates one case for a retry key or returns the current open case for the owned order.
     * Serializing against the verified subject prevents separately opened tabs from creating two
     * active cases for the same order.
     *
     * @param subject verified customer
     * @param input stable attempt and customer-provided fields
     * @return current case reference
     */
    @Transactional
    public UUID create(Subject subject, Create input) {
        long started = MethodTiming.start(CustomerSupportService.class, "create(Subject,Create)");
        try {
            if (input == null
                    || input.requestKey() == null
                    || input.category() == null
                    || !CATEGORIES.contains(input.category()))
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a support category.");
            String message = message(input.message());
            jdbc.queryForObject(
                    "SELECT id FROM verified_customer_subjects WHERE environment=? AND id=? FOR"
                            + " UPDATE",
                    UUID.class,
                    subject.environment(),
                    subject.id());
            var retried =
                    jdbc.queryForList(
                            "SELECT id FROM customer_support_cases WHERE environment=? AND"
                                    + " subject_id=? AND request_key=?",
                            UUID.class,
                            subject.environment(),
                            subject.id(),
                            input.requestKey());
            if (!retried.isEmpty()) return retried.getFirst();
            var mapped =
                    jdbc.queryForList(
                            "SELECT case_id FROM customer_support_case_attempts WHERE environment=?"
                                    + " AND subject_id=? AND request_key=?",
                            UUID.class,
                            subject.environment(),
                            subject.id(),
                            input.requestKey());
            if (!mapped.isEmpty()) return mapped.getFirst();

            Long orderId = null;
            Long branchId = null;
            if (input.orderNumber() != null && !input.orderNumber().isBlank()) {
                var owned =
                        jdbc.queryForList(
                                """
SELECT o.id,o.branch_id FROM orders o JOIN verified_order_ownership own ON own.order_id=o.id
WHERE o.order_number=? AND own.environment=? AND own.verified_subject_id=?
""",
                                input.orderNumber().trim().toUpperCase(Locale.ROOT),
                                subject.environment(),
                                subject.id());
                if (owned.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                orderId = ((Number) owned.getFirst().get("id")).longValue();
                branchId = (Long) owned.getFirst().get("branch_id");
                var open =
                        jdbc.queryForList(
                                "SELECT id FROM customer_support_cases WHERE environment=? AND"
                                    + " subject_id=? AND order_id=? AND state<>'RESOLVED' ORDER BY"
                                    + " created_at DESC LIMIT 1",
                                UUID.class,
                                subject.environment(),
                                subject.id(),
                                orderId);
                if (!open.isEmpty()) {
                    jdbc.update(
                            """
INSERT INTO customer_support_case_attempts(environment,subject_id,request_key,case_id)
VALUES (?,?,?,?) ON CONFLICT DO NOTHING
""",
                            subject.environment(),
                            subject.id(),
                            input.requestKey(),
                            open.getFirst());
                    return open.getFirst();
                }
            }
            UUID reference = UUID.randomUUID();
            jdbc.update(
                    """
INSERT INTO customer_support_cases(id,environment,subject_id,branch_id,order_id,request_key,category,priority)
VALUES (?,?,?,?,?,?,?,?)
""",
                    reference,
                    subject.environment(),
                    subject.id(),
                    branchId,
                    orderId,
                    input.requestKey(),
                    input.category(),
                    "LATE".equals(input.category()) ? "URGENT" : "NORMAL");
            event(reference, "OPENED", null, message, false);
            return reference;
        } finally {
            MethodTiming.finish(started, CustomerSupportService.class, "create(Subject,Create)");
        }
    }

    /**
     * Pages one verified customer's case summaries in recent activity order.
     *
     * @param subject verified customer
     * @param offset rows already read
     * @return at most 30 cases
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> customerCases(Subject subject, int offset) {
        long started =
                MethodTiming.start(CustomerSupportService.class, "customerCases(Subject,int)");
        try {
            return jdbc.queryForList(
                    SNAPSHOT
                            + " WHERE c.environment=? AND c.subject_id=?"
                            + " ORDER BY c.updated_at DESC,c.id LIMIT 30 OFFSET ?",
                    subject.environment(),
                    subject.id(),
                    Math.max(0, offset));
        } finally {
            MethodTiming.finish(
                    started, CustomerSupportService.class, "customerCases(Subject,int)");
        }
    }

    /**
     * Returns a case, withholding internal events from the verified owner.
     *
     * @param subject verified customer
     * @param reference case reference
     * @return case summary and public history
     */
    @Transactional(readOnly = true)
    public Map<String, Object> customerCase(Subject subject, UUID reference) {
        long started =
                MethodTiming.start(CustomerSupportService.class, "customerCase(Subject,UUID)");
        try {
            var rows =
                    jdbc.queryForList(
                            SNAPSHOT + " WHERE c.environment=? AND c.subject_id=? AND c.id=?",
                            subject.environment(),
                            subject.id(),
                            reference);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            return Map.of("case", rows.getFirst(), "history", history(reference, false));
        } finally {
            MethodTiming.finish(
                    started, CustomerSupportService.class, "customerCase(Subject,UUID)");
        }
    }

    /**
     * Checks whether one retry key belongs to an owned case, including attempts attached to an
     * existing case by the one-open-case rule. Other accounts' attempts are never disclosed.
     *
     * @param subject verified customer
     * @param reference case being viewed
     * @param requestKey the browser's pending create attempt
     * @return whether the browser can retire this attempt
     */
    @Transactional(readOnly = true)
    public boolean matchesCreateAttempt(Subject subject, UUID reference, UUID requestKey) {
        long started =
                MethodTiming.start(
                        CustomerSupportService.class, "matchesCreateAttempt(Subject,UUID,UUID)");
        try {
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS (SELECT 1 FROM customer_support_cases c
WHERE c.environment=? AND c.subject_id=? AND c.id=?
  AND (c.request_key=? OR EXISTS (
    SELECT 1 FROM customer_support_case_attempts a
    WHERE a.environment=c.environment AND a.subject_id=c.subject_id AND a.case_id=c.id AND a.request_key=?)))
""",
                            Boolean.class,
                            subject.environment(),
                            subject.id(),
                            reference,
                            requestKey,
                            requestKey));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportService.class,
                    "matchesCreateAttempt(Subject,UUID,UUID)");
        }
    }

    /**
     * Adds a customer reply or requests reopening. Stale versions must refresh the public history
     * before retrying, so a lost response never replays the same action. The unique active-case
     * index arbitrates a reopen that races a new case for the same order.
     *
     * @param subject verified customer
     * @param reference owned case
     * @param change version and desired action
     */
    @Transactional
    public void customerChange(Subject subject, UUID reference, Change change) {
        long started =
                MethodTiming.start(
                        CustomerSupportService.class, "customerChange(Subject,UUID,Change)");
        try {
            var rows =
                    jdbc.queryForList(
                            """
SELECT version,state,assigned_staff_id FROM customer_support_cases
WHERE environment=? AND subject_id=? AND id=? FOR UPDATE
""",
                            subject.environment(),
                            subject.id(),
                            reference);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var row = rows.getFirst();
            checkVersion(change, row);
            boolean resolved = "RESOLVED".equals(row.get("state"));
            if (!Objects.equals(change.action(), resolved ? "REOPEN" : "REPLY"))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Refresh the case before replying.");
            try {
                jdbc.update(
                        """
UPDATE customer_support_cases SET state=CASE WHEN state='RESOLVED' THEN 'REOPENED'
    WHEN state='WAITING' THEN 'ASSIGNED' ELSE state END,
    needs_staff_since=COALESCE(needs_staff_since,clock_timestamp()),
    version=version+1,updated_at=clock_timestamp() WHERE id=?
""",
                        reference);
            } catch (DuplicateKeyException duplicate) {
                if (!"REOPEN".equals(change.action())) throw duplicate;
                throw new ResponseStatusException(HttpStatus.CONFLICT, ACTIVE_CASE_MESSAGE);
            }
            event(
                    reference,
                    resolved ? "REOPENED" : "CUSTOMER_REPLY",
                    null,
                    message(change.message()),
                    false);
            if (row.get("assigned_staff_id") != null)
                staffAlerts.supportCustomerUpdated(
                        subject.environment(), reference, change.version() + 1);
        } finally {
            MethodTiming.finish(
                    started, CustomerSupportService.class, "customerChange(Subject,UUID,Change)");
        }
    }

    /**
     * Lists one authorized branch queue, or general cases for the owner. Urgent overdue unhandled
     * cases surface in the backup queue without issuing a duplicate notification.
     *
     * @param environment configured environment
     * @param branchId requested branch or null for owner triage
     * @param state optional state filter
     * @param backupOnly include only urgent cases past the configured target
     * @param offset rows already read
     * @return a bounded queue ordered by urgency and oldest waiting case
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> staffCases(
            String environment, Long branchId, String state, boolean backupOnly, int offset) {
        long started =
                MethodTiming.start(
                        CustomerSupportService.class, "staffCases(String,Long,String,boolean,int)");
        try {
            requireQueue(branchId);
            if (state != null && !STATES.contains(state))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            return jdbc.queryForList(
                    """
SELECT c.id AS "reference", c.category,c.state,c.priority,c.version,
       c.created_at AS "createdAt", c.updated_at AS "updatedAt",
       c.assigned_staff_id AS "assignedStaffId", c.needs_staff_since AS "needsStaffSince",
       o.order_number AS "orderNumber",
       COALESCE(c.priority='URGENT' AND c.needs_staff_since<=clock_timestamp()-make_interval(mins=>?),false)
           AS "backupRequired"
FROM customer_support_cases c LEFT JOIN orders o ON o.id=c.order_id
WHERE c.environment=? AND c.branch_id IS NOT DISTINCT FROM ?::bigint
  AND (?::varchar IS NULL OR c.state=?)
  AND (NOT ? OR (c.priority='URGENT' AND c.needs_staff_since<=clock_timestamp()-make_interval(mins=>?)))
ORDER BY (c.needs_staff_since IS NOT NULL) DESC,c.priority DESC,
         c.needs_staff_since ASC NULLS LAST,c.updated_at DESC,c.id LIMIT 30 OFFSET ?
""",
                    Math.max(1, backupAfterMinutes),
                    environment,
                    branchId,
                    state,
                    state,
                    backupOnly,
                    Math.max(1, backupAfterMinutes),
                    Math.max(0, offset));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportService.class,
                    "staffCases(String,Long,String,boolean,int)");
        }
    }

    /**
     * Counts the current staff member's actionable cases across their live branch permissions. The
     * navigation badge receives no case references or customer details.
     *
     * @param environment configured environment
     * @return assigned cases waiting on this staff member
     */
    @Transactional(readOnly = true)
    public long staffPending(String environment) {
        long started = MethodTiming.start(CustomerSupportService.class, "staffPending(String)");
        try {
            authorization.requirePermission(PermissionName.CUSTOMER_VIEW);
            var staff = authorization.getCurrentStaff();
            return jdbc.queryForObject(
                    """
SELECT count(*) FROM customer_support_cases c
WHERE c.environment=? AND c.assigned_staff_id=? AND c.needs_staff_since IS NOT NULL
  AND (? OR EXISTS (
      SELECT 1 FROM staff_branch_access access
      WHERE access.staff_user_id=? AND access.branch_id=c.branch_id))
""",
                    Long.class,
                    environment,
                    staff.getId(),
                    "OWNER_ADMIN".equals(staff.getRole().getName()),
                    staff.getId());
        } finally {
            MethodTiming.finish(started, CustomerSupportService.class, "staffPending(String)");
        }
    }

    /**
     * Reads the full audit after validating staff access to the case's actual branch.
     *
     * @param environment configured environment
     * @param reference case reference
     * @return case summary and public and internal history
     */
    @Transactional(readOnly = true)
    public Map<String, Object> staffCase(String environment, UUID reference) {
        long started = MethodTiming.start(CustomerSupportService.class, "staffCase(String,UUID)");
        try {
            var row = staffRow(environment, reference, false);
            return Map.of("case", row, "history", history(reference, true));
        } finally {
            MethodTiming.finish(started, CustomerSupportService.class, "staffCase(String,UUID)");
        }
    }

    /**
     * Changes ownership, state or history under the case row lock. Financial state is never written
     * from a support action. Customer notifications use generic copy and a scoped link.
     *
     * @param environment configured environment
     * @param reference case reference
     * @param change version and desired action
     */
    @Transactional
    public void staffChange(String environment, UUID reference, Change change) {
        long started =
                MethodTiming.start(CustomerSupportService.class, "staffChange(String,UUID,Change)");
        try {
            var row = staffRow(environment, reference, true);
            checkVersion(change, row);
            long actor = authorization.getCurrentStaff().getId();
            Long assigned = (Long) row.get("assignedStaffId");
            Long branch = (Long) row.get("branchId");
            String state = (String) row.get("state");
            boolean internal = false;
            String body = null;
            boolean notify = false;
            UUID owner = (UUID) row.get("subjectId");
            String action = change.action();
            if (action == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            switch (action) {
                case "ASSIGN" -> {
                    if ("RESOLVED".equals(state))
                        throw new ResponseStatusException(HttpStatus.CONFLICT);
                    if (assigned != null && assigned != actor)
                        authorization.requirePermission(PermissionName.BRANCH_MANAGE);
                    assigned = actor;
                    state = "ASSIGNED";
                }
                case "ROUTE" -> {
                    if (branch != null || change.branchId() == null || change.branchId() <= 0)
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                    authorization.requireBranchAccess(change.branchId());
                    branch = change.branchId();
                    assigned = null;
                    state = "NEW";
                    internal = true;
                    body = "Routed to branch " + branch;
                }
                case "NOTE" -> {
                    internal = true;
                    body = message(change.message());
                }
                case "REPLY", "RESOLVE", "REOPEN" -> {
                    if (!Objects.equals(assigned, actor))
                        throw new ResponseStatusException(
                                HttpStatus.CONFLICT, "Assign this case to yourself first.");
                    if ("RESOLVED".equals(state) != "REOPEN".equals(action))
                        throw new ResponseStatusException(
                                HttpStatus.CONFLICT, "Refresh the case first.");
                    state =
                            switch (action) {
                                case "REPLY" -> "WAITING";
                                case "RESOLVE" -> "RESOLVED";
                                default -> "REOPENED";
                            };
                    body = message(change.message());
                    notify = true;
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            try {
                jdbc.update(
                        """
UPDATE customer_support_cases SET branch_id=?,assigned_staff_id=?,state=?,version=version+1,
    needs_staff_since=CASE WHEN ? IN ('WAITING','RESOLVED') THEN NULL
        ELSE COALESCE(needs_staff_since,clock_timestamp()) END,updated_at=clock_timestamp()
WHERE id=?
""",
                        branch,
                        assigned,
                        state,
                        state,
                        reference);
            } catch (DuplicateKeyException duplicate) {
                if (!"REOPEN".equals(change.action())) throw duplicate;
                throw new ResponseStatusException(HttpStatus.CONFLICT, ACTIVE_CASE_MESSAGE);
            }
            event(reference, action, actor, body, internal);
            if (notify)
                jdbc.update(
                        """
INSERT INTO customer_notification_events(environment,subject_id,event_key,kind,target_type,target_id,title,message)
VALUES (?,?,?,'SUPPORT_UPDATE','SUPPORT',?,'Support case updated','Open My issues to read the update.')
ON CONFLICT DO NOTHING
""",
                        environment,
                        owner,
                        "support:" + reference + ":" + (change.version() + 1),
                        reference.toString());
        } finally {
            MethodTiming.finish(
                    started, CustomerSupportService.class, "staffChange(String,UUID,Change)");
        }
    }

    /** Reads and authorizes the case's stored branch; writes request an exclusive row lock. */
    private Map<String, Object> staffRow(String environment, UUID reference, boolean lock) {
        long started =
                MethodTiming.start(CustomerSupportService.class, "staffRow(String,UUID,boolean)");
        try {
            var rows =
                    jdbc.queryForList(
                            """
SELECT c.id AS "reference", c.branch_id AS "branchId", c.assigned_staff_id AS "assignedStaffId",
       c.subject_id AS "subjectId", c.state, c.priority, c.category, c.version,
       c.created_at AS "createdAt", c.updated_at AS "updatedAt", o.order_number AS "orderNumber"
FROM customer_support_cases c LEFT JOIN orders o ON o.id=c.order_id
WHERE c.environment=? AND c.id=?
"""
                                    + (lock ? " FOR UPDATE OF c" : ""),
                            environment,
                            reference);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var row = rows.getFirst();
            requireQueue((Long) row.get("branchId"));
            if (!lock) row.remove("subjectId");
            return row;
        } finally {
            MethodTiming.finish(
                    started, CustomerSupportService.class, "staffRow(String,UUID,boolean)");
        }
    }

    /** General cases without a known branch are visible only to the owner. */
    private void requireQueue(Long branchId) {
        long started = MethodTiming.start(CustomerSupportService.class, "requireQueue(Long)");
        try {
            authorization.requirePermission(PermissionName.CUSTOMER_VIEW);
            if (branchId != null) authorization.requireBranchAccess(branchId);
            else if (!"OWNER_ADMIN".equals(authorization.getCurrentStaff().getRole().getName()))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        } finally {
            MethodTiming.finish(started, CustomerSupportService.class, "requireQueue(Long)");
        }
    }

    /** Reads the latest 200 events, keeping internal flags and staff IDs out of customer views. */
    private List<Map<String, Object>> history(UUID reference, boolean staff) {
        long started = MethodTiming.start(CustomerSupportService.class, "history(UUID,boolean)");
        try {
            return jdbc.queryForList(
                            "SELECT id,action,message,recorded_at AS \"recordedAt\""
                                    + (staff ? ",internal,staff_id AS \"staffId\"" : "")
                                    + " FROM customer_support_case_events WHERE case_id=?"
                                    + (staff ? "" : " AND NOT internal")
                                    + " ORDER BY id DESC LIMIT 200",
                            reference)
                    .reversed();
        } finally {
            MethodTiming.finish(started, CustomerSupportService.class, "history(UUID,boolean)");
        }
    }

    /** Appends the case audit in the same transaction as the corresponding state change. */
    private void event(
            UUID reference, String action, Long actor, String message, boolean internal) {
        long started =
                MethodTiming.start(
                        CustomerSupportService.class, "event(UUID,String,Long,String,boolean)");
        try {
            jdbc.update(
                    """
INSERT INTO customer_support_case_events(case_id,action,staff_id,message,internal) VALUES (?,?,?,?,?)
""",
                    reference,
                    action,
                    actor,
                    message,
                    internal);
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportService.class,
                    "event(UUID,String,Long,String,boolean)");
        }
    }

    /** Rejects stale actions before writing a message, notification or case status. */
    private void checkVersion(Change change, Map<String, Object> stored) {
        long started =
                MethodTiming.start(
                        CustomerSupportService.class, "checkVersion(Change,Map<String,Object>)");
        try {
            if (change == null || change.version() != ((Number) stored.get("version")).longValue())
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "The case changed. Refresh and try again.");
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportService.class,
                    "checkVersion(Change,Map<String,Object>)");
        }
    }

    /** Validates the bounded text stored in the support audit. */
    private String message(String value) {
        long started = MethodTiming.start(CustomerSupportService.class, "message(String)");
        try {
            if (value == null || value.isBlank() || value.strip().length() > 2000)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Enter a message of 1 to 2000 characters.");
            return value.strip();
        } finally {
            MethodTiming.finish(started, CustomerSupportService.class, "message(String)");
        }
    }
}
