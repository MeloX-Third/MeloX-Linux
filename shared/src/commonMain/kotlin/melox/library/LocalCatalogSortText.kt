package melox.library

import com.ibm.icu.text.Transliterator
import java.text.Normalizer
import java.util.Locale

/** On-device index keys for the desktop local catalogue. No account or provider lookup. */
object LocalCatalogSortText {
    private val han = ThreadLocal.withInitial { Transliterator.getInstance("Han-Latin") }
    private val marks = Regex("\\p{M}+")
    private val spaces = Regex("\\s+")
    fun fold(s:String):String = Normalizer.normalize(s.trim(), Normalizer.Form.NFKD)
        .replace(marks,"").lowercase(Locale.ROOT).replace(spaces," ")
    fun roman(s:String):String {
        val hasHan=s.codePoints().anyMatch { Character.UnicodeScript.of(it)==Character.UnicodeScript.HAN }
        return fold(if(hasHan) han.get().transliterate(s) else s)
    }
}
