package com.gokulsweets.restaurant.printing.repository;

import com.gokulsweets.restaurant.printing.entity.PrintJob;
import com.gokulsweets.restaurant.printing.enums.PrintJobPurpose;
import com.gokulsweets.restaurant.printing.enums.PrintJobStatus;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Persistence operations for print job records. */
public interface PrintJobRepository extends JpaRepository<PrintJob, Long> {

    /** Checks whether an automatic ticket's kitchen preparation has been superseded. */
    @Query(
            value = "SELECT EXISTS(SELECT 1 FROM obsolete_preparation_print_jobs WHERE id=:id)",
            nativeQuery = true)
    boolean isObsoletePreparation(@Param("id") Long id);

    /** Retains the exact claim staff resolved so its agent can release a held local ticket. */
    @Modifying
    @Query(
            value =
                    """
INSERT INTO print_claim_staff_resolution_receipts(print_job_id, claim_token, agent_id)
VALUES (:id, :token, :agent)
ON CONFLICT (print_job_id, claim_token) DO NOTHING
""",
            nativeQuery = true)
    void recordStaffResolution(
            @Param("id") Long id, @Param("token") String token, @Param("agent") String agent);

    /** Checks proof for the original agent and claim, independently of the current job status. */
    @Query(
            value =
                    """
                    SELECT EXISTS (SELECT 1 FROM print_claim_staff_resolution_receipts
                    WHERE print_job_id=:id AND claim_token=:token AND agent_id=:agent)
                    """,
            nativeQuery = true)
    boolean hasStaffResolution(
            @Param("id") Long id, @Param("token") String token, @Param("agent") String agent);

    /** Locks a job so acknowledgements serialize with other acknowledgements and claims. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select job from PrintJob job where job.id = :id")
    Optional<PrintJob> findForAcknowledgement(@Param("id") Long id);

    /**
     * Finds by kot id and purpose.
     *
     * @param kotId the kot id
     * @param purpose the purpose
     * @return the find by kot id and purpose result
     */
    Optional<PrintJob> findByKotIdAndPurpose(Long kotId, PrintJobPurpose purpose);

    /**
     * Counts by branch id and status.
     *
     * @param branchId the branch id
     * @param status the status
     * @return the count by branch id and status result
     */
    long countByBranchIdAndStatus(Long branchId, PrintJobStatus status);
}
