package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.ExploreHistograms
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.ExploreTablePage
import dev.ruurd.photos.domain.model.LocationDetails
import dev.ruurd.photos.domain.model.VisitedPlace
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.StateFlow

interface ExploreRepository {
    val visitedPlaces: StateFlow<ImmutableList<VisitedPlace>?>
    val histograms: StateFlow<ExploreHistograms?>

    suspend fun ensureVisitedPlacesLoaded(force: Boolean = false): Result<ImmutableList<VisitedPlace>>

    suspend fun ensureHistogramsLoaded(force: Boolean = false): Result<ExploreHistograms>

    suspend fun getLocationDetails(locationKey: String, force: Boolean = false): Result<LocationDetails>

    suspend fun getExploreTable(
        sortField: ExploreSortField = ExploreSortField.DATE,
        direction: SortDirection = sortField.defaultDirection,
        limit: Int = DEFAULT_EXPLORE_TABLE_LIMIT,
        offset: Int = 0,
        includeTotal: Boolean = offset == 0,
    ): Result<ExploreTablePage>

    fun clearInMemoryState()

    companion object {
        const val DEFAULT_EXPLORE_TABLE_LIMIT = 50
        const val MAX_CACHED_LOCATIONS = 10
    }
}
