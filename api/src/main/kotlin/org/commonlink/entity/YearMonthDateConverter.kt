package org.commonlink.entity

import jakarta.persistence.AttributeConverter
import jakarta.persistence.Converter
import java.time.LocalDate
import java.time.YearMonth

/**
 * Persists a [YearMonth] as the first day of that month in a `DATE` column (`billing_invoices.period_month`, whose CHECK
 * refuses any other day). Reading a date that is not a first day keeps its month.
 */
@Converter
class YearMonthDateConverter : AttributeConverter<YearMonth, LocalDate> {

    /** The first day of [attribute], or null. */
    override fun convertToDatabaseColumn(attribute: YearMonth?): LocalDate? = attribute?.atDay(1)

    /** The month of [dbData], or null. */
    override fun convertToEntityAttribute(dbData: LocalDate?): YearMonth? = dbData?.let(YearMonth::from)
}
