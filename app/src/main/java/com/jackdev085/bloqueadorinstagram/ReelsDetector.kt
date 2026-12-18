package com.jackdev085.bloqueadorinstagram

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Heurística para identificar o visualizador de Reels do Instagram.
 *
 * (v0.1.5) Dois ajustes vindos do teste no aparelho:
 * - Os rótulos das abas passam a ser comparados também por prefixo
 *   ("Search and Explore", "Messages, 10 unread"…): com a igualdade
 *   exata o veto não reconhecia a aba Buscar nem a aba de mensagens com
 *   contador de não lidas, e a mensagem de bloqueio aparecia ali.
 * - [isReelsTabNode] não olha mais os "irmãos" da aba (a subárvore dos
 *   ancestrais), o que fazia qualquer toque na barra inferior parecer um
 *   toque na aba Reels.
 *
 * (v0.1.4) Regra do Jack: o bloqueio SÓ dispara quando o ícone do Reels
 * estiver ativado na barra inferior E o visualizador estiver de fato
 * aberto. E, por ativação, a mensagem aparece APENAS UMA VEZ.
 *
 * - Condição necessária (aba): a aba "Reels" está selecionada na barra
 *   inferior. Sozinha, não basta.
 * - Condição necessária (visualizador): sinal positivo de que o
 *   visualizador está aberto — cabeçalho "Reels" no topo da tela, OU
 *   coluna vertical de ações (curtir/comentar/compartilhar/salvar) na
 *   lateral direita, espalhada na vertical. No feed, essas ações ficam
 *   numa linha horizontal embaixo de cada post; nos stories, na mesma
 *   linha, embaixo.
 * - Veto: se qualquer outra aba estiver selecionada (Página inicial,
 *   Buscar, Criar, Direct ou Perfil), NÃO bloqueia. Isso mata o caso
 *   da caixa de entrada de DMs (aba Direct ativa) e do feed (casa
 *   ativa). Se a árvore relatar estados contraditórios (Reels e outra
 *   aba selecionados ao mesmo tempo), o veto vence: na dúvida, não
 *   bloqueia.
 *
 * (v0.1.3) A v0.1.2 usava só "aba Reels selecionada" — e o teste no
 * aparelho mostrou que o Instagram mantém esse nó como selecionado na
 * árvore mesmo no feed e na caixa de entrada de DMs. A v0.1.3 passou a
 * exigir o sinal positivo do visualizador, mas a mensagem ainda apareceu
 * na caixa de entrada (foto de 20:22) — por isso a v0.1.4 recoloca a
 * aba como condição necessária e acrescenta o veto por outra aba.
 *
 * A trava de "uma vez por ativação" vive no serviço ([ReelsBlockerService]):
 * depois que o bloqueio dispara, ele não dispara de novo enquanto o
 * Reels continuar ativado; a trava só é liberada quando o Reels deixa
 * de estar ativado (outra aba selecionada, ou nem aba Reels nem
 * visualizador presentes). Uma nova ativação (tocar na aba de novo,
 * abrir um Reel de novo) rearma e pode bloquear de novo.
 *
 * Limitação: depende da interface atual do Instagram. Se ele mudar o
 * cabeçalho, os rótulos das ações ou a forma de indicar a seleção, a
 * heurística precisa de ajuste.
 */
object ReelsDetector {

    /** Rótulos da aba de início ("casa") da barra inferior do Instagram. */
    private val HOME_TAB_LABELS = setOf("Página inicial", "Início", "Home", "Feed")

    /**
     * Rótulos das outras abas da barra inferior e do Direct: qualquer
     * uma delas selecionada veta o bloqueio (regra da v0.1.4).
     */
    private val OTHER_TAB_LABELS = HOME_TAB_LABELS + setOf(
        "Buscar", "Search", "Pesquisar", "Explorar", "Explore",
        "Criar", "Create", "Publicar",
        "Direct", "Mensagens", "Messages", "Caixa de entrada", "Inbox",
        "Perfil", "Profile"
    )

    /** Rótulos das ações do visualizador (pt-BR e inglês). */
    private val ACTION_LABELS = setOf(
        "Curtir", "Like",
        "Comentar", "Comment",
        "Compartilhar", "Share",
        "Salvar", "Save"
    )

    private const val MAX_TRAVERSAL_DEPTH = 30

    /** Sinais coletados numa varredura da árvore. */
    private class ViewerSignals(val screenHeight: Int) {
        var reelsHeader = false
        /** Centros verticais das ações na lateral direita. */
        val rightActionCentersY = mutableListOf<Int>()
        var reelsTabSelected = false
        /** Alguma outra aba da barra inferior (ou o Direct) selecionada: veto. */
        var otherTabSelected = false

