package org.commonlink.util

import org.commonlink.dto.CampaignDonorSort
import org.commonlink.dto.DonorDonationSort
import org.commonlink.dto.HelloAssoLinkAttemptSort
import org.commonlink.service.accounting.AccountingSortKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.data.domain.Sort

/**
 * [SortParams] and [PageParams]: the one parser of `sort` / `direction` and the one validator of `page` / `size` and
 * `offset` / `limit` shared by every sorted list endpoint. Every refusal is an [IllegalArgumentException] (HTTP 400).
 */
class ListParamsTest {

    @Test
    fun `key matches the wire name case-insensitively, ignoring surrounding blanks`() {
        assertEquals(HelloAssoLinkAttemptSort.ORGANIZATION_RNA, SortParams.key<HelloAssoLinkAttemptSort>("organization_rna"))
        assertEquals(HelloAssoLinkAttemptSort.ORGANIZATION_RNA, SortParams.key<HelloAssoLinkAttemptSort>(" Organization_RNA "))
        assertEquals(DonorDonationSort.PROJECT, SortParams.key<DonorDonationSort>("PROJECT"))
        assertEquals(CampaignDonorSort.COUNT, SortParams.key<CampaignDonorSort>("count"))
        assertEquals(AccountingSortKey.OP, SortParams.key<AccountingSortKey>("Op"))
    }

    @Test
    fun `key matches the wire name, not the constant name`() {
        // ORGANIZATION_RNA's wire name is organization_rna; a key of another enum is not accepted either.
        assertThrows<IllegalArgumentException> { SortParams.key<HelloAssoLinkAttemptSort>("organization-rna") }
        assertThrows<IllegalArgumentException> { SortParams.key<CampaignDonorSort>("project") }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "label", "date;drop", "date\nforged"])
    fun `key refuses any other value`(value: String) {
        val ex = assertThrows<IllegalArgumentException> { SortParams.key<AccountingSortKey>(value) }
        assertEquals("Invalid sort: $value", ex.message)
    }

    @ParameterizedTest
    @CsvSource("asc, ASC", "ASC, ASC", " Desc , DESC", "desc, DESC")
    fun `direction parses asc and desc case-insensitively`(value: String, expected: Sort.Direction) {
        assertEquals(expected, SortParams.direction(value))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "up", "ascending", "descending", "1"])
    fun `direction refuses any other value`(value: String) {
        val ex = assertThrows<IllegalArgumentException> { SortParams.direction(value) }
        assertEquals("Invalid direction: $value", ex.message)
    }

    @Test
    fun `requirePage accepts the bounds`() {
        assertDoesNotThrow { PageParams.requirePage(0, 1, 100) }
        assertDoesNotThrow { PageParams.requirePage(3, 100, 100) }
        assertDoesNotThrow { PageParams.requirePage(Int.MAX_VALUE, 1, 100) }
    }

    @ParameterizedTest
    @CsvSource("-1, 20", "0, 0", "0, -5", "0, 101", "2147483647, 2", "21474837, 100")
    fun `requirePage refuses a negative page, a size outside 1 to max, or an offset beyond Int`(page: Int, size: Int) {
        assertThrows<IllegalArgumentException> { PageParams.requirePage(page, size, 100) }
    }

    @Test
    fun `requireSlice accepts the bounds and refuses anything else`() {
        assertDoesNotThrow { PageParams.requireSlice(0, 1, 100) }
        assertDoesNotThrow { PageParams.requireSlice(Int.MAX_VALUE, 100, 100) }
        assertThrows<IllegalArgumentException> { PageParams.requireSlice(-1, 20, 100) }
        assertThrows<IllegalArgumentException> { PageParams.requireSlice(0, 0, 100) }
        assertThrows<IllegalArgumentException> { PageParams.requireSlice(0, 101, 100) }
    }
}
