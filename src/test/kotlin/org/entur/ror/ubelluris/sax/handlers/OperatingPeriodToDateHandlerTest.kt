package org.entur.ror.ubelluris.sax.handlers

import org.assertj.core.api.Assertions.assertThat
import org.entur.netex.tools.lib.output.DelegatingXMLElementWriter
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.xml.sax.helpers.AttributesImpl

class OperatingPeriodToDateHandlerTest {
    private val handler = OperatingPeriodToDateHandler()
    private val writer = mock<DelegatingXMLElementWriter>()

    @Test
    fun shouldWriteLastSecondOfDayBeforeMidnightToDate() {
        writeOperatingPeriod(toDateParts = listOf("2027-03-04T00:00:00"))

        assertThat(writtenText()).isEqualTo("2027-03-03T23:59:59")
    }

    @Test
    fun shouldWriteLastSecondOfDayBeforeToDateThatSaxGivesInSeveralParts() {
        writeOperatingPeriod(toDateParts = listOf("2026-12-", "12T00:00:00"))

        assertThat(writtenText()).isEqualTo("2026-12-11T23:59:59")
    }

    @Test
    fun shouldSubtractOneSecondFromToDateWithTimeOtherThanMidnight() {
        writeOperatingPeriod(toDateParts = listOf("2027-03-04T12:30:00"))

        assertThat(writtenText()).isEqualTo("2027-03-04T12:29:59")
    }

    @Test
    fun shouldWriteStartAndEndOfOperatingPeriodAndToDate() {
        writeOperatingPeriod(toDateParts = listOf("2027-03-04T00:00:00"))

        argumentCaptor<String>().apply {
            verify(writer, times(2)).startElement(any(), capture(), any(), any())
            assertThat(allValues).containsExactly("OperatingPeriod", "ToDate")
        }
        argumentCaptor<String>().apply {
            verify(writer, times(2)).endElement(any(), capture(), any())
            assertThat(allValues).containsExactly("ToDate", "OperatingPeriod")
        }
    }

    // In the export, the handler gets only the OperatingPeriod and its ToDate. The other children go to the default writer.
    private fun writeOperatingPeriod(toDateParts: List<String>) {
        val operatingPeriodAttributes = AttributesImpl().apply { addAttribute("", "id", "id", "CDATA", "SE:100:OperatingPeriod:1") }
        handler.startElement(NETEX_URI, "OperatingPeriod", "OperatingPeriod", operatingPeriodAttributes, writer)
        handler.startElement(NETEX_URI, "ToDate", "ToDate", AttributesImpl(), writer)
        toDateParts.forEach { handler.characters(it.toCharArray(), 0, it.length, writer) }
        handler.endElement(NETEX_URI, "ToDate", "ToDate", writer)
        handler.endElement(NETEX_URI, "OperatingPeriod", "OperatingPeriod", writer)
    }

    private fun writtenText(): String =
        argumentCaptor<CharArray, Int, Int>().run {
            verify(writer, atLeastOnce()).characters(first.capture(), second.capture(), third.capture())
            first.allValues.indices.joinToString("") { index ->
                String(first.allValues[index], second.allValues[index], third.allValues[index])
            }
        }

    private companion object {
        const val NETEX_URI = "http://www.netex.org.uk/netex"
    }
}