        /** Coluna de ações: pelo menos 2 ações à direita, espalhadas na vertical. */
        fun hasActionColumn(): Boolean {
            if (rightActionCentersY.size < 2) return false
            val spread = rightActionCentersY.max() - rightActionCentersY.min()
            return spread > (screenHeight * 0.05).toInt()
        }
    }

    /**
     * Resultado da avaliação da árvore: a aba Reels está selecionada?
     * Outra aba está selecionada (veto)? O visualizador está aberto?
     * [shouldBlock] só é verdadeiro quando a regra completa da v0.1.4
     * se cumpre: Reels ativado, nenhum veto e visualizador confirmado.
     */
    data class ReelsEvaluation(
        val reelsTabSelected: Boolean,
        val otherTabSelected: Boolean,
        val viewerSignal: Boolean
    ) {
        /** Pode bloquear: Reels ativado, nenhum veto, visualizador confirmado. */
        val shouldBlock: Boolean get() = reelsTabSelected && !otherTabSelected && viewerSignal
    }

    /** Avalia a árvore e devolve os sinais (null quando não dá para avaliar). */
    fun evaluate(root: AccessibilityNodeInfo?): ReelsEvaluation? {
        if (root == null) return null
        val signals = collectSignals(root) ?: return null
        val viewerSignal = signals.reelsHeader || signals.hasActionColumn()
        return ReelsEvaluation(
            reelsTabSelected = signals.reelsTabSelected,
            otherTabSelected = signals.otherTabSelected,
            viewerSignal = viewerSignal
        )
    }

    /** Verdadeiro só quando a regra completa da v0.1.4 permite bloquear. */
    fun isReelsScreen(root: AccessibilityNodeInfo?): Boolean {
        return evaluate(root)?.shouldBlock ?: false
    }

    /** Verdadeiro se o nó é a aba "Reels" (selecionada ou não). */
    fun isReelsTab(node: AccessibilityNodeInfo?): Boolean {
        val description = node?.contentDescription?.toString() ?: return false
        return description.equals("Reels", ignoreCase = true)
    }

