package com.jackdev085.bloqueadorinstagram

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Serviço de acessibilidade que:
 * 1. Conta o tempo da sessão atual do Instagram (desde que ele veio para o
 *    primeiro plano) e mostra num overlay no topo da tela. O fundo do
 *    timer muda com o tempo: preto até 1 min, amarelo de 1 a 3 min e
 *    vermelho a partir de 3 min.
 * 2. Detecta o visualizador de Reels (ver [ReelsDetector]) e bloqueia:
 *    pausa o vídeo clicando no próprio nó do player (ou no botão de
 *    pausa, quando o Instagram expõe um) e mostra um overlay em tela
 *    cheia com a mensagem. A mensagem fica na tela até o usuário tocar
 *    no botão "Voltar para o início", que volta para a página inicial
 *    do Instagram (o feed) — clicando na aba "Página inicial" da barra
 *    inferior, ou com o botão voltar do sistema se ela não for encontrada.
 *    Não há retorno automático.
 * 3. Observa o toque e a seleção da aba Reels (TYPE_VIEW_CLICKED e
 *    TYPE_VIEW_SELECTED) e dispara o bloqueio na hora, antes mesmo de a
 *    tela de Reels terminar de abrir. A checagem periódica (a cada
 *    ~150 ms, nas mudanças de conteúdo da janela) é a rede de segurança:
 *    ela confirma o visualizador pelos sinais positivos e pausa o vídeo
 *    assim que ele aparece, qualquer que seja a origem (aba Reels,
 *    story, feed ou grade do perfil).
 *
 * (v0.1.4) Regra do Jack: o bloqueio SÓ dispara quando o ícone do
 * Reels estiver ativado na barra inferior E o visualizador estiver de
 * fato aberto (ver [ReelsDetector.evaluate]: aba Reels selecionada,
 * nenhuma outra aba selecionada — veto — e sinal positivo do
 * visualizador). E a mensagem aparece APENAS UMA VEZ por ativação
 * ([blockLatched]): depois que dispara, não dispara de novo enquanto o
 * Reels continuar ativado; a trava só é liberada quando o Reels deixa
 * de estar ativado. Um toque real na aba Reels é uma nova ativação e
 * rearma a trava.
 *
 * (v0.1.3) A detecção NÃO usa mais o estado "aba Reels selecionada"
 * sozinha: o teste no aparelho mostrou que o Instagram mantém esse nó
 * como selecionado mesmo no feed e na caixa de entrada de DMs, e a
 * mensagem disparava onde não devia. Agora só bloqueia com sinal
 * positivo do visualizador (cabeçalho "Reels" ou coluna de ações na
 * direita) e com a aba "Página inicial" não selecionada.
 *
 * Privacidade: o serviço só lê a janela ativa quando o pacote em primeiro
 * plano é o Instagram, e só procura pelos sinais do visualizador de
 * Reels. Nenhum conteúdo de outros apps é lido, e nada é enviado para
 * lugar nenhum — tudo acontece no aparelho.
 */
class ReelsBlockerService : AccessibilityService() {

