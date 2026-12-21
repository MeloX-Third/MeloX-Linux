package melox.provider.local

import melox.music.model.MusicSource
import melox.music.model.MusicTrack

/** A direct offline query owns its immutable results. A rescan affects the next query, not ongoing pages. */
class LocalCatalogSearchSnapshot internal constructor(rows: List<MusicTrack>) {
    private val results=rows.onEach { require(it.id.source==MusicSource.Local) }.distinctBy {it.id}
    val count: Int get()=results.size
    fun visiblePages(pages:Int): List<MusicTrack> = results.take((pages.coerceAtLeast(1).toLong()*PageSize).coerceAtMost(results.size.toLong()).toInt())
    companion object { const val PageSize=50 }
}