    /**
     * Verdadeiro se o nó tocado/selecionado é a aba "Reels" da barra
     * inferior. Só vale a própria aba: o nó em si, um descendente dele
     * (o rótulo pode estar no ícone, filho da aba) ou um ancestral
     * próximo que seja a própria aba (o nó tocado é o ícone). Nunca olha
     * os "irmãos": a subárvore dos ancestrais contém as outras abas, e
     * por isso qualquer toque na barra inferior (ou em qualquer item
     * dentro do mesmo contêiner) parecia um toque na aba Reels. Um nó
     * contêiner que tenha a aba Reels junto com outras abas também não
     * conta. Não recicla o nó recebido (ele é do chamador); recicla os
     * nós que obtém.
     */
    fun isReelsTabNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        if (isReelsTab(node)) return true
        val ownDescription = node.contentDescription?.toString()
        if (ownDescription != null && labelMatches(ownDescription, OTHER_TAB_LABELS)) {
            return false
        }
        if (subtreeIsOnlyReelsTab(node, 2)) return true
        var current: AccessibilityNodeInfo? = try {
            node.parent
        } catch (_: Exception) {
            null
        }
        var depth = 0
        while (current != null && depth < 3) {
            if (isReelsTab(current)) {
                current.recycle()
                return true
            }
            val parent = try {
                current.parent
            } catch (_: Exception) {
                null
            }
            current.recycle()
            current = parent
            depth++
        }
        return false
    }

    /** Rótulos de abas encontrados numa varredura de subárvore. */
    private class TabLabelScan {
        var reels = false
        var other = false
    }

    /**
     * Verdadeiro se a subárvore (até maxDepth níveis) tem a aba "Reels" e
     * nenhuma outra aba — ou seja, é a própria aba (ou o ícone dela) e não
     * um contêiner da barra inteira.
     */
    private fun subtreeIsOnlyReelsTab(node: AccessibilityNodeInfo, maxDepth: Int): Boolean {
        val scan = TabLabelScan()
        scanTabLabels(node, maxDepth, scan)
        return scan.reels && !scan.other
    }

    private fun scanTabLabels(node: AccessibilityNodeInfo, maxDepth: Int, scan: TabLabelScan) {
        if (maxDepth <= 0) return
        for (i in 0 until node.childCount) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            } ?: continue
            val description = child.contentDescription?.toString()
            if (description != null) {
                if (description.equals("Reels", ignoreCase = true)) {
                    scan.reels = true
                } else if (labelMatches(description, OTHER_TAB_LABELS)) {
                    scan.other = true
                }
            }
            scanTabLabels(child, maxDepth - 1, scan)
            child.recycle()
        }
    }

    /**
     * Encontra o botão explícito de pausa do vídeo, se o Instagram
     * expuser um ("Pausar"/"Pause"). Retorna o nó (o chamador é dono
     * dele e deve reciclá-lo) ou null.
     */
    fun findPauseButton(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        return findNodeByDescription(root, 0) { desc, text ->
            val s = desc ?: text ?: return@findNodeByDescription false
            s.contains("Pausar", ignoreCase = true) ||
                s.contains("Pause", ignoreCase = true)
        }
    }

    /**
     * Verdadeiro se o vídeo já está pausado: o Instagram mostra o ícone
     * de reproduzir ("Reproduzir"/"Play") quando o vídeo está parado.
     * Melhor esforço — se o nó não existir, retorna false (desconhecido).
     */
    fun isVideoPaused(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val node = findNodeByDescription(root, 0) { desc, text ->
            val s = desc ?: text ?: return@findNodeByDescription false
            s.equals("Reproduzir", ignoreCase = true) ||
                s.startsWith("Reproduzir ", ignoreCase = true) ||
                s.equals("Play", ignoreCase = true) ||
                s.startsWith("Play ", ignoreCase = true)
        }
        node?.recycle()
        return node != null
    }

    /**
     * Encontra a superfície do vídeo (TextureView/SurfaceView) do
     * visualizador — o maior nó de vídeo cobrindo boa parte da tela — ou,
     * se não houver, o maior nó clicável contendo o centro da tela,
     * fora da coluna de ações e da barra inferior. Retorna o nó (o
     * chamador é dono dele e deve reciclá-lo) ou null. Um clique nele
     * alterna pausa/reprodução do vídeo.
     */
    fun findVideoSurface(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val screenBounds = Rect()
        root.getBoundsInScreen(screenBounds)
        val width = screenBounds.width()
        val height = screenBounds.height()
        if (width <= 0 || height <= 0) return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        val centerX = width / 2
        val centerY = height / 2
        findVideoSurfaceRecursive(
            root, width, height, centerX, centerY, 0
        ) { candidate, area ->
            if (area > bestArea) {
                best?.recycle()
                best = candidate
                bestArea = area
            } else {
                candidate.recycle()
            }
        }
        return best
    }

    private fun findVideoSurfaceRecursive(
        node: AccessibilityNodeInfo,
        width: Int,
        height: Int,
        centerX: Int,
        centerY: Int,
        depth: Int,
        onCandidate: (AccessibilityNodeInfo, Int) -> Unit
    ) {
        if (depth > MAX_TRAVERSAL_DEPTH) return
        val className = node.className?.toString() ?: ""
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val area = bounds.width() * bounds.height()
        val isVideoView = className.contains("TextureView") ||
            className.contains("SurfaceView")
        if (isVideoView && bounds.height() > (height * 0.5).toInt()) {
            // A superfície do vídeo: devolve uma cópia do nó.
            onCandidate(AccessibilityNodeInfo.obtain(node), area)
        } else if (node.isClickable && node.isVisibleToUser &&
            bounds.width() > (width * 0.6).toInt() &&
            bounds.height() > (height * 0.5).toInt() &&
            bounds.contains(centerX, centerY) &&
            bounds.left < (width * 0.75).toInt() &&
            bounds.top < (height * 0.88).toInt()
        ) {
            // Contêiner grande e clicável contendo o centro da tela
            // (o vídeo em si) — fora da coluna de ações e da barra inferior.
            onCandidate(AccessibilityNodeInfo.obtain(node), area)
        }
        for (i in 0 until node.childCount) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            } ?: continue
            findVideoSurfaceRecursive(child, width, height, centerX, centerY, depth + 1, onCandidate)
            child.recycle()
        }
    }

    /**
     * Busca genérica na árvore: retorna o primeiro nó visível cujo
     * contentDescription ou texto satisfaz o predicado. O chamador é
     * dono do nó retornado e deve reciclá-lo.
     */
    private fun findNodeByDescription(
        node: AccessibilityNodeInfo,
        depth: Int,
        predicate: (desc: String?, text: String?) -> Boolean
    ): AccessibilityNodeInfo? {
        if (depth > MAX_TRAVERSAL_DEPTH) return null
        if (node.isVisibleToUser &&
            predicate(
                node.contentDescription?.toString(),
                node.text?.toString()
            )
        ) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            } ?: continue
            val found = findNodeByDescription(child, depth + 1, predicate)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    /**
     * Tenta clicar na aba de início ("casa") da barra inferior do
     * Instagram, para voltar ao feed. Procura um nó com a descrição de
     * conteúdo da aba; se o nó não for clicável, usa o ancestral clicável
     * mais próximo. Retorna true se o clique foi despachado, false se a
     * aba não foi encontrada (o chamador usa outro fallback).
     */
    fun clickHomeTab(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        return clickHomeTabRecursive(root, null)
    }

    private fun clickHomeTabRecursive(
        node: AccessibilityNodeInfo,
        clickableAncestor: AccessibilityNodeInfo?
    ): Boolean {
        val description = node.contentDescription?.toString()
        if (description != null &&
            HOME_TAB_LABELS.any { description.equals(it, ignoreCase = true) }
        ) {
            val target = if (node.isClickable) node else clickableAncestor
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            // Achou o rótulo, mas o clique não foi despachado: continua
            // procurando, pode haver outro nó com o mesmo rótulo.
        }
        val nextAncestor = if (node.isClickable) node else clickableAncestor
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val clicked = clickHomeTabRecursive(child, nextAncestor)
            child.recycle()
            if (clicked) return true
        }
        return false
    }

    // ---------- varredura de sinais do visualizador ----------

    private fun collectSignals(root: AccessibilityNodeInfo): ViewerSignals? {
        val screenBounds = Rect()
        root.getBoundsInScreen(screenBounds)
        val width = screenBounds.width()
        val height = screenBounds.height()
        if (width <= 0 || height <= 0) return null
        val signals = ViewerSignals(height)
        val bounds = Rect()
        collectSignalsRecursive(root, signals, bounds, width, height, 0)
        return signals
    }

    private fun collectSignalsRecursive(
        node: AccessibilityNodeInfo,
        signals: ViewerSignals,
        bounds: Rect,
        width: Int,
        height: Int,
        depth: Int
    ) {
        if (depth > MAX_TRAVERSAL_DEPTH) return
        node.getBoundsInScreen(bounds)
        val desc = node.contentDescription?.toString()
        val text = node.text?.toString()

        if (node.isVisibleToUser) {
            // Cabeçalho "Reels" no topo da tela (texto exato, área pequena).
            // Sem saída antecipada: a varredura precisa continuar para
            // coletar o estado das abas — a regra exige a aba Reels
            // selecionada E o veto por outra aba, junto com o sinal do
            // visualizador.
            if (text != null &&
                text.equals("Reels", ignoreCase = true) &&
                bounds.top < (height * 0.22).toInt() &&
                bounds.height() < (height * 0.10).toInt() &&
                bounds.width() < (width * 0.5).toInt()
            ) {
                signals.reelsHeader = true
            }
            // Ação do visualizador na lateral direita, na faixa vertical
            // do meio da tela (o feed tem só o salvar à direita; os
            // stories têm curtir/enviar na mesma linha, embaixo).
            val label = desc ?: text
            if (label != null && matchesActionLabel(label)) {
                val cx = bounds.centerX()
                val cy = bounds.centerY()
                if (cx > (width * 0.70).toInt() &&
                    cy > (height * 0.30).toInt() &&
                    cy < (height * 0.90).toInt()
                ) {
                    signals.rightActionCentersY.add(cy)
                }
            }
            // Abas da barra inferior e Direct. A seleção é coletada
            // sempre, mesmo quando o cabeçalho já foi encontrado: a
            // regra exige a aba Reels selecionada E o veto por outra
            // aba, junto com o sinal do visualizador.
            if (desc != null && node.isSelected) {
                if (desc.equals("Reels", ignoreCase = true)) {
                    signals.reelsTabSelected = true
                }
                if (labelMatches(desc, OTHER_TAB_LABELS)) {
                    signals.otherTabSelected = true
                }
            }
        }
        for (i in 0 until node.childCount) {
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            } ?: continue
            collectSignalsRecursive(child, signals, bounds, width, height, depth + 1)
            child.recycle()
        }
    }

    /**
     * Compara o rótulo com a lista por igualdade ou por prefixo: o
     * Instagram acrescenta texto aos rótulos das abas ("Search and
     * Explore", "Messages, 10 unread"), e a igualdade exata não os pegava.
     */
    private fun labelMatches(description: String, labels: Set<String>): Boolean {
        return labels.any { label ->
            description.equals(label, ignoreCase = true) ||
                description.startsWith("$label ", ignoreCase = true) ||
                description.startsWith("$label,", ignoreCase = true)
        }
    }

    private fun matchesActionLabel(label: String): Boolean {
        return ACTION_LABELS.any { action ->
            label.equals(action, ignoreCase = true) ||
                label.startsWith("$action ", ignoreCase = true) ||
                label.startsWith("$action,", ignoreCase = true)
        }
    }
}