    companion object {
        const val PREFS_NAME = "bloqueador_prefs"
        const val KEY_ENABLED = "blocking_enabled"
        const val INSTAGRAM_PACKAGE = "com.instagram.android"
        const val BLOCK_MESSAGE = "Reels bloqueado. Você escolheu passar menos tempo aqui."
        private const val DETECTION_THROTTLE_MILLIS = 150L

        /**
         * Atraso entre a pausa e a exibição do overlay. A pausa é feita
         * por ação direta no nó do player (não depende da tela estar
         * livre), então o atraso é curto: só dá tempo de a ação chegar
         * antes de o overlay cobrir a tela para o gesto de fallback.
         */
        private const val BLOCK_OVERLAY_DELAY_MILLIS = 300L

        /**
         * Janela de graça após o retorno ao feed: a detecção fica pausada
         * por esse tempo, para a interface terminar a transição sem
         * re-bloquear.
         */
        private const val RETURN_GRACE_MILLIS = 2000L

        /** Limiares da cor do timer: 1 min (amarelo) e 3 min (vermelho). */
        private const val TIMER_YELLOW_MILLIS = 60_000L
        private const val TIMER_RED_MILLIS = 180_000L

        /** Pacote da System UI — janelas dele não significam troca de app. */
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

        /** Início da sessão atual do Instagram (0 = sem sessão ativa). */
        @Volatile
        var sessionStartMillis: Long = 0L

        /** Verdadeiro enquanto o Instagram está em primeiro plano. */
        @Volatile
        var isInstagramForeground: Boolean = false

        fun formatElapsed(elapsedMillis: Long): String {
            val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(elapsedMillis)
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var timerView: View? = null
    private var timerContainer: View? = null
    private var timerPrefix: TextView? = null
    private var timerText: TextView? = null
    private var blockView: View? = null

    /**
     * Trava de "uma vez por ativação" (regra da v0.1.4): verdadeira
     * depois que o bloqueio disparou para a ativação atual do Reels.
     * Enquanto estiver armada, o bloqueio não dispara de novo — mesmo
     * que os sinais oscilem ou a checagem rode várias vezes. Só é
     * liberada quando o Reels deixa de estar ativado (outra aba
     * selecionada, ou nem aba Reels nem visualizador presentes), ou
     * quando o Instagram sai do primeiro plano. Um toque real na aba
     * Reels é uma nova ativação: libera a trava e pode bloquear de novo.
     * A trava NÃO é liberada pelo retorno ao feed: é a próxima checagem
     * que libera, quando vê outra aba selecionada — assim um sinal
     * "grudado" do visualizador não re-bloqueia sozinho.
     */
    private var blockLatched = false
    private var lastDetectionMillis = 0L
    private var suppressDetectionUntilMillis = 0L

    /**
     * Estado da pausa, por bloqueio: o toque na superfície do vídeo
     * alterna pausa/reprodução, então só pode acontecer uma vez por
     * bloqueio; o gesto de fallback só tem uma nova tentativa.
     * Resetados em [triggerBlock] e em [goToInstagramHome].
     */
    private var surfaceTapAttempted = false
    private var gestureRetried = false

    private val prefs: SharedPreferences by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val timerTick = object : Runnable {
        override fun run() {
            if (isInstagramForeground && sessionStartMillis > 0) {
                val elapsed = System.currentTimeMillis() - sessionStartMillis
                timerText?.text = formatElapsed(elapsed)
                applyTimerColors(elapsed)
                handler.postDelayed(this, 1000)
            }
        }
    }

    private val showOverlayRunnable = Runnable {
        showBlockOverlay()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SELECTED -> {
                // Toque ou seleção da aba Reels: o sinal mais rápido de
                // que um Reel vai abrir. (A aba do Instagram nem sempre
                // gera TYPE_VIEW_CLICKED — a seleção e a checagem
                // periódica cobrem os casos em que o clique não chega.)
                if (pkg == INSTAGRAM_PACKAGE) {
                    onReelsTabActivated(event)
                }
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (pkg == INSTAGRAM_PACKAGE) {
                    onInstagramForeground()
                    checkForReelsThrottled()
                } else if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    // Nem toda mudança de janela significa que o Instagram
                    // saiu do primeiro plano: os próprios overlays do app,
                    // janelas de sistema e o teclado disparam esse evento
                    // com outro pacote enquanto o Instagram continua por
                    // baixo. Só zera a sessão se o pacote em primeiro
                    // plano de fato mudou para outro app.
                    if (hasInstagramLeftForeground()) {
                        onInstagramBackground()
                    }
                }
            }
        }
    }

    override fun onInterrupt() {
        // Sem ação: overlays são removidos em onDestroy.
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(timerTick)
        handler.removeCallbacks(showOverlayRunnable)
        hideTimer()
        hideBlockOverlay()
        sessionStartMillis = 0L
        isInstagramForeground = false
    }

    // ---------- sessão do Instagram ----------

    private fun onInstagramForeground() {
        if (!isInstagramForeground) {
            isInstagramForeground = true
            sessionStartMillis = System.currentTimeMillis()
            showTimer()
            handler.removeCallbacks(timerTick)
            handler.post(timerTick)
        }
    }

    private fun onInstagramBackground() {
        if (!isInstagramForeground && sessionStartMillis == 0L) return
        isInstagramForeground = false
        sessionStartMillis = 0L
        blockLatched = false
        surfaceTapAttempted = false
        gestureRetried = false
        handler.removeCallbacks(timerTick)
        handler.removeCallbacks(showOverlayRunnable)
        hideTimer()
        hideBlockOverlay()
    }

