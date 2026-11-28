package org.commonlink.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Attachment of an operation to a budget section: the account starts with the section code, longest wins. */
class BudgetSectionMatcherTest {

    @Test
    fun `account is the part of the type code before the dash`() {
        assertThat(BudgetSectionMatcher.accountOf("606-mat")).isEqualTo("606")
        assertThat(BudgetSectionMatcher.accountOf("7541")).isEqualTo("7541")
        assertThat(BudgetSectionMatcher.accountOf(" 62-loc ")).isEqualTo("62")
    }

    @Test
    fun `a 3-digit preset account goes to its 2-digit section`() {
        assertThat(BudgetSectionMatcher.sectionFor("606-mat", listOf("60", "64"))).isEqualTo("60")
    }

    @Test
    fun `the longest matching section code wins`() {
        assertThat(BudgetSectionMatcher.sectionFor("625-dep", listOf("62", "625", "6"))).isEqualTo("625")
        assertThat(BudgetSectionMatcher.sectionFor("623-pub", listOf("62", "625"))).isEqualTo("62")
    }

    @Test
    fun `no matching section and blank codes give null`() {
        assertThat(BudgetSectionMatcher.sectionFor("641-rem", listOf("60", "62"))).isNull()
        assertThat(BudgetSectionMatcher.sectionFor("641-rem", listOf("", " "))).isNull()
        assertThat(BudgetSectionMatcher.sectionFor("7541", listOf("74"))).isNull()
    }
}
