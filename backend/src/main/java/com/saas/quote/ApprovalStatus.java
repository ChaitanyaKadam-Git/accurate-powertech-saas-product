package com.saas.quote;

/** Where a quotation is in the approval step. Only an APPROVED one can be downloaded as the final PDF or sent. */
public enum ApprovalStatus {
    DRAFT,          // still being written, or changed after it was submitted / approved
    PENDING,        // waiting for a person with the "Approve" right
    SENT_BACK,      // returned with a reason; corrected and submitted again
    APPROVED
}