    /**
     * Confirma, pela janela ativa no momento, se o Instagram realmente
     * deixou o primeiro plano. Retorna false quando não dá para afirmar
     * (sem janela ativa legível) ou quando a janela é dos próprios
     * overlays do app, da System UI ou do teclado — nesses casos a
     * sessão continua.
     */
    private fun hasInstagramLeftForeground(): Boolean {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return false
        val activePkg = try {
            root.packageName?.toString()
        } finally {
            root.recycle()
        }
        return activePkg != null &&
            activePkg != INSTAGRAM_PACKAGE &&
            activePkg != packageName &&
            activePkg != SYSTEM_UI_PACKAGE &&
            !isKeyboardPackage(activePkg)
    }

    private fun isKeyboardPackage(pkg: String): Boolean {
        return pkg.contains("inputmethod", ignoreCase = true) ||
            pkg.contains("keyboard", ignoreCase = true)
    }

    // ---------- detecção de Reels ----------

    private fun checkForReelsThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastDetectionMillis < DETECTION_THROTTLE_MILLIS) return
        lastDetectionMillis = now
        checkForReels()
    }

    /** Checagem sem throttle (nova tentativa após o gesto de pausa falhar). */
    private fun checkForReelsNow() {
        lastDetectionMillis = System.currentTimeMillis()
        checkForReels()
    }

    private fun checkForReels() {
        val now = System.currentTimeMillis()
        if (now < suppressDetectionUntilMillis) return
        if (!prefs.getBoolean(KEY_ENABLED, true)) return
        if (!isInstagramForeground) return

        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return
        try {
            // Regra da v0.1.4: só bloqueia com a aba Reels ativada, sem
            // veto de outra aba e com o visualizador confirmado.
            val eval = ReelsDetector.evaluate(root) ?: return
            // Libera a trava quando o Reels deixa de estar ativado: outra
            // aba ficou selecionada, ou nem a aba Reels nem o visualizador
            // estão mais presentes. Sem isso, um sinal "grudado" na árvore
            // re-bloquearia sozinho depois do retorno ao feed. Estados
            // contraditórios (Reels e outra aba selecionados) caem no veto
            // e liberam a trava, porque o veto vence.
            if (eval.otherTabSelected ||
                (!eval.reelsTabSelected && !eval.viewerSignal)
            ) {
                blockLatched = false
            }
            if (eval.shouldBlock && !blockLatched) {
                triggerBlock(root)
            } else if (eval.shouldBlock && blockLatched) {
                // O visualizador já está aberto e o bloqueio já disparou
                // para esta ativação, mas o vídeo pode ainda estar tocando
                // (ex.: abriu depois do toque na aba): tenta pausar de
                // novo. A pausa por nó funciona mesmo com o overlay na
                // frente. A trava impede só um NOVO bloqueio, não a pausa.
                pauseReelsVideo(root, viewerConfirmed = true)
            }
        } finally {
            root.recycle()
        }
        // Histerese: depois que o bloqueio disparou, uma checagem
        // negativa isolada NÃO esconde o overlay — a árvore de
        // acessibilidade pode ficar momentaneamente sem os sinais do
        // visualizador durante o vídeo. O overlay só some quando o
        // usuário toca no botão "Voltar para o início" ou quando o
        // Instagram sai do primeiro plano.
    }

    /**
     * Toque ou seleção da aba Reels: o sinal mais rápido de que um Reel
     * vai abrir. Dispara o bloqueio na hora. A sessão começa aqui se
     * ainda não tinha começado. A pausa só acontece se o visualizador
     * já estiver aberto (a checagem periódica pausa assim que ele abrir).
     *
     * Trava (v0.1.4): um toque real (TYPE_VIEW_CLICKED) é uma nova
     * ativação — libera a trava e dispara, mesmo que ela ainda esteja
     * armada da ativação anterior. Uma seleção (TYPE_VIEW_SELECTED)
     * respeita a trava, porque a seleção também pode ser disparada pelo
     * sistema ao redesenhar a barra, sem toque do usuário. Se o overlay
     * já está na tela, o bloqueio já está ativo para esta ativação e o
     * evento é ignorado (não dá para tocar na aba por cima do overlay).
     */
    private fun onReelsTabActivated(event: AccessibilityEvent) {
        if (!prefs.getBoolean(KEY_ENABLED, true)) return
        if (blockView != null) return
        val isClick = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        if (!isClick && blockLatched) return
        val source = event.source ?: return
        val isReelsTab = try {
            ReelsDetector.isReelsTabNode(source)
        } finally {
            source.recycle()
        }
        if (!isReelsTab) return
        if (isClick) blockLatched = false
        onInstagramForeground()
        val root = findInstagramRoot()
        try {
            triggerBlock(root)
        } finally {
            root?.recycle()
        }
    }

    /**
     * Dispara o bloqueio: pausa o vídeo e agenda a mensagem. O overlay
     * só aparece depois de um pequeno atraso, para a pausa (e o gesto de
     * fallback, quando usado) atingir o vídeo antes de o overlay cobrir
     * a tela. Sem retorno automático: a mensagem fica até o usuário tocar
     * no botão. A trava ([blockLatched]) impede que a mesma ativação
     * dispare o bloqueio de novo.
     */
    private fun triggerBlock(root: AccessibilityNodeInfo?) {
        if (blockLatched) return
        blockLatched = true
        surfaceTapAttempted = false
        gestureRetried = false
        pauseReelsVideo(root, viewerConfirmed = false)
        handler.removeCallbacks(showOverlayRunnable)
        handler.postDelayed(showOverlayRunnable, BLOCK_OVERLAY_DELAY_MILLIS)
    }

    /**
     * Pausa o vídeo do Reels. Só tenta pausar quando o visualizador está
     * confirmado aberto (parâmetro ou checagem aqui) — nunca no feed, para
     * não tocar num vídeo do feed por engano. Ordem das tentativas:
     *
     * 1. Botão explícito de pausa do Instagram ("Pausar"), se existir —
     *    seguro, só existe enquanto o vídeo está tocando.
     * 2. Um único clique na superfície do vídeo (alterna pausa e
     *    reprodução, por isso só uma vez por bloqueio).
     * 3. Fallback: gesto no centro da tela, com callback — se for
     *    cancelado, agenda uma nova checagem. Só enquanto o overlay
     *    ainda não subiu (depois disso o gesto bateria no overlay, não
     *    no vídeo; as ações por nó continuam funcionando).
     */
    private fun pauseReelsVideo(root: AccessibilityNodeInfo?, viewerConfirmed: Boolean) {
        if (root == null) return
        val isReels = viewerConfirmed || ReelsDetector.isReelsScreen(root)
        if (!isReels) return
        if (ReelsDetector.isVideoPaused(root)) return

        val pauseButton = ReelsDetector.findPauseButton(root)
        if (pauseButton != null) {
            try {
                pauseButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } catch (_: Exception) {
            } finally {
                pauseButton.recycle()
            }
            return
        }

        if (!surfaceTapAttempted) {
            surfaceTapAttempted = true
            val surface = ReelsDetector.findVideoSurface(root)
            if (surface != null) {
                try {
                    surface.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Exception) {
                } finally {
                    surface.recycle()
                }
                return
            }
        }

        if (blockView == null) {
            dispatchPauseGesture()
        }
    }

    /** Gesto de pausa no centro da tela, com callback e uma nova tentativa. */
    private fun dispatchPauseGesture() {
        if (gestureRetried) return
        gestureRetried = true
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val y = metrics.heightPixels / 2f
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                // Gesto despachado — nada a fazer.
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                // O gesto foi cancelado (ex.: outra interação no caminho):
                // faz uma nova checagem, que tenta a pausa por nó de novo.
                handler.postDelayed({ checkForReelsNow() }, 300)
            }
        }
        dispatchGesture(gesture, callback, handler)
    }

    // ---------- retorno à página inicial do Instagram ----------

    /**
     * Volta para o feed do Instagram: tenta clicar na aba "Página
     * inicial" da barra inferior; se ela não for encontrada, usa o botão
     * voltar do sistema. A trava ([blockLatched]) NÃO é liberada aqui de
     * propósito: é a próxima checagem que libera, quando vê outra aba
     * selecionada — assim um sinal "grudado" do visualizador na árvore
     * não re-bloqueia sozinho depois do retorno. Uma nova ativação
     * (toque na aba Reels) libera a trava e pode bloquear de novo.
     */
    private fun goToInstagramHome() {
        handler.removeCallbacks(showOverlayRunnable)
        // Pausa a detecção durante a transição, para não re-bloquear
        // enquanto a interface ainda mostra os sinais do visualizador.
        suppressDetectionUntilMillis = System.currentTimeMillis() + RETURN_GRACE_MILLIS
        val root = findInstagramRoot()
        val clickedHome = if (root != null) {
            try {
                ReelsDetector.clickHomeTab(root)
            } catch (_: Exception) {
                false
            } finally {
                root.recycle()
            }
        } else {
            false
        }
        if (!clickedHome) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        surfaceTapAttempted = false
        gestureRetried = false
        hideBlockOverlay()
    }

    /**
     * Raiz da janela do Instagram: a janela ativa primeiro; se ela não
     * for do Instagram (ex.: o overlay de bloqueio está na frente),
     * procura nas janelas visíveis. Retorna null se não encontrar.
     * O chamador é dono do nó retornado e deve reciclá-lo.
     */
    private fun findInstagramRoot(): AccessibilityNodeInfo? {
        val active = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        if (active != null) {
            if (active.packageName?.toString() == INSTAGRAM_PACKAGE) return active
            active.recycle()
        }
        return try {
            for (window in windows) {
                val root = window.root ?: continue
                if (root.packageName?.toString() == INSTAGRAM_PACKAGE) return root
                root.recycle()
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    // ---------- overlay do timer (topo) ----------

    private fun showTimer() {
        if (timerView != null) return
        if (!Settings.canDrawOverlays(this)) return // sem a permissão, o timer não aparece
        val wm = windowManager ?: return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_timer, null)
        timerContainer = view.findViewById(R.id.timer_container)
        timerPrefix = view.findViewById(R.id.timer_prefix)
        timerText = view.findViewById(R.id.timer_text)
        timerText?.text = formatElapsed(0)
        applyTimerColors(0)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
        }
        timerView = view
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            timerView = null
            timerContainer = null
            timerPrefix = null
            timerText = null
        }
    }

    private fun hideTimer() {
        val view = timerView ?: return
        timerView = null
        timerContainer = null
        timerPrefix = null
        timerText = null
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        }
    }

    /**
     * Cor do timer pelo tempo de sessão: preto até 1 min, amarelo de 1 a
     * 3 min (texto escuro, para ler sobre o amarelo) e vermelho a partir
     * de 3 min (texto branco).
     */
    private fun applyTimerColors(elapsedMillis: Long) {
        val container = timerContainer ?: return
        when {
            elapsedMillis >= TIMER_RED_MILLIS -> {
                container.setBackgroundColor(Color.parseColor("#D32F2F"))
                timerPrefix?.setTextColor(Color.WHITE)
                timerText?.setTextColor(Color.WHITE)
            }
            elapsedMillis >= TIMER_YELLOW_MILLIS -> {
                container.setBackgroundColor(Color.parseColor("#FFEB3B"))
                timerPrefix?.setTextColor(Color.parseColor("#212121"))
                timerText?.setTextColor(Color.parseColor("#212121"))
            }
            else -> {
                container.setBackgroundColor(Color.parseColor("#CC000000"))
                timerPrefix?.setTextColor(Color.WHITE)
                timerText?.setTextColor(Color.WHITE)
            }
        }
    }

    // ---------- overlay de bloqueio (tela cheia) ----------

    private fun showBlockOverlay() {
        if (blockView != null) return
        val wm = windowManager ?: return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_block, null)
        view.findViewById<TextView>(R.id.block_message).text = BLOCK_MESSAGE
        view.findViewById<Button>(R.id.block_home_button).setOnClickListener {
            goToInstagramHome()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            // Overlay de acessibilidade: funciona sem a permissão de sobreposição,
            // então o bloqueio não depende dela.
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        blockView = view
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            blockView = null
            return
        }
        // Sem retorno automático: a mensagem fica na tela até o usuário
        // tocar no botão "Voltar para o início".
    }

    private fun hideBlockOverlay() {
        val view = blockView ?: return
        blockView = null
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        }
    }
}
