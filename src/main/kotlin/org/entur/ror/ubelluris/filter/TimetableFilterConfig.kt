package org.entur.ror.ubelluris.filter

import org.entur.netex.tools.lib.NetexProcessor
import org.entur.netex.tools.lib.config.FilterConfig
import org.entur.netex.tools.lib.config.FilterConfigBuilder
import org.entur.netex.tools.lib.output.XMLElementHandler
import org.entur.netex.tools.lib.report.FilterReport
import org.entur.ror.ubelluris.config.CliConfig
import org.entur.ror.ubelluris.model.NetexTypes
import org.entur.ror.ubelluris.model.SalesData
import org.entur.ror.ubelluris.sales.SalesEnrichmentPlanner
import org.entur.ror.ubelluris.sax.handlers.BookWhenFilterHandler
import org.entur.ror.ubelluris.sax.handlers.EmptyMembersFilterHandler
import org.entur.ror.ubelluris.sax.handlers.OperatingPeriodToDateHandler
import org.entur.ror.ubelluris.sax.handlers.PublicationTimestampHandler
import org.entur.ror.ubelluris.sax.handlers.SalesOperatingDaysHandler
import org.entur.ror.ubelluris.sax.handlers.ServiceJourneyInterchangeDeduplicationHandler
import org.entur.ror.ubelluris.sax.handlers.ServiceJourneySalesHandler
import org.entur.ror.ubelluris.sax.handlers.StopPointInJourneyPatternBoardingAlightingHandler
import org.entur.ror.ubelluris.sax.handlers.TimetabledPassingTimeIdHandler
import org.entur.ror.ubelluris.sax.handlers.VersionRefNormalizerHandler
import org.entur.ror.ubelluris.sax.plugins.JourneyPatternStopPointCollectorPlugin
import org.entur.ror.ubelluris.sax.plugins.LineFilteringRepository
import org.entur.ror.ubelluris.sax.plugins.LineOperatorEnricher
import org.entur.ror.ubelluris.sax.plugins.LinePublicCodeFilterPlugin
import org.entur.ror.ubelluris.sax.plugins.LineTransportModeFilterPlugin
import org.entur.ror.ubelluris.sax.plugins.SalesMatchDataCollector
import org.entur.ror.ubelluris.sax.plugins.SalesMatchRepository
import org.entur.ror.ubelluris.sax.plugins.ServiceJourneyInterchangeCollectorPlugin
import org.entur.ror.ubelluris.sax.plugins.TransportModeToLocalScheduledStopPointMapper
import org.entur.ror.ubelluris.sax.plugins.VersionRefNormalizerPlugin
import org.entur.ror.ubelluris.sax.selectors.entities.CascadingLineRemovalSelector
import org.entur.ror.ubelluris.sax.selectors.entities.ConvertedServiceJourneyCalendarPruningSelector
import java.io.File

