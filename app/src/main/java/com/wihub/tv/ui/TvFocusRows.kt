package com.wihub.tv.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Candidato de foco horizontal dentro de uma fileira.
 * Apenas candidatos com [completelyVisible] == true são elegíveis em [TvFocusRows.selectBestVisibleIndex].
 */
data class VisibleCandidate(
    val index: Int,
    val centerX: Int,
    val completelyVisible: Boolean
)

/**
 * Ordem canônica das fileiras navegáveis verticalmente na tela de Busca.
 */
enum class SearchRow {
    TOP_BAR,
    HISTORY,
    SUGGESTIONS,
    MEDIA,
    LIVE,
    APPS
}

/**
 * Núcleo compartilhado de navegação determinística D-Pad para fileiras horizontais em TV
 * (Home, Catálogo e Busca).
 */
object TvFocusRows {

    /**
     * Seleciona o índice do candidato completamente visível cujo [VisibleCandidate.centerX]
     * está mais próximo de [targetCenterX].
     *
     * - Ignora qualquer candidato com [VisibleCandidate.completelyVisible] == false
     *   (ex.: cards escondidos sob o fade esquerdo ou recortados pela borda).
     * - Empates preservam o primeiro candidato na ordem da lista (estável).
     * - Retorna `null` se nenhum candidato for completamente visível.
     */
    fun selectBestVisibleIndex(candidates: List<VisibleCandidate>, targetCenterX: Int): Int? {
        var bestIndex: Int? = null
        var bestDistance = Long.MAX_VALUE
        val target = targetCenterX.toLong()
        for (candidate in candidates) {
            if (!candidate.completelyVisible) continue
            val dist = abs(candidate.centerX.toLong() - target)
            if (dist < bestDistance) {
                bestDistance = dist
                bestIndex = candidate.index
            }
        }
        return bestIndex
    }

    /**
     * Resolve a próxima fileira visível na Busca ao navegar para cima ([direction] < 0)
     * ou para baixo ([direction] > 0).
     *
     * - Pula automaticamente seções vazias ou ocultas.
     * - Trava na primeira e na última fileira visível (nunca deixa o foco escapar para a sidebar).
     * - Se [currentRow] não estiver mais entre [visibleRows], escolhe a fileira visível mais próxima
     *   na direção do movimento.
     */
    fun resolveNextSearchRow(
        visibleRows: List<SearchRow>,
        currentRow: SearchRow,
        direction: Int
    ): SearchRow? {
        if (visibleRows.isEmpty()) return null
        val ordered = SearchRow.entries.filter { it in visibleRows }
        if (ordered.isEmpty()) return null

        val currentIdx = ordered.indexOf(currentRow)
        if (currentIdx >= 0) {
            return when {
                direction > 0 -> ordered[(currentIdx + 1).coerceAtMost(ordered.lastIndex)]
                direction < 0 -> ordered[(currentIdx - 1).coerceAtLeast(0)]
                else -> ordered[currentIdx]
            }
        }

        return when {
            direction > 0 -> ordered.firstOrNull { it.ordinal > currentRow.ordinal } ?: ordered.last()
            direction < 0 -> ordered.lastOrNull { it.ordinal < currentRow.ordinal } ?: ordered.first()
            else -> ordered.first()
        }
    }

    /**
     * Escolhe o card visível mais adequado em [rv] para receber o foco D-Pad:
     * - Avalia apenas os itens entre `findFirstCompletelyVisibleItemPosition()` e
     *   `findLastCompletelyVisibleItemPosition()`, ignorando cards off-screen sob o fade esquerdo.
     * - Descarta views removidas, inválidas, invisíveis ou não focáveis.
     * - Mede o centro X real via `getLocationInWindow`.
     * - Nunca faz fallback cego para `getChildAt(0)`: se nenhum item couber 100% na viewport,
     *   escolhe o primeiro item parcialmente visível com `left >= rvLeft + rv.paddingLeft`.
     */
    fun bestVisibleChildByX(rv: RecyclerView, targetCenterX: Int): View? {
        val lm = rv.layoutManager as? LinearLayoutManager ?: return null
        val itemCount = rv.adapter?.itemCount ?: 0
        if (itemCount <= 0 || rv.childCount <= 0) return null

        val firstComplete = lm.findFirstCompletelyVisibleItemPosition()
        val lastComplete = lm.findLastCompletelyVisibleItemPosition()
        val loc = IntArray(2)

        if (firstComplete != RecyclerView.NO_POSITION && lastComplete >= firstComplete) {
            val eligibleViews = ArrayList<View>((lastComplete - firstComplete + 1).coerceAtLeast(1))
            val candidates = ArrayList<VisibleCandidate>(eligibleViews.size)
            for (pos in firstComplete..lastComplete) {
                val view = lm.findViewByPosition(pos) ?: continue
                if (!isEligibleFocusChild(rv, view)) continue
                view.getLocationInWindow(loc)
                val centerX = loc[0] + view.width / 2
                val candidateIdx = eligibleViews.size
                eligibleViews.add(view)
                candidates.add(
                    VisibleCandidate(
                        index = candidateIdx,
                        centerX = centerX,
                        completelyVisible = true
                    )
                )
            }
            if (eligibleViews.isNotEmpty()) {
                if (targetCenterX < 0) return eligibleViews.first()
                val bestIdx = selectBestVisibleIndex(candidates, targetCenterX)
                return if (bestIdx != null && bestIdx in eligibleViews.indices) {
                    eligibleViews[bestIdx]
                } else {
                    eligibleViews.first()
                }
            }
        }

        // Fallback seguro para listas com itens mais largos que a viewport:
        // primeiro item parcialmente visível que não esteja recortado à esquerda sob o fade.
        val rvLoc = IntArray(2)
        rv.getLocationInWindow(rvLoc)
        val minAllowedLeft = rvLoc[0] + rv.paddingLeft
        val firstVisible = lm.findFirstVisibleItemPosition()
        val lastVisible = lm.findLastVisibleItemPosition()
        if (firstVisible != RecyclerView.NO_POSITION && lastVisible >= firstVisible) {
            for (pos in firstVisible..lastVisible) {
                val view = lm.findViewByPosition(pos) ?: continue
                if (!isEligibleFocusChild(rv, view)) continue
                view.getLocationInWindow(loc)
                if (loc[0] >= minAllowedLeft) {
                    return view
                }
            }
        }
        return null
    }

