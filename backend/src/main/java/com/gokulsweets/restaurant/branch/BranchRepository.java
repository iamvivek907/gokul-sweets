package com.gokulsweets.restaurant.branch;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** Persistence operations for branch records. */
public interface BranchRepository extends JpaRepository<Branch, Long> {

    /**
     * Locks fee branch.
     *
     * @param id the id
     * @return the lock fee branch result
     */
    @org.springframework.data.jpa.repository.Lock(
            jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select b from Branch b where b.id=:id")
    Optional<Branch> lockFeeBranch(@org.springframework.data.repository.query.Param("id") Long id);

    /**
     * Finds by code.
     *
     * @param code the code
     * @return the find by code result
     */
    Optional<Branch> findByCode(String code);

    /**
     * Finds by id and active true.
     *
     * @param id the id
     * @return the find by id and active true result
     */
    Optional<Branch> findByIdAndActiveTrue(Long id);

    /**
     * Finds by active true order by name asc.
     *
     * @return the find by active true order by name asc result
     */
    List<Branch> findByActiveTrueOrderByNameAsc();

    /**
     * Checks whether an unattended paid order paused new branch checkout.
     *
     * @param id branch identifier
     * @return whether a manager must resume checkout
     */
    @org.springframework.data.jpa.repository.Query(
            value =
                    "SELECT EXISTS (SELECT 1 FROM branch_order_acceptance_settings"
                            + " WHERE branch_id=:id AND paused_at IS NOT NULL)",
            nativeQuery = true)
    boolean isOrderAcceptancePaused(@org.springframework.data.repository.query.Param("id") Long id);

    /**
     * Checks for orders and trip manifests which still rely on the existing branch location. Call
     * while holding the branch row's exclusive lock.
     */
    @org.springframework.data.jpa.repository.Query(
            value =
                    """
SELECT EXISTS (
 SELECT 1 FROM orders WHERE branch_id=:id AND fulfillment_type='DELIVERY'
 AND order_status IN ('PENDING_PAYMENT','CONFIRMED','PREPARING','READY_FOR_PICKUP',
                      'READY_FOR_DELIVERY','OUT_FOR_DELIVERY')
) OR EXISTS (
 SELECT 1 FROM delivery_trips WHERE branch_id=:id AND state IN ('OFFERED','ACCEPTED','IN_PROGRESS')
)
""",
            nativeQuery = true)
    boolean hasUnfinishedDeliveryWork(
            @org.springframework.data.repository.query.Param("id") Long id);
}
