package app.luna.player

import kotlinx.serialization.Serializable

@Serializable
sealed interface Page {
    @Serializable data class Details(val item: Collection) : Page
    @Serializable data class MyPlaylist(val id: Long) : Page
    @Serializable data class MixEditor(val playlist: Long, val old: Song, val new: Song) : Page
    @Serializable data object Liked : Page
    @Serializable data object Downloaded : Page
    @Serializable data object Settings : Page
    @Serializable data object AudioCheck : Page
    @Serializable data class ChangeOfSongs(val at: Long) : Page
    @Serializable data class SettingsPart(val part: SettingsCategory) : Page
    @Serializable data object Report : Page
    @Serializable data object SignIn : Page
}

/** Which tab is showing, and the pages opened on top of each. Every tab keeps its own, so switching never loses your place. */
@Serializable
data class Navigation(val tab: Int = 0, val opened: List<List<Page>> = List(3) { emptyList() }) {
    val page get() = opened[tab].lastOrNull()
    val depth get() = opened[tab].size
    val canGoBack get() = tab != 0 || depth > 0

    fun open(page: Page) = if (page == this.page) this else withTab(opened[tab] + page)

    fun back() = if (depth > 0) withTab(opened[tab].dropLast(1)) else copy(tab = 0)

    /** Tapping the tab you are on goes back to its first page. */
    fun switchTo(tab: Int) = if (tab == this.tab) withTab(emptyList()) else copy(tab = tab)

    private fun withTab(pages: List<Page>) = copy(opened = opened.mapIndexed { index, old -> if (index == tab) pages else old })
}
