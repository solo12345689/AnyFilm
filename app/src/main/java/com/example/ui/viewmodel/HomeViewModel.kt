package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.MovieDatabase
import com.example.data.model.AniFamGenreItem
import com.example.data.model.CategorySection
import com.example.data.model.MovieSubject
import com.example.data.network.MovieBoxRetrofitClient
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    private val repository = MovieRepository(
        MovieBoxRetrofitClient.getApi(prefs),
        database.movieDao(),
        prefs
    )

    var selectedCategoryTab by mutableStateOf(0)
    var isDashboardLoading by mutableStateOf(false)
    var isCategoryLoading by mutableStateOf(false)
    var isSearching by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var searchPage by mutableStateOf(1)
        private set
    var isSearchLoadingMore by mutableStateOf(false)
        private set
    var canSearchLoadMore by mutableStateOf(true)
        private set

    var aniFamGenres by mutableStateOf<List<AniFamGenreItem>>(emptyList())
    var isLoadingAniFamGenres by mutableStateOf(false)

    private val _trendingMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val trendingMovies: StateFlow<List<MovieSubject>> = _trendingMovies.asStateFlow()

    private val _categoryMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val categoryMovies: StateFlow<List<MovieSubject>> = _categoryMovies.asStateFlow()

    private val _categorySections = MutableStateFlow<List<CategorySection>>(emptyList())
    val categorySections: StateFlow<List<CategorySection>> = _categorySections.asStateFlow()

    private val _searchResults = MutableStateFlow<List<MovieSubject>>(emptyList())
    val searchResults: StateFlow<List<MovieSubject>> = _searchResults.asStateFlow()

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    val categoryCache = mutableMapOf<String, List<MovieSubject>>()
    val categorySectionsCache = mutableMapOf<String, List<CategorySection>>()

    private val currentProviderKey: String
        get() = when {
            prefs.isMxPlayer -> "mxplayer"
            prefs.isCastle -> "castle"
            prefs.isAniFam -> "anifam"
            else -> "moviebox_${prefs.localIso.lowercase().ifEmpty { "in" }}"
        }

    private val defaultMovieBoxCategories = listOf(0 to "Home", 5 to "Series", 8 to "Anime", 18 to "Asian")
    private val defaultAniFamCategories = listOf(0 to "Home")
    private val defaultCastleCategories = listOf(0 to "Home", 2 to "Movies", 1 to "Series", 5 to "Anime")
    private val defaultMxPlayerCategories = listOf(0 to "Home")

    val defaultCategories: List<Pair<Int, String>>
        get() = when {
            prefs.isMxPlayer -> defaultMxPlayerCategories
            prefs.isCastle -> defaultCastleCategories
            prefs.isAniFam -> defaultAniFamCategories
            else -> defaultMovieBoxCategories
        }

    private val _activeCategories = MutableStateFlow(defaultCategories)
    val activeCategories: StateFlow<List<Pair<Int, String>>> = _activeCategories.asStateFlow()

    private var searchJob: Job? = null

    fun clearAllFeeds() {
        _trendingMovies.value = emptyList()
        _categoryMovies.value = emptyList()
        _categorySections.value = emptyList()
        _searchResults.value = emptyList()
        categoryCache.clear()
        categorySectionsCache.clear()
    }

    fun applyFeedSnapshot(
        trending: List<MovieSubject>,
        categories: List<MovieSubject>,
        sections: List<CategorySection>
    ) {
        if (categories.isNotEmpty()) _categoryMovies.value = categories else _categoryMovies.value = emptyList()
        if (sections.isNotEmpty()) _categorySections.value = sections else _categorySections.value = emptyList()
        if (trending.isNotEmpty()) _trendingMovies.value = trending else _trendingMovies.value = emptyList()
    }

    fun refreshAllTabs(forceNetwork: Boolean = true) {
        val currentTab = selectedCategoryTab
        val defaultHomeTab = if (prefs.isCastle || prefs.isAniFam || prefs.isMxPlayer) 0 else 2

        if (currentTab == defaultHomeTab) {
            loadDashboardContent(forceNetwork = forceNetwork)
        } else {
            loadCategoryList(currentTab, forceNetwork = forceNetwork)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val trending = repository.getTrending(1, 20)
                    if (trending.isNotEmpty()) _trendingMovies.value = trending
                } catch (_: Exception) {}
            }
        }

        viewModelScope.launch {
            val otherTabs = _activeCategories.value
                .map { it.first }
                .filter { it != currentTab }

            otherTabs.forEach { tabId ->
                launch(Dispatchers.IO) {
                    try {
                        val (catList, catSec) = coroutineScope {
                            val listDef = async { repository.getCategoryList(tabId, 1, 50) }
                            val secDef = async { repository.getCategorySections(tabId, 1, 50) }
                            Pair(listDef.await(), secDef.await())
                        }
                        if (catList.isNotEmpty()) {
                            categoryCache["${currentProviderKey}_$tabId"] = catList
                        }
                        if (catSec.isNotEmpty()) {
                            categorySectionsCache["${currentProviderKey}_$tabId"] = catSec
                        }
                    } catch (_: Exception) {}
                }
            }
            loadSearchSuggestions()
        }
    }

    fun loadAniFamGenres() {
        if (aniFamGenres.isEmpty()) {
            aniFamGenres = repository.defaultAniFamGenres
        }
        viewModelScope.launch {
            isLoadingAniFamGenres = true
            try {
                val list = repository.getAniFamGenres()
                if (list.isNotEmpty()) {
                    aniFamGenres = list
                }
            } catch (_: Exception) {
                if (aniFamGenres.isEmpty()) {
                    aniFamGenres = repository.defaultAniFamGenres
                }
            } finally {
                isLoadingAniFamGenres = false
            }
        }
    }

    fun loadActiveCategories(activeProvider: String = prefs.activeProvider) {
        val saved = prefs.getActiveCategories(activeProvider)
        if (saved != null) {
            try {
                val list = saved.split(",").mapNotNull {
                    val parts = it.split(":")
                    if (parts.size == 2) {
                        val id = parts[0].toInt()
                        val name = if (id == 0) "Home" else parts[1]
                        id to name
                    } else null
                }
                val combined = defaultCategories.toMutableList()
                list.forEach { savedCat ->
                    if (combined.none { it.first == savedCat.first }) {
                        combined.add(savedCat)
                    }
                }
                _activeCategories.value = combined
            } catch (_: Exception) {
                _activeCategories.value = defaultCategories
            }
        } else {
            _activeCategories.value = defaultCategories
        }
    }

    fun addCategory(id: Int, name: String) {
        val current = _activeCategories.value.toMutableList()
        if (current.none { it.first == id }) {
            current.add(id to name)
            saveActiveCategories(current)
            prefetchCategory(id)
        }
    }

    fun prefetchCategory(categoryId: Int) {
        if (categoryCache.containsKey("${currentProviderKey}_$categoryId") ||
            categorySectionsCache.containsKey("${currentProviderKey}_$categoryId")) {
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cat = repository.getCategoryList(categoryId, 1, 50)
                val sec = repository.getCategorySections(categoryId, 1, 50)
                if (cat.isNotEmpty()) categoryCache["${currentProviderKey}_$categoryId"] = cat
                if (sec.isNotEmpty()) categorySectionsCache["${currentProviderKey}_$categoryId"] = sec
            } catch (e: Exception) {
                android.util.Log.w("HomeViewModel", "Background prefetch failed for category $categoryId: ${e.message}")
            }
        }
    }

    fun removeCategory(id: Int) {
        val current = _activeCategories.value.toMutableList()
        if (defaultCategories.none { it.first == id }) {
            current.removeAll { it.first == id }
            categoryCache.remove("${currentProviderKey}_$id")
            saveActiveCategories(current)
            if (selectedCategoryTab == id) {
                val fallbackCategory = current.firstOrNull()?.first ?: defaultCategories.first().first
                loadCategoryList(fallbackCategory)
            }
        }
    }

    private fun saveActiveCategories(list: List<Pair<Int, String>>) {
        _activeCategories.value = list
        val extraCategories = list.filter { cat -> defaultCategories.none { it.first == cat.first } }
        val toSave = extraCategories.joinToString(",") { "${it.first}:${it.second}" }
        prefs.setActiveCategories(toSave, prefs.activeProvider)
    }

    private var suggestionsJob: Job? = null

    fun loadSearchSuggestions(query: String? = null) {
        suggestionsJob?.cancel()
        suggestionsJob = viewModelScope.launch {
            if (!query.isNullOrBlank()) {
                delay(150)
            }
            try {
                val suggestions = repository.getSearchSuggestions(query)
                _searchSuggestions.value = suggestions
            } catch (e: Exception) {
                android.util.Log.e("HomeViewModel", "Failed to load suggestions", e)
            }
        }
    }

    fun loadDashboardContent(@Suppress("UNUSED_PARAMETER") forceNetwork: Boolean = false) {
        val cachedSec = repository.getCachedCategorySections(selectedCategoryTab)
        val cachedCat = repository.getCachedCategoryList(selectedCategoryTab)
        val cachedTrending = repository.getCachedTrending()

        if (cachedSec.isNotEmpty() || cachedCat.isNotEmpty() || cachedTrending.isNotEmpty()) {
            if (cachedSec.isNotEmpty()) _categorySections.value = cachedSec
            if (cachedCat.isNotEmpty()) _categoryMovies.value = cachedCat
            if (cachedTrending.isNotEmpty()) _trendingMovies.value = cachedTrending
            isDashboardLoading = false
        } else {
            isDashboardLoading = true
            _categorySections.value = emptyList()
            _categoryMovies.value = emptyList()
            _trendingMovies.value = emptyList()
        }

        viewModelScope.launch {
            try {
                val (trending, categories, sections) = coroutineScope {
                    val trendingDeferred = async(Dispatchers.IO) { repository.getTrending(1, 20) }
                    val categoriesDeferred = async(Dispatchers.IO) { repository.getCategoryList(selectedCategoryTab, 1, 50) }
                    val sectionsDeferred = async(Dispatchers.IO) { repository.getCategorySections(selectedCategoryTab, 1, 50) }
                    Triple(trendingDeferred.await(), categoriesDeferred.await(), sectionsDeferred.await())
                }

                if (trending.isNotEmpty()) _trendingMovies.value = trending
                if (categories.isNotEmpty()) {
                    categoryCache["${currentProviderKey}_$selectedCategoryTab"] = categories
                    _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache["${currentProviderKey}_$selectedCategoryTab"] = sections
                    _categorySections.value = sections
                }

                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                (trending.take(15) + categories.take(20)).forEach { item ->
                    if (item.poster.isNotEmpty()) {
                        val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                        val req = coil.request.ImageRequest.Builder(app)
                            .data(optimalUrl)
                            .memoryCacheKey(optimalUrl)
                            .diskCacheKey(optimalUrl)
                            .size(width = 330, height = 480)
                            .precision(coil.size.Precision.INEXACT)
                            .build()
                        imgLoader.enqueue(req)
                    }
                }

                launch {
                    delay(3000)
                    _activeCategories.value.filter { it.first != selectedCategoryTab }.forEach { cat ->
                        try {
                            val catData = repository.getCategoryList(cat.first, 1, 30)
                            categoryCache["${currentProviderKey}_${cat.first}"] = catData
                            val secData = repository.getCategorySections(cat.first, 1, 50)
                            if (secData.isNotEmpty()) {
                                categorySectionsCache["${currentProviderKey}_${cat.first}"] = secData
                                secData.take(5).flatMap { it.items.take(4) }.forEach { item ->
                                    if (item.poster.isNotBlank()) {
                                        val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                                        val req = coil.request.ImageRequest.Builder(app)
                                            .data(optimalUrl)
                                            .memoryCacheKey(optimalUrl)
                                            .diskCacheKey(optimalUrl)
                                            .size(width = 330, height = 480)
                                            .precision(coil.size.Precision.INEXACT)
                                            .build()
                                        imgLoader.enqueue(req)
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("HomeViewModel", "Failed to load dashboard content", e)
            } finally {
                isDashboardLoading = false
                isCategoryLoading = false
            }
        }
    }

    fun loadCategoryList(categoryId: Int, @Suppress("UNUSED_PARAMETER") forceNetwork: Boolean = false) {
        selectedCategoryTab = categoryId

        val cachedCat = repository.getCachedCategoryList(categoryId)
        val cachedSec = repository.getCachedCategorySections(categoryId)
        if (cachedCat.isNotEmpty()) {
            categoryCache["${currentProviderKey}_$categoryId"] = cachedCat
            _categoryMovies.value = cachedCat
        }
        if (cachedSec.isNotEmpty() && (!prefs.isCastle || cachedSec.size > 1 || categoryId == 0)) {
            categorySectionsCache["${currentProviderKey}_$categoryId"] = cachedSec
            _categorySections.value = cachedSec
        }

        if (cachedCat.isEmpty() && cachedSec.isEmpty()) {
            isCategoryLoading = true
            _categoryMovies.value = emptyList()
            _categorySections.value = emptyList()
        } else {
            isCategoryLoading = false
        }

        viewModelScope.launch {
            try {
                val (categories, sections) = coroutineScope {
                    val catDeferred = async(Dispatchers.IO) { repository.getCategoryList(categoryId, 1, 50) }
                    val secDeferred = async(Dispatchers.IO) { repository.getCategorySections(categoryId, 1, 50) }
                    Pair(catDeferred.await(), secDeferred.await())
                }
                if (categories.isNotEmpty()) {
                    categoryCache["${currentProviderKey}_$categoryId"] = categories
                    _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache["${currentProviderKey}_$categoryId"] = sections
                    _categorySections.value = sections
                }
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                categories.take(24).forEach { item ->
                    launch { repository.getDetail(item.id) }
                    if (item.poster.isNotEmpty()) {
                        launch(Dispatchers.IO) {
                            val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                            val request = coil.request.ImageRequest.Builder(app)
                                .data(optimalUrl)
                                .memoryCacheKey(optimalUrl)
                                .diskCacheKey(optimalUrl)
                                .size(width = 330, height = 480)
                                .precision(coil.size.Precision.INEXACT)
                                .build()
                            imgLoader.enqueue(request)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("HomeViewModel", "Failed to load category list", e)
            } finally {
                isDashboardLoading = false
                isCategoryLoading = false
            }
        }
    }

    suspend fun getPlaylistContentForSection(section: CategorySection): List<MovieSubject> {
        val uri = try { Uri.parse(section.deepLink) } catch (_: Exception) { null }
        val label = uri?.getQueryParameter("label") ?: ""
        val category = uri?.getQueryParameter("category") ?: ""
        val recType = uri?.getQueryParameter("recType") ?: ""
        val topIds = uri?.getQueryParameter("topIds") ?: ""
        val tabId = uri?.getQueryParameter("tabId")?.toIntOrNull() ?: selectedCategoryTab
        val fullList = repository.getPlaylistContent(
            label = label,
            category = category,
            recType = recType,
            topIds = topIds,
            tabId = tabId,
            page = 1,
            perPage = 50
        )
        return if (fullList.isNotEmpty()) fullList else section.items
    }

    suspend fun getGenreTopForSection(section: CategorySection): List<MovieSubject> {
        val catType = when {
            section.deepLink.contains("categoryType=") -> section.deepLink.substringAfter("categoryType=").substringBefore("&")
            section.deepLink.contains("category=") -> section.deepLink.substringAfter("category=").substringBefore("&")
            else -> ""
        }
        if (catType.isBlank()) return section.items
        val fullList = repository.getGenreTop(type = catType, page = 1, perPage = 50)
        return if (fullList.isNotEmpty()) fullList else section.items
    }

    suspend fun getRankingListForSection(section: CategorySection): List<MovieSubject> =
        getRankingListWithCategoriesForSection(section).first

    suspend fun getRankingListWithCategoriesForSection(
        section: CategorySection,
        categoryTypeOverride: String? = null
    ): Pair<List<MovieSubject>, List<com.example.data.model.RankingCategory>> {
        val tabId = if (section.deepLink.contains("tabId=")) {
            section.deepLink.substringAfter("tabId=").substringBefore("&").toIntOrNull() ?: selectedCategoryTab
        } else {
            selectedCategoryTab
        }
        val rankingId = if (section.deepLink.contains("rankingListId=")) {
            section.deepLink.substringAfter("rankingListId=").substringBefore("&").ifEmpty { null }
        } else {
            null
        }
        val catType = categoryTypeOverride ?: if (section.deepLink.contains("category=")) {
            section.deepLink.substringAfter("category=").substringBefore("&")
        } else if (section.deepLink.contains("categoryType=")) {
            section.deepLink.substringAfter("categoryType=").substringBefore("&")
        } else {
            "all"
        }
        val (fullList, cats) = repository.getRankingListWithCategories(
            tabId = tabId,
            categoryType = catType.ifEmpty { "all" },
            rankingListId = rankingId,
            perPage = 100
        )
        val items = if (fullList.isNotEmpty()) fullList else if (categoryTypeOverride == null) section.items else emptyList()
        return Pair(items, cats)
    }

    suspend fun getAniFamBrowseForSection(section: CategorySection, page: Int = 1): List<MovieSubject> {
        val dl = section.deepLink
        val uri = try { Uri.parse(dl) } catch (_: Exception) { null }
        return repository.getAniFamBrowse(
            genre = uri?.getQueryParameter("genre"),
            type = uri?.getQueryParameter("type"),
            sort = uri?.getQueryParameter("sort"),
            status = uri?.getQueryParameter("status"),
            page = page
        )
    }

    fun searchMovies(query: String, immediate: Boolean = false) {
        searchQuery = query
        searchPage = 1
        canSearchLoadMore = true
        searchJob?.cancel()

        if (query.isBlank()) {
            _searchResults.value = emptyList()
            isSearching = false
            loadSearchSuggestions(null)
            return
        }

        searchJob = viewModelScope.launch {
            if (!immediate) delay(350)
            isSearching = true
            try {
                loadSearchSuggestions(query)
                val results = repository.search(query, 1)
                _searchResults.value = results
                canSearchLoadMore = results.size >= 10
            } catch (_: CancellationException) {
            } catch (_: Exception) {
                _searchResults.value = emptyList()
            } finally {
                isSearching = false
            }
        }
    }

    fun loadMoreSearchResults() {
        val query = searchQuery
        if (query.isBlank() || isSearchLoadingMore || !canSearchLoadMore) return
        isSearchLoadingMore = true
        viewModelScope.launch {
            try {
                val nextPage = searchPage + 1
                val more = repository.search(query, nextPage)
                if (more.isNotEmpty()) {
                    searchPage = nextPage
                    val current = _searchResults.value.toMutableList()
                    val existingIds = current.map { it.id }.toSet()
                    val filtered = more.filter { !existingIds.contains(it.id) }
                    if (filtered.isNotEmpty()) {
                        current.addAll(filtered)
                        _searchResults.value = current
                    }
                    canSearchLoadMore = more.size >= 10
                } else {
                    canSearchLoadMore = false
                }
            } catch (_: Exception) {
                canSearchLoadMore = false
            } finally {
                isSearchLoadingMore = false
            }
        }
    }
}
