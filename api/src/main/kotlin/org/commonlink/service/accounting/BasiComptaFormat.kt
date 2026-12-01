package org.commonlink.service.accounting

/**
 * Constants of the BasiCompta import format (accounting-export sprint, §0.6). Single server-side source: the export
 * engine splits files with them (EXP-6) and the accounting summary exposes [OPERATIONS_PER_FILE] to the front end,
 * which never duplicates the number.
 */
object BasiComptaFormat {

    /**
     * Maximum number of rows of one BasiCompta file, header included (sprint decision, §0.6). Beyond that, the
     * operations are split into several files delivered in one `.zip`, to be imported in order.
     */
    const val ROWS_PER_FILE_WITH_HEADER = 899

    /** Maximum number of operations (data rows) per BasiCompta file: [ROWS_PER_FILE_WITH_HEADER] minus the header. */
    const val OPERATIONS_PER_FILE = ROWS_PER_FILE_WITH_HEADER - 1

    /**
     * Number of BasiCompta files for [operationCount] operations: `ceil(operationCount / OPERATIONS_PER_FILE)`, 0 when
     * there is no operation (nothing is produced).
     */
    fun fileCount(operationCount: Int): Int =
        if (operationCount <= 0) 0 else (operationCount + OPERATIONS_PER_FILE - 1) / OPERATIONS_PER_FILE
}
