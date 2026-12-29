package ai.impo.photos

import ai.impo.R
import ai.impo.appString
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.photolife.intelligence.Facet
import com.photolife.intelligence.Person
import com.photolife.intelligence.PhotoIntelligenceError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The Photos access of now, read without asking. */
enum class PhotoAccess {
    None, Limited, Full;

    val canRead: Boolean get() = this != None

    companion object {
        fun of(context: Context): PhotoAccess {
            fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && granted(Manifest.permission.READ_MEDIA_IMAGES) -> Full
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Limited
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> Full
                else -> None
            }
        }
    }
}

/**
 * What Photo Recap shows from the index: search results, topics and people (the port of iOS MyPhotosScreen). Every read
 * carries a request number and the index generation it started with, and writes only when both are still current: a new
 * search, Clear, turning off, another account, an options change and a library or access change all end the reads
 * before them.
 */
class MyPhotosSearch(private val scope: CoroutineScope) {
    /** The matches shown, most relevant first, each with why it matched; null shows no search. */
    var matches: List<PhotoSearchPage.Match>? by mutableStateOf(null); private set
    /** Every match of the search, also those not loaded yet. */
    var total by mutableStateOf(0); private set
    /** How search read the query ("Tokyo · March 2026"); null when it read no filter. */
    var reading: String? by mutableStateOf(null); private set
    var title by mutableStateOf(""); private set
    var facets: List<Facet> by mutableStateOf(emptyList()); private set
    var people: List<Person> by mutableStateOf(emptyList()); private set
    var note: String? by mutableStateOf(null); private set
    var searching by mutableStateOf(false); private set
    var query by mutableStateOf("")
    val canLoadMore: Boolean get() = (matches?.size ?: 0) < total && !searching

    private var request = 0
    private var listing = 0
    private data class Last(val text: String, val people: List<Int>, val title: String)
    private var last: Last? = null

    /** Ends every read in flight and clears what is shown; `keepQuery` keeps the text in the field. */
    fun reset(keepQuery: Boolean = false) {
        request += 1; listing += 1
        matches = null; total = 0; reading = null; facets = emptyList(); people = emptyList(); note = null; searching = false; last = null
        if (!keepQuery) query = ""
    }

    /** Clear: back to the topics; a search still reading is dropped. */
    fun clear(index: MyPhotosIndex) { reset(); load(index) }

    fun search(text: String, index: MyPhotosIndex, people: List<Int> = emptyList(), title: String? = null) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && people.isEmpty()) return
        last = Last(trimmed, people, title ?: trimmed)
        run(0, index)
    }

    /** The next page of the same search. When the index changed meanwhile (another total), the search starts again. */
    fun more(index: MyPhotosIndex) { if (canLoadMore) run(matches?.size ?: 0, index) }

    private fun run(offset: Int, index: MyPhotosIndex) {
        val last = last ?: return
        request += 1
        val token = request; val generation = index.current.generation
        searching = true; note = null
        scope.launch {
            val outcome = try { Result.success(index.searchPage(last.text, last.people, PAGE_SIZE, offset)) }
                catch (cancelled: CancellationException) { Result.failure(cancelled) }
                catch (error: Exception) { Result.failure(error) }
            // Written only for the search that is still the current one, on the same index.
            if (token != request || generation != index.current.generation) return@launch
            searching = false
            val page = outcome.getOrNull()
            when {
                page != null -> {
                    if (offset > 0 && page.total != total) { run(0, index); return@launch }
                    val known = if (offset > 0) (matches ?: emptyList()).map { it.id }.toSet() else emptySet()
                    matches = (if (offset > 0) matches ?: emptyList() else emptyList()) + page.matches.filter { it.id !in known }
                    total = page.total; reading = page.reading; title = last.title
                    if (matches?.isEmpty() == true) note = appString(R.string.photo_search_empty, last.title)
                }
                outcome.exceptionOrNull() is PhotoIntelligenceError.PhotoAccessDenied -> denied()
                outcome.exceptionOrNull() is CancellationException -> matches = null
                else -> { matches = null; note = appString(R.string.photo_search_not_ready) }
            }
        }
    }

    /** No access to the photos: no results, topics, people or counts from before. The search is kept, to run again when access is back. */
    fun denied() {
        val again = last
        reset(keepQuery = true)
        last = again
        note = appString(R.string.photo_search_access_denied)
    }

    /** The library or the access to it changed: nothing from before stays; the same search and topics run again. */
    fun refresh(index: MyPhotosIndex) {
        val again = last
        reset(keepQuery = true)
        again?.let { search(it.text, index, it.people, it.title) }
        load(index)
    }

    /** Topics and people, read under the same rules as a search. */
    fun load(index: MyPhotosIndex) {
        listing += 1
        val token = listing; val generation = index.current.generation
        scope.launch {
            val facets = runCatching { index.facets() }.getOrNull() ?: emptyList()
            val people = runCatching { index.people() }.getOrNull() ?: emptyList()
            if (token != listing || generation != index.current.generation) return@launch
            this@MyPhotosSearch.facets = facets
            this@MyPhotosSearch.people = people.filter { it.photoCount > 1 }
        }
    }

    companion object { const val PAGE_SIZE = 60 }
}