    /**
     * Retorna a posição segura do adapter para [child] dentro de [rv]:
     * tenta `bindingAdapterPosition`, faz fallback para `layoutPosition` se `NO_POSITION`,
     * e retorna `RecyclerView.NO_POSITION` se ainda inválido ou fora dos limites do adapter.
     */
    fun safeAdapterPosition(rv: RecyclerView, child: View): Int {
        val holder = rv.findContainingViewHolder(child) ?: return RecyclerView.NO_POSITION
        val count = rv.adapter?.itemCount ?: 0
        val bindingPos = holder.bindingAdapterPosition
        if (bindingPos != RecyclerView.NO_POSITION && bindingPos in 0 until count) {
            return bindingPos
        }
        val layoutPos = holder.layoutPosition
        if (layoutPos != RecyclerView.NO_POSITION && layoutPos in 0 until count) {
            return layoutPos
        }
        return RecyclerView.NO_POSITION
    }

    /**
     * Habilita ou bloqueia a busca de foco em descendentes de [container].
     */
    fun setContainerFocusEnabled(container: ViewGroup, enabled: Boolean) {
        container.descendantFocusability = if (enabled) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    /**
     * Mede o centro X real de [view] nas coordenadas da janela.
     */
    fun viewCenterXInWindow(view: View): Int {
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        return loc[0] + view.width / 2
    }

    private fun isEligibleFocusChild(rv: RecyclerView, view: View): Boolean {
        if (!view.isAttachedToWindow || view.visibility != View.VISIBLE) return false
        if (!view.isEnabled || !view.hasFocusable()) return false
        if (view.width <= 0 || view.height <= 0 || view.alpha <= 0f) return false
        val lp = view.layoutParams as? RecyclerView.LayoutParams
        if (lp != null && (lp.isItemRemoved || lp.isViewInvalid)) return false
        return safeAdapterPosition(rv, view) != RecyclerView.NO_POSITION
    }
}

/**
 * [LinearLayoutManager] horizontal para TV que mantém o item focado fora da zona de fade
 * esquerdo (`56dp` em [FadingEdgeRecyclerView]) ao rolar para a esquerda.
 *
 * Para o primeiro item (`position == 0`), respeita o `paddingLeft` natural para desligar o fade.
 */
class AlignedTvLinearLayoutManager(
    context: Context,
    private val minLeadingMarginDp: Float = 64f
) : LinearLayoutManager(context, HORIZONTAL, false) {

    private val minLeadingMarginPx: Int =
        (minLeadingMarginDp * context.resources.displayMetrics.density).roundToInt()

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        if (width <= 0) return false
        val position = getPosition(child)
        val parentLeft = paddingLeft
        val parentRight = width - paddingRight
        val maxSafeLeading = ((parentRight - parentLeft) / 3).coerceAtLeast(parentLeft)
        val leadingBoundary = if (position > 0) {
            maxOf(parentLeft, minLeadingMarginPx.coerceAtMost(maxSafeLeading))
        } else {
            parentLeft
        }

        val childLeft = child.left + rect.left - child.scrollX
        val childRight = childLeft + rect.width()

        val offScreenLeft = childLeft - leadingBoundary
        val offScreenRight = childRight - parentRight

        val dx = when {
            offScreenLeft < 0 -> offScreenLeft
            offScreenRight > 0 -> minOf(offScreenRight, offScreenLeft)
            else -> 0
        }

        if (dx == 0) return false
        if (immediate) {
            parent.scrollBy(dx, 0)
        } else {
            parent.smoothScrollBy(dx, 0)
        }
        return true
    }
}

/**
 * [LinearLayoutManager] vertical para prateleiras de TV ([CatalogActivity]) que desativa o
 * auto-scroll errático de `requestChildRectangleOnScreen` disparado pelo Android ao focar cards
 * internos (horizontalmente ou durante scale/expansão). O alinhamento vertical fica 100%
 * determinístico sob controle de [alignShelfToTop], eliminando o desencaixe e recorte da prateleira.
 */
class PinnedTopShelfLayoutManager(
    context: Context
) : LinearLayoutManager(context, VERTICAL, false) {

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        return false
    }

    fun alignShelfToTop(position: Int) {
        if (position < 0) return
        scrollToPositionWithOffset(position, 0)
    }
}
