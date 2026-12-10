package org.entur.ror.ubelluris.sax.handlers

import org.entur.netex.tools.lib.output.DelegatingXMLElementWriter
import org.entur.netex.tools.lib.output.XMLElementHandler
import org.slf4j.LoggerFactory
import org.xml.sax.Attributes
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Changes OperatingPeriod/ToDate from exclusive, as specified by Samtrafiken, to inclusive, as specified by Entur.
 * Example: FromDate 2027-03-03T00:00:00 and ToDate 2027-03-04T00:00:00 is one day, so the output should be FromDate 2027-03-03T00:00:00 and ToDate 2027-03-03T23:59:59.
 *
 * It only changes the written XML. The collected calendar keeps the exclusive ToDate of the input.
 * The output ToDate is always one second before the exclusive ToDate:
 * - ToDate at 00:00:00: the output ToDate is 23:59:59 on the day before. All known input data has this time.
 * - ToDate at another time: the output ToDate is also one second earlier, and it logs an error, to verify the unexpected data is handled correctly.
 * It does not compare ToDate with FromDate. Antu reports an empty period, because its output ToDate is before its FromDate.
 */
class OperatingPeriodToDateHandler : XMLElementHandler {
    companion object {
        private const val OPERATING_PERIOD = "OperatingPeriod"
        private const val TO_DATE = "ToDate"
        private const val OPERATING_PERIOD_PATH =
            "/PublicationDelivery/dataObjects/CompositeFrame/frames/ServiceCalendarFrame/operatingPeriods/$OPERATING_PERIOD"

        /** The OperatingPeriod gives the id for the error log, and ToDate is changed. */
        val handledPaths = listOf(OPERATING_PERIOD_PATH, "$OPERATING_PERIOD_PATH/$TO_DATE")
    }

    private val logger = LoggerFactory.getLogger(javaClass)

    private var currentElementName: String? = null
    private val toDateText = StringBuilder()
    private var operatingPeriodId: String? = null

    override fun startElement(
        uri: String?,
        localName: String?,
        qName: String?,
        attributes: Attributes?,
        writer: DelegatingXMLElementWriter,
    ) {
        val elementName = elementNameOf(localName, qName)
        currentElementName = elementName
        when (elementName) {
            OPERATING_PERIOD -> operatingPeriodId = attributes?.getValue("id")
            TO_DATE -> toDateText.clear()
        }
        writer.startElement(uri, localName, qName, attributes)
    }

    override fun characters(
        ch: CharArray?,
        start: Int,
        length: Int,
        writer: DelegatingXMLElementWriter,
    ) {
        if (currentElementName == TO_DATE) {
            // SAX can give the text in several parts, so ToDate is written when the element ends
            ch?.let { toDateText.appendRange(it, start, start + length) }
        } else {
            writer.characters(ch, start, length)
        }
    }

    override fun endElement(
        uri: String?,
        localName: String?,
        qName: String?,
        writer: DelegatingXMLElementWriter,
    ) {
        if (elementNameOf(localName, qName) == TO_DATE) {
            val text = inclusiveToDateText(toDateText.toString().trim())
            writer.characters(text.toCharArray(), 0, text.length)
        }
        currentElementName = null
        writer.endElement(uri, localName, qName)
    }

    private fun inclusiveToDateText(exclusiveToDateText: String): String {
        val exclusiveToDate = LocalDateTime.parse(exclusiveToDateText)
        if (exclusiveToDate.toLocalTime() != LocalTime.MIDNIGHT) {
            logger.error(
                "OperatingPeriod {} has exclusive ToDate {} with a time other than 00:00:00. " +
                    "All known input uses midnight, so the inclusive conversion is not verified for this case. " +
                    "The output ToDate(inclusive) is one second earlier. " +
                    "Check the input and the published operating days.",
                operatingPeriodId,
                exclusiveToDateText,
            )
        }
        return exclusiveToDate.minusSeconds(1).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
    }
}
