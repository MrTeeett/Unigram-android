package org.unigram.android.translation.donor.ui

import android.view.View
import android.view.ViewGroup
import org.telegram.ui.Components.ItemOptions
import org.telegram.ui.LaunchActivity

/** The donor's anchored selection menu using the current upstream popup widget. */
class PopupBuilder @JvmOverloads constructor(private val anchor: View, private val dialog: Boolean = false) {
    private var items = emptyList<CharSequence?>()
    private var listener: (Int, CharSequence) -> Unit = { _, _ -> }

    fun setItems(items: Array<CharSequence?>, listener: (Int, CharSequence) -> Unit) =
        setItems(items.toList(), listener)

    fun setItems(items: List<CharSequence?>, listener: (Int, CharSequence) -> Unit) {
        this.items = items
        this.listener = listener
    }

    fun show() {
        val options = if (dialog) {
            val container = anchor.rootView as? ViewGroup ?: return
            ItemOptions.makeOptions(container, anchor)
        } else {
            val fragment = LaunchActivity.getSafeLastFragment() ?: return
            ItemOptions.makeOptions(fragment, anchor)
        }
        items.forEachIndexed { index, item ->
            if (item != null) options.add(item) { listener(index, item) }
        }
        options.show()
    }
}