class TimetableFilterConfig(
    cliConfig: CliConfig,
    provider: String,
    salesData: SalesData,
) : FilterProfileConfiguration {
    private val features = cliConfig.timetableFilterFeatures

    /** The sales steps run only for a provider that has a sales patch, so other providers skip the sales collection. */
    val useSalesData = features.useSalesData && cliConfig.salesPatchCarriers(provider).isNotEmpty()

    val transportModeToLocalScheduledStopPointMapper = TransportModeToLocalScheduledStopPointMapper(cliConfig.transportModes)
    val interchangeCollectorPlugin = ServiceJourneyInterchangeCollectorPlugin()
    val journeyPatternStopPointCollectorPlugin = JourneyPatternStopPointCollectorPlugin()
    val lineOperatorEnricher = LineOperatorEnricher()
    val versionRefNormalizerPlugin = VersionRefNormalizerPlugin()
    val salesMatchRepository = SalesMatchRepository()
    private val salesMatchDataCollector = SalesMatchDataCollector(salesMatchRepository)
    private val salesEnrichmentPlanner = SalesEnrichmentPlanner(salesData, cliConfig.salesAuthorityNumberPriority)
    private val serviceJourneySalesHandler = ServiceJourneySalesHandler(salesMatchRepository)
    private val salesOperatingDaysHandler = SalesOperatingDaysHandler(salesMatchRepository)

    private val selectionDependents: List<SelectionDependent> =
        buildList {
            if (useSalesData) add(salesMatchRepository)
        }

    private val linePublicCodeRegexPatterns =
        listOf(
            Regex("\\s*(NO\\s*\\d+(?:\\s*[,/]\\s*\\d+)*\\s*[,/]?)\\s*"),
        )

    val lineFilteringRepository = LineFilteringRepository()
    val linePublicCodeFilterPlugin =
        LinePublicCodeFilterPlugin(
            regexPatterns = linePublicCodeRegexPatterns,
            repository = lineFilteringRepository,
        )
    val lineTransportModeFilterPlugin =
        LineTransportModeFilterPlugin(
            transportModesToRemove = cliConfig.lineTransportModesToRemove.toSet(),
            repository = lineFilteringRepository,
        )

    /**
     * Filters the NeTEx files in [inputDir] into [targetDir]. Runs the steps one by one, and the repositories are
     * the only connection between them:
     * 1. Collect: plugins write the collected data into the repositories.
     * 2. Enrich: the planner writes the sales enrichment into the repository.
     * 3. Select: entity selectors read the repositories.
     * 4. Apply the selection: the repositories keep only the data of the selected entities.
     * 5. Write: handlers read the repositories.
     */
    fun run(
        inputDir: File,
        targetDir: File,
    ): FilterReport {
        val netexProcessor = NetexProcessor(filterConfig = build())
        netexProcessor.buildEntityModel(inputDir)
        if (useSalesData) {
            salesMatchRepository.salesEnrichment = salesEnrichmentPlanner.plan(salesMatchRepository)
        }
        val (entitySelection, refSelection) = netexProcessor.selectEntities()
        selectionDependents.forEach { it.updateBasedOnSelection(entitySelection, refSelection) }
        return netexProcessor.exportToFiles(inputDir, targetDir, entitySelection, refSelection)
    }

    override fun build(): FilterConfig {
        val handlerMap = mutableMapOf<String, XMLElementHandler>()

        if (features.publicationTimestamp) {
            handlerMap["/PublicationDelivery/PublicationTimestamp"] = PublicationTimestampHandler()
        }

        if (features.bookWhenFilter) {
            handlerMap[
                "/PublicationDelivery/dataObjects/CompositeFrame/frames/TimetableFrame/vehicleJourneys" +
                    "/ServiceJourney/FlexibleServiceProperties/BookWhen",
            ] = BookWhenFilterHandler()
        }

        if (features.versionRefNormalizer) {
            val versionRefNormalizerHandler = VersionRefNormalizerHandler(versionRefNormalizerPlugin.registry)
            // remember to also update plugins supported element types
            handlerMap[
                "/PublicationDelivery/dataObjects/CompositeFrame/frames/TimetableFrame/vehicleJourneys" +
                    "/ServiceJourney/trainNumbers/TrainNumberRef",
            ] = versionRefNormalizerHandler
            handlerMap[
                "/PublicationDelivery/dataObjects/CompositeFrame/frames/ResourceFrame/vehicles" +
                    "/Vehicle/VehicleTypeRef",
            ] = versionRefNormalizerHandler
        }

        if (features.timetabledPassingTimeId) {
            handlerMap[
                "/PublicationDelivery/dataObjects/CompositeFrame/frames/TimetableFrame/vehicleJourneys" +
                    "/ServiceJourney/passingTimes/TimetabledPassingTime",
            ] = TimetabledPassingTimeIdHandler()
        }

        if (useSalesData) {
            ServiceJourneySalesHandler.handledPaths.forEach { path ->
                handlerMap[path] = serviceJourneySalesHandler
            }
            SalesOperatingDaysHandler.handledPaths.forEach { path ->
                handlerMap[path] = salesOperatingDaysHandler
            }
        }

        if (features.inclusiveOperatingPeriodToDate) {
            val operatingPeriodToDateHandler = OperatingPeriodToDateHandler()
            OperatingPeriodToDateHandler.handledPaths.forEach { path ->
                handlerMap[path] = operatingPeriodToDateHandler
            }
        }

        if (features.interchangeDeduplication) {
            registerInterchangeDeduplication(handlerMap)
        }

        if (features.firstAndLastStopBoardingAlighting) {
            registerBoardingAlighting(handlerMap)
        }

        if (features.emptyGroupOfStopPlacesMembersFilter) {
            registerEmptyGroupOfStopPlacesMembersFilter(handlerMap)
        }

        val plugins =
            buildList {
                if (useSalesData) add(salesMatchDataCollector)
                if (features.versionRefNormalizer) add(versionRefNormalizerPlugin)
                if (features.transportModeToLocalScheduledStopPoint) add(transportModeToLocalScheduledStopPointMapper)
                if (features.interchangeDeduplication) add(interchangeCollectorPlugin)
                if (features.firstAndLastStopBoardingAlighting) add(journeyPatternStopPointCollectorPlugin)
                if (features.lineOperatorEnricher) add(lineOperatorEnricher)
                if (features.lineRemovalBasedOnPublicCodes) add(linePublicCodeFilterPlugin)
                if (features.lineRemovalBasedOnTransportMode) add(lineTransportModeFilterPlugin)
            }

        val lineRemovalEnabled =
            features.lineRemovalBasedOnPublicCodes || features.lineRemovalBasedOnTransportMode

        val entitySelectors =
            buildList {
                if (lineRemovalEnabled) add(CascadingLineRemovalSelector(lineFilteringRepository))
                if (useSalesData) add(ConvertedServiceJourneyCalendarPruningSelector(salesMatchRepository))
            }

        val skipElements =
            buildList {
                if (features.skipTopographicPlaceCountryRef) {
                    add("/PublicationDelivery/dataObjects/SiteFrame/topographicPlaces/TopographicPlace/CountryRef")
                }
                if (features.skipRequestStop) {
                    add(
                        "/PublicationDelivery/dataObjects/CompositeFrame/frames/ServiceFrame/journeyPatterns/JourneyPattern/pointsInSequence/StopPointInJourneyPattern/RequestStop",
                    )
                    add(
                        "/PublicationDelivery/dataObjects/ServiceFrame/journeyPatterns/JourneyPattern/pointsInSequence/StopPointInJourneyPattern/RequestStop",
                    )
                }
            }

        val unreferencedEntitiesToPrune =
            if (features.pruneUnreferencedEntities) {
                buildSet {
                    // cleans up after line removal
                    if (lineRemovalEnabled) add("DestinationDisplay")
                    // cleans up authorities that do not provide contact details
                    addAll(listOf("Authority", "Operator", "Network"))
                }
            } else {
                emptySet()
            }

        return FilterConfigBuilder()
            .withPlugins(plugins)
            .withEntitySelectors(entitySelectors)
            .withSkipElements(skipElements)
            .withCustomElementHandlers(handlerMap)
            .withRemovePrivateData(false)
            .withPreserveComments(false)
            .withUseSelfClosingTagsWhereApplicable(true)
            .withPruneReferences(false)
            .withUnreferencedEntitiesToPrune(unreferencedEntitiesToPrune)
            .build()
    }

    private fun registerInterchangeDeduplication(handlerMap: MutableMap<String, XMLElementHandler>) {
        val baseInterchangePath =
            "/PublicationDelivery/dataObjects/CompositeFrame/frames/TimetableFrame/journeyInterchanges/ServiceJourneyInterchange"

        val interchangeDeduplicationHandler = ServiceJourneyInterchangeDeduplicationHandler(interchangeCollectorPlugin)

        // List of all possible child elements of ServiceJourneyInterchange according to NeTEx schema
        // Source: NeTEx Part 1, Section 6.4 - Interchange (Connection) elements
        // Reference: https://www.netex-cen.eu/
        //
        // NOTE: If the NeTEx schema adds new child elements to ServiceJourneyInterchange,
        // they MUST be added to this list to ensure proper deduplication.
        // Missing elements will be written even for duplicate ServiceJourneyInterchange elements.
        // TODO: find a way to skip entire ServiceJourneyInterchange element without having to register all child elements explicitly.
        val serviceJourneyInterchangeChildElements =
            listOf(
                // Core properties
                "Priority",
                "Guaranteed",
                "Advertised",
                "Planned",
                "StaySeated",
                // Timing properties
                "MaximumWaitTime",
                "StandardWaitTime",
                "MaximumAutomaticWaitTime",
                "StandardTransferTime",
                "MinimumTransferTime",
                "MaximumTransferTime",
                // Reference properties
                "FromPointRef",
                "ToPointRef",
                "FromJourneyRef",
                "ToJourneyRef",
                // Descriptive properties
                "Description",
                "PrivateCode",
            )

        handlerMap[baseInterchangePath] = interchangeDeduplicationHandler
        // need to handle all child elements of ServiceJourneyInterchange to not leave dangling children
        serviceJourneyInterchangeChildElements.forEach { childElement ->
            handlerMap["$baseInterchangePath/$childElement"] = interchangeDeduplicationHandler
        }
    }

    private fun registerBoardingAlighting(handlerMap: MutableMap<String, XMLElementHandler>) {
        val boardingAlightingHandler =
            StopPointInJourneyPatternBoardingAlightingHandler(journeyPatternStopPointCollectorPlugin)
        listOf(
            "/PublicationDelivery/dataObjects/CompositeFrame/frames/ServiceFrame/journeyPatterns/JourneyPattern",
            "/PublicationDelivery/dataObjects/ServiceFrame/journeyPatterns/JourneyPattern",
        ).forEach { journeyPatternPath ->
            val stopPointPath = "$journeyPatternPath/pointsInSequence/StopPointInJourneyPattern"
            handlerMap[journeyPatternPath] = boardingAlightingHandler
            handlerMap[stopPointPath] = boardingAlightingHandler
            handlerMap["$stopPointPath/${NetexTypes.FOR_ALIGHTING}"] = boardingAlightingHandler
            handlerMap["$stopPointPath/${NetexTypes.FOR_BOARDING}"] = boardingAlightingHandler
        }
    }

    private fun registerEmptyGroupOfStopPlacesMembersFilter(handlerMap: MutableMap<String, XMLElementHandler>) {
        val groupOfStopPlacesMembersPath =
            "/PublicationDelivery/dataObjects/SiteFrame/groupsOfStopPlaces/GroupOfStopPlaces/members"
        val emptyMembersFilterHandler = EmptyMembersFilterHandler()
        handlerMap[groupOfStopPlacesMembersPath] = emptyMembersFilterHandler
        // child elements must use the same handler so that the buffered members start tag is written before them.
        // NOTE: If new child element types are allowed in GOSP members, they MUST be added here,
        // otherwise they will be written without the enclosing members start tag.
        listOf("StopPlaceRef", "TaxiRankRef").forEach { childElement ->
            handlerMap["$groupOfStopPlacesMembersPath/$childElement"] = emptyMembersFilterHandler
        }
    }
}
