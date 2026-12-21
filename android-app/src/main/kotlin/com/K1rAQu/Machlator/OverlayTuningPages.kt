package com.K1rAQu.Machlator

// The overlay's pages that tune the picture and the speed of the running game. Every change goes to the runtime at
// once (MachlatorJni.nativeSet*) and into LiveSettings; the line under a row's title says what the runtime does with
// the setting right now, and is refreshed twice a second while the panel is open (OverlayHost.ticks).

/**
 * What the player is told when the chosen FSR 3.1 frame generation cannot work (MachlatorJni.nativeGetFsrFgHint): the
 * game gives no motion vectors (its MetalFX upscaler is off; LSFG stands in when it can), or the vectors arrive and no
 * frame is made (a fault of ours: the log is needed). Null for code 0. The panel's status line and the game screen's
 * notice (GameActivity) say the same (user, 2026-12-09).
 */
internal object FsrFgHint {
    const val NONE = 0
    const val NO_VECTORS_LSFG = 1
    const val NO_VECTORS = 2
    const val NO_FRAMES = 3

    fun text(code: Int): String? = when (code) {
        NO_VECTORS_LSFG -> tr("FSR 3.1 frame generation needs the game's MetalFX upscaler: turn it on in the game's " +
            "graphics settings. LSFG makes the frames meanwhile.",
            "Генерации кадров FSR 3.1 нужен апскейлер MetalFX игры: включите его в настройках графики игры. " +
            "Пока кадры делает LSFG.",
            "Генерації кадрів FSR 3.1 потрібен апскейлер MetalFX гри: увімкніть його в налаштуваннях графіки гри. Поки " +
            "кадри робить LSFG.", pt = "A geração de quadros FSR 3.1 precisa do upscaler MetalFX do jogo: ligue-o no jogo ", es = "La generación de fotogramas FSR 3.1 necesita el escalador MetalFX del juego: actívalo en el menú del juego. ")
        NO_VECTORS -> tr("FSR 3.1 frame generation needs the game's MetalFX upscaler: turn it on in the game's " +
            "graphics settings. Until then no frames are added.",
            "Генерации кадров FSR 3.1 нужен апскейлер MetalFX игры: включите его в настройках графики игры. " +
            "Пока кадры не добавляются.",
            "Генерації кадрів FSR 3.1 потрібен апскейлер MetalFX гри: увімкніть його в налаштуваннях графіки гри. Поки " +
            "кадри не додаються.", pt = "A geração de quadros FSR 3.1 precisa do upscaler MetalFX do jogo: ligue-o no jogo ", es = "La generación de fotogramas FSR 3.1 necesita el escalador MetalFX del juego: actívalo en el menú del juego. ")
        NO_FRAMES -> tr("FSR 3.1 frame generation gets the game's motion vectors but makes no frames: this is a " +
            "Machlator fault, please send the log.",
            "Генерация кадров FSR 3.1 получает векторы движения игры, но кадры не строит: это ошибка Machlator, " +
            "пришлите, пожалуйста, лог.",
            "Генерація кадрів FSR 3.1 отримує вектори руху гри, але кадри не будує: це помилка Machlator, надішліть, будь " +
            "ласка, лог.", pt = "A geração de quadros FSR 3.1 obtém os vetores de movimento do jogo, mas não produz quadros: este é um ", es = "La generación de cuadros FSR 3.1 obtiene los vectores de movimiento del juego pero no genera cuadros: esta es una ")
        else -> null
    }
}

/** The picture: the upscaler, frame generation, the game's own frame generation, the frame limit, the screen's shape. */
internal object PicturePage {
    val builders: Map<String, OverlayBuilder> = mapOf(
        "upscaler" to ::upscaler, "frame_gen" to ::frameGen, "game_fg" to ::gameFg, "fps_limit" to ::fpsLimit,
        "screen_rate" to ::screenRate,
        "widescreen" to ::widescreen, "hdr" to ::hdr)

    /**
     * HDR output (user, 2026-12-12): off by default, switched here while the game runs. Off sends the swapchain back to
     * SDR at once; on gives HDR10 when the game asks for it, which a game may do only after it looks at the screen's
     * HDR again (its own HDR menu, or the next start).
     */
    @Suppress("UNUSED_PARAMETER")
    private fun hdr(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.switchRow(tr("HDR output", "Вывод HDR", "Виведення HDR", pt = "Saída HDR", es = "Salida HDR"),
            tr("HDR10 on the screen when the game asks for it. If the picture turns grey or washed out, turn it off. " +
                "After turning it on, pick HDR in the game's settings again or restart the game.",
                "HDR10 на экране, когда игра его просит. Если картинка стала серой или блёклой — выключите. " +
                    "После включения заново выберите HDR в настройках игры или перезапустите её.",
                "HDR10 на екрані, коли гра його просить. Якщо картинка стала сірою або блідою — вимкніть. " +
                    "Після ввімкнення знову виберіть HDR у налаштуваннях гри або перезапустіть її.", pt = "HDR10 na tela quando o jogo pede. Se a imagem ficar cinza ou desbotada, desligue-a. ", es = "HDR10 en pantalla cuando el juego lo pide. Si la imagen se vuelve gris o descolorida, apágala. "),
            live.hdrOutput) { on ->
            live.hdrOutput = on
            MachlatorJni.nativeSetHdrOutput(on && !h.facts.warmupRun)
            h.save()
        }
    }

    /** The upscaler select (user, 2026-12-10): MetalFX's implementation where the game runs it, else FSR 1 / SGSR 1. */
    private fun upscaler(h: OverlayHost, item: OverlayItem) {
        if (OverlayModel.spatialUpscalers(h.facts)) spatial(h) else metalFx(h, item)
    }

    /** The game's own MetalFX upscaler: which implementation runs it. */
    @Suppress("UNUSED_PARAMETER")
    private fun metalFx(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        val st = IntArray(9)  // nativeGetMtlfxState: [0] active, [1] implementation, [2..5] sizes
        val lite = IntArray(3)  // nativeGetFsr4Lite
        val choices = MtlfxUpscaler.choices()
        fun chosen() = MtlfxUpscaler.indexIn(choices, live.upscalerInUse())
        lateinit var row: OverlayRow
        val npuInstalled = Components.npuPack(h.activity) != null
        var npuRow: OverlayRow? = null
        var npuSwitch: android.widget.Switch? = null
        // FSR 3.1's own options: shown while it is the one that runs the upscaler.
        val fsrRows = ArrayList<OverlayRow>()
        fun fsrOptions() = MachlatorJni.nativeSetFsr3Options(live.fsrSharpness, live.fsrDeviceFilter, live.fsrHalfFlow)
        fun refresh() {
            MachlatorJni.nativeGetMtlfxState(st)
            val active = st[0] != 0
            val impl = st[1]
            val inUse = live.upscalerInUse()
            val liteText = if (MtlfxUpscaler.isLite(inUse)) MachlatorJni.nativeGetFsr4Lite(lite) else ""
            val implName = MtlfxUpscaler.label(impl)
            val wanted = MtlfxUpscaler.label(inUse)
            val sizes = "${st[2]}×${st[3]} → ${st[4]}×${st[5]}"
            val text = when {
                !active -> tr("Works when MetalFX is the upscaler chosen in the game's graphics menu; not in use now.",
                    "Работает, когда в графике игры выбран апскейлер MetalFX; сейчас не используется.",
                    "Працює, коли в графіці гри вибрано апскейлер MetalFX; зараз не використовується.", pt = "Funciona quando MetalFX é o ampliador escolhido no menu gráfico do jogo. Não está em uso agora.", es = "Funciona cuando MetalFX es el escalador elegido en el menú de gráficos del juego; no está en uso ahora.")
                inUse == MtlfxUpscaler.OFF -> tr("Now: no upscaler, the frame is only enlarged, $sizes",
                    "Сейчас: без апскейлера, кадр просто увеличивается, $sizes",
                    "Зараз: без апскейлера, кадр просто збільшується, $sizes", pt = "Agora: sem upscaler, o quadro só é ampliado, $sizes", es = "Ahora: sin escalador, el marco solo se amplía, $sizes")
                MtlfxUpscaler.isLite(inUse) -> tr("Now: $implName, $sizes", "Сейчас: $implName, $sizes", "Зараз: $implName, $sizes", pt = "Agora: ${implName}, ${sizes}", es = "Ahora: $implName, $sizes") +
                    "\nFSR 4 Lite: " + MtlfxUpscaler.liteLine(lite[0], lite[1], lite[2], liteText, inUse == MtlfxUpscaler.FSR4_LITE_NPU)
                impl != inUse && inUse != MtlfxUpscaler.OFF -> tr("Now: $implName ($wanted is not possible here, see the log), $sizes",
                    "Сейчас: $implName ($wanted здесь невозможен, см. лог), $sizes",
                    "Зараз: $implName ($wanted тут неможливий, див. лог), $sizes", pt = "Agora: ${implName} (${wanted} não é possível aqui, veja o log), ${sizes}", es = "Ahora: $implName ($wanted no es posible aquí, consulte el registro), $sizes")
                else -> tr("Now: $implName, $sizes", "Сейчас: $implName, $sizes", "Зараз: $implName, $sizes", pt = "Agora: ${implName}, ${sizes}", es = "Ahora: $implName, $sizes")
            }
            row.sub(text, when {
                !active -> Ui.MUTED
                MtlfxUpscaler.isLite(inUse) -> if (lite[0] == MtlfxUpscaler.LITE_FAILED) Ui.WARN else Ui.MUTED
                impl != inUse && inUse != MtlfxUpscaler.OFF -> Ui.WARN
                else -> Ui.MUTED
            })
            val fsr = inUse == MtlfxUpscaler.FSR3
            fsrRows.forEach { it.shown = fsr }
            npuRow?.shown = MtlfxUpscaler.isLite(inUse) && npuInstalled
        }
        val select = h.selectRow(tr("Upscaler", "Апскейлер", "Апскейлер", pt = "Ampliador", es = "escalador"), "", choices.map { MtlfxUpscaler.label(it) }, chosen()) { i ->
            // The Lite starts where its switch below says, also after another upscaler was tried in between.
            live.mtlfxUpscaler = if (choices[i] == MtlfxUpscaler.FSR4_LITE && npuSwitch?.isChecked == true) MtlfxUpscaler.FSR4_LITE_NPU
                else choices[i]
            MachlatorJni.nativeSetMtlfxUpscaler(live.mtlfxUpscaler)
            h.save()
            refresh()
        }
        row = select.row
        // Offered once its files are installed (Components in the launcher), so a phone without them has no dead switch.
        val npu = h.switchRow(tr("FSR 4 Lite on the NPU", "FSR 4 Lite на NPU", "FSR 4 Lite на NPU", pt = "FSR 4 Lite na NPU", es = "FSR 4 Lite en la NPU"),
            tr("More FPS, slower controls: the picture comes one frame later. Off: FSR 4 Lite on the GPU, without that delay.",
                "Больше FPS, но отклик медленнее: картинка выходит на кадр позже. Выключено — FSR 4 Lite на видеоядре, без этой задержки.",
                "Більше FPS, але відгук повільніший: картинка виходить на кадр пізніше. Вимкнено — FSR 4 Lite на відеоядрі, без цієї затримки.", pt = "Mais FPS, controles mais lentos: a imagem aparece um quadro depois. Desligado: FSR 4 Lite na GPU, sem esse atraso.", es = "Más FPS, controles más lentos: la imagen llega un cuadro más tarde. Apagado: FSR 4 Lite en la GPU, sin ese retraso."),
            live.mtlfxUpscaler == MtlfxUpscaler.FSR4_LITE_NPU) { on ->
            if (MtlfxUpscaler.isLite(live.mtlfxUpscaler)) {
                live.mtlfxUpscaler = if (on) MtlfxUpscaler.FSR4_LITE_NPU else MtlfxUpscaler.FSR4_LITE
                MachlatorJni.nativeSetMtlfxUpscaler(live.mtlfxUpscaler)
                h.save()
                refresh()
            }
        }
        npuRow = npu.first
        npuSwitch = npu.second
        fsrRows += h.sliderRow(tr("FSR 3.1 sharpness", "Резкость FSR 3.1", "Різкість FSR 3.1", pt = "Nitidez FSR 3.1", es = "Nitidez FSR 3.1"), "", 0, 100, live.fsrSharpness, 5, { "$it %" },
            onChange = { v ->
                live.fsrSharpness = v
                fsrOptions()
            },
            onDone = { h.save() }).first
        fsrRows += h.switchRow(tr("GPU filter for FSR 3.1", "Фильтр видеоядра для FSR 3.1", "Фільтр відеоядра для FSR 3.1", pt = "Filtro GPU para FSR 3.1", es = "Filtro GPU para FSR 3.1"),
            tr("Less work for the GPU, nearly the same picture. Off: AMD's own filter.",
                "Меньше работы видеоядру, картинка почти та же. Выключено — фильтр AMD.",
                "Менше роботи відеоядру, картинка майже та сама. Вимкнено — фільтр AMD.", pt = "Menos trabalho para a GPU, quase a mesma imagem. Desligado: filtro próprio da AMD.", es = "Menos trabajo para la GPU, casi la misma imagen. Apagado: filtro propio de AMD."), live.fsrDeviceFilter) { on ->
            live.fsrDeviceFilter = on
            fsrOptions()
            h.save()
        }.first
        h.ticks += { refresh() }
    }

    /**
     * A game that does not run a MetalFX upscaler: the present-time AMD FSR 1 or Qualcomm SGSR 1, real spatial upscalers in the
     * runtime (metal_runtime_present.inl). The surface then gets the screen's own size and the frame (the render size)
     * is enlarged into it; with "off" the phone stretches it as before.
     */
    private fun spatial(h: OverlayHost) {
        val live = h.live
        val f = h.facts
        // The size the frame is enlarged to: the screen's pixels at the game's aspect (GameActivity.surfaceSize).
        val b = h.activity.windowManager.currentWindowMetrics.bounds
        val sw = maxOf(b.width(), b.height())
        val sh = minOf(b.width(), b.height())
        val gw = f.renderWidth.coerceAtLeast(1)
        val gh = f.renderHeight.coerceAtLeast(1)
        var ow = sw
        var oh = (sw.toLong() * gh / gw).toInt()
        if (oh > sh) {
            oh = sh
            ow = (sh.toLong() * gw / gh).toInt()
        }
        ow = ow and 1.inv()
        oh = oh and 1.inv()
        val enlarges = ow > gw && oh > gh
        lateinit var sharp: OverlayRow
        lateinit var row: OverlayRow
        // The game's files have a MetalFX upscaler, but it has never run: where the other choices are.
        val later = if (!f.mfxNamed) "" else "\n" + tr("FSR 3.1 and SGSR 2 come here once the game runs MetalFX: turn it on in " +
            "its graphics settings if it has it.",
            "FSR 3.1 и SGSR 2 появятся здесь, когда игра запустит MetalFX: включите его в её настройках графики, если он " +
                "там есть.",
            "FSR 3.1 і SGSR 2 з'являться тут, коли гра запустить MetalFX: увімкніть його в її налаштуваннях графіки, якщо " +
                "він там є.", pt = "FSR 3.1 e SGSR 2 chegam aqui assim que o jogo roda MetalFX: ligue-o ", es = "FSR 3.1 y SGSR 2 vienen aquí una vez que el juego ejecuta MetalFX: actívalo en ")
        // What the frames on the screen really went through, as the runtime tells it.
        val state = IntArray(7)
        fun now(): String {
            MachlatorJni.nativeGetPictureState(state)
            return OverlayModel.pictureLine(state)?.let { "\n" + it } ?: ""
        }
        fun paint() {
            val on = live.spatialUpscaler != LiveSettings.SPATIAL_OFF
            sharp.shown = on && enlarges
            row.sub(when {
                f.warmupRun -> tr("Not in the shader warm-up run.", "Не в прогреве шейдеров.", "Не в прогріві шейдерів.", pt = "Não na corrida de aquecimento do shader.", es = "No en la carrera de calentamiento del sombreador.")
                !enlarges -> tr("The render size (${gw}×$gh) already fills the screen: nothing to enlarge.",
                    "Размер рендера (${gw}×$gh) уже не меньше экрана: увеличивать нечего.",
                    "Розмір рендера (${gw}×$gh) уже не менший за екран: збільшувати нічого.", pt = "A resolução de renderização (${gw}×${gh}) já preenche a tela. Não há o que ampliar.", es = "El tamaño de renderizado (${gw}×$gh) ya llena la pantalla: nada que ampliar.")
                !on -> tr("${gw}×$gh is stretched by the phone. FSR 1 and SGSR 1 enlarge it to ${ow}×$oh themselves: " +
                    "sharper edges, a little GPU time.",
                    "${gw}×$gh растягивает телефон. FSR 1 и SGSR 1 увеличивают его до ${ow}×$oh сами: края чётче, " +
                    "немного времени GPU.",
                    "${gw}×$gh розтягує телефон. FSR 1 і SGSR 1 збільшують його до ${ow}×$oh самі: краї чіткіші, трохи " +
                    "часу GPU.", pt = "${gw}×$gh é esticado pelo telefone. FSR 1 e SGSR 1 ampliam-no para ${ow}×$oh: ", es = "${gw}×$gh está estirado por el teléfono. FSR 1 y SGSR 1 lo amplían a ${ow}×$oh: ")
                live.spatialUpscaler == LiveSettings.SPATIAL_FSR1 ->
                    tr("${gw}×$gh → ${ow}×$oh: EASU edge-aware scaling, then RCAS sharpening.",
                        "${gw}×$gh → ${ow}×$oh: масштабирование EASU по краям, затем резкость RCAS.",
                        "${gw}×$gh → ${ow}×$oh: масштабування EASU по краях, потім різкість RCAS.", pt = "${gw}×${gh} → ${ow}×${oh}: escala com reconhecimento de borda EASU e, em seguida, nitidez RCAS.", es = "${gw}×$gh → ${ow}×$oh: escalado EASU con reconocimiento de bordes, luego afilado RCAS.")
                else -> tr("${gw}×$gh → ${ow}×$oh in one pass, made for phone GPUs.",
                    "${gw}×$gh → ${ow}×$oh за один проход, сделан для GPU телефонов.",
                    "${gw}×$gh → ${ow}×$oh за один прохід, зроблений для GPU телефонів.", pt = "${gw}×${gh} → ${ow}×${oh} em uma passagem, feito para GPUs de telefone.", es = "${gw}×$gh → ${ow}×$oh en una sola pasada, diseñado para GPU de teléfonos.")
            } + now() + later)
        }
        row = h.selectRow(tr("Upscaler", "Апскейлер", "Апскейлер", pt = "Ampliador", es = "escalador"), "", LiveSettings.SPATIAL_LABELS, live.spatialUpscaler,
            enabled = { i -> i == LiveSettings.SPATIAL_OFF || (enlarges && !f.warmupRun) },
            onDisabled = { h.toast(tr("Nothing to enlarge in this run", "В этом запуске увеличивать нечего", "У цьому запуску збільшувати нічого", pt = "Nada a ampliar nesta corrida", es = "Nada que ampliar en esta carrera.")) }) { i ->
            live.spatialUpscaler = i
            h.save()
            h.onUpscaler()
            paint()
        }.row
        sharp = h.sliderRow(tr("Sharpness", "Резкость", "Різкість", pt = "Nitidez", es = "Nitidez"), "", 0, 100, live.spatialSharpness, 5, { "$it %" },
            onChange = { v ->
                live.spatialSharpness = v
                h.onUpscaler()
            },
            onDone = { h.save() }).first
        paint()
        h.ticks += { paint() }
    }

    /**
     * Frame generation (user, 2026-12-10): one select, off / LSFG / FSR 3.1. FSR 3.1 only for a game that runs a MetalFX
     * upscaler (it needs its motion vectors) and without a multiplier (it makes one frame per game frame); LSFG greyed
     * out without a Lossless.dll, its multiplier and settings shown only while it is chosen.
     */
    private fun frameGen(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        val f = h.facts
        val choices = OverlayModel.frameGenChoices(f)
        val labels = choices.map {
            when (it) {
                FrameGenChoice.OFF -> tr("Off", "Выкл", "Вимк", pt = "Desligado", es = "Apagado")
                FrameGenChoice.LSFG -> "LSFG"
                FrameGenChoice.FSR -> "FSR 3.1"
            }
        }
        if (f.warmupRun) {
            h.row(tr("Frame generation", "Генерация кадров", "Генерація кадрів", pt = "Geração de quadros", es = "Generación de cuadros"), tr("Unavailable in this run: the shader warm-up shows no game.",
                "Недоступна в этом запуске: прогрев шейдеров игру не показывает.",
                "Недоступна в цьому запуску: прогрів шейдерів гру не показує.", pt = "Indisponível nesta execução: a preparação de shaders não mostra nenhum jogo.", es = "No disponible en esta ejecución: el calentamiento del sombreador no muestra ningún juego."), tag = h.tagOf(item))
            return
        }
        fun choice() = OverlayModel.frameGenChoice(live.frameGen, live.fgEngine == LiveSettings.FG_ENGINE_FSR, f)
        val lsfgRows = ArrayList<OverlayRow>()
        val fsrRows = ArrayList<OverlayRow>()
        fun paint() {
            val c = choice()
            lsfgRows.forEach { it.shown = c == FrameGenChoice.LSFG }
            fsrRows.forEach { it.shown = c == FrameGenChoice.FSR }
        }
        fun apply() {
            val engine = if (choice() == FrameGenChoice.FSR) LiveSettings.FG_ENGINE_FSR else LiveSettings.FG_ENGINE_LSFG
            MachlatorJni.nativeSetFrameGenEngine(engine)
            MachlatorJni.nativeSetFrameGen(live.frameGen, live.fgFlow, live.fgPerformance)
            MachlatorJni.nativeSetFsrUiFix(live.fsrUiHudless, live.fsrHudMask)
            h.save()
            paint()
        }
        val main = h.selectRow(tr("Frame generation", "Генерация кадров", "Генерація кадрів", pt = "Geração de quadros", es = "Generación de cuadros"), "", labels, choices.indexOf(choice()).coerceAtLeast(0),
            enabled = { i -> OverlayModel.frameGenEnabled(choices[i], f) },
            onDisabled = {
                h.toast(tr("LSFG needs a Lossless.dll chosen in the launcher (Components) before the game starts",
                    "Для LSFG нужен Lossless.dll, выбранный в лаунчере («Компоненты») до запуска игры",
                    "Для LSFG потрібен Lossless.dll, вибраний у лаунчері («Компоненти») до запуску гри", pt = "LSFG precisa de um Lossless.dll escolhido no inicializador (Componentes) antes do jogo começar", es = "LSFG necesita un Lossless.dll elegido en el iniciador (Componentes) antes de que comience el juego"), long = true)
            }) { i ->
            when (choices[i]) {
                FrameGenChoice.OFF -> live.frameGen = 0
                FrameGenChoice.LSFG -> {
                    live.fgEngine = LiveSettings.FG_ENGINE_LSFG
                    live.frameGen = live.lsfgMultiplier
                }
                FrameGenChoice.FSR -> {
                    live.fgEngine = LiveSettings.FG_ENGINE_FSR
                    live.frameGen = 2  // one generated frame per game frame
                }
            }
            apply()
        }.row
        lsfgRows += h.selectRow(tr("LSFG multiplier", "Множитель LSFG", "Множник LSFG", pt = "Multiplicador LSFG", es = "multiplicador LSFG"), "", LiveSettings.LSFG_MULTIPLIERS.map { "×$it" },
            LiveSettings.LSFG_MULTIPLIERS.indexOf(live.lsfgMultiplier).coerceAtLeast(0)) { i ->
            live.lsfgMultiplier = LiveSettings.LSFG_MULTIPLIERS[i]
            if (choice() == FrameGenChoice.LSFG) live.frameGen = live.lsfgMultiplier
            apply()
        }.row
        lsfgRows += h.selectRow(tr("LSFG mode", "Режим LSFG", "Режим LSFG", pt = "Modo LSFG", es = "modo LSFG"), "", listOf(tr("Performance", "Скорость", "Швидкість", pt = "Desempenho", es = "Rendimiento"), tr("Quality", "Качество", "Якість", pt = "Qualidade", es = "Calidad")),
            if (live.fgPerformance) 0 else 1) { i ->
            live.fgPerformance = i == 0
            apply()
        }.row
        lsfgRows += h.selectRow(tr("Motion field resolution", "Разрешение поля движения", "Роздільність поля руху", pt = "Resolução do campo de movimento", es = "Resolución del campo de movimiento"),
            tr("Lower is faster; higher follows fine motion better.", "Ниже — быстрее, выше — точнее мелкое движение.",
                "Нижче — швидше, вище — точніший дрібний рух.", pt = "Quanto menor é mais rápido; mais alto segue melhor o movimento fino.", es = "Más bajo es más rápido; más alto sigue mejor el movimiento fino."),
            LiveSettings.FG_FLOW_VALUES.map { "$it %" }, LiveSettings.FG_FLOW_VALUES.indexOf(live.fgFlow).coerceAtLeast(0)) { i ->
            live.fgFlow = LiveSettings.FG_FLOW_VALUES[i]
            apply()
        }.row
        fsrRows += h.switchRow(tr("Auto-HUDLess", "Auto-HUDLess", "Auto-HUDLess", pt = "Auto-HUDLess", es = "Sin HUD automático"),
            tr("Captures the scene before the first interface pass: a steadier HUD.",
                "Снимок сцены до первого прохода интерфейса: HUD дрожит меньше.",
                "Знімок сцени до першого проходу інтерфейсу: HUD тремтить менше.", pt = "Captura a cena antes da primeira passagem da interface: um HUD mais estável.", es = "Captura la escena antes del primer paso de la interfaz: un HUD más estable."), live.fsrUiHudless) { on ->
            live.fsrUiHudless = on
            apply()
        }.first
        fsrRows += h.switchRow(tr("Fast motion search", "Быстрый поиск движения", "Швидкий пошук руху", pt = "Pesquisa de movimento rápido", es = "Búsqueda de movimiento rápido"),
            tr("At half the frame's size: less GPU work, shadows and particles a little rougher.",
                "В половину размера кадра: меньше работы видеоядру, тени и частицы чуть грубее.",
                "У половину розміру кадру: менше роботи відеоядру, тіні й частинки трохи грубіші.", pt = "Com metade do tamanho do quadro: menos trabalho de GPU, sombras e partículas um pouco mais ásperas.", es = "Con la mitad del tamaño del fotograma: menos trabajo de GPU, sombras y partículas un poco más ásperas."), live.fsrHalfFlow) { on ->
            live.fsrHalfFlow = on
            MachlatorJni.nativeSetFsr3Options(live.fsrSharpness, live.fsrDeviceFilter, live.fsrHalfFlow)
            h.save()
        }.first
        fsrRows += h.switchRow(tr("Keep the HUD still", "Удерживать HUD на месте", "Утримувати HUD на місці", pt = "Mantenha o HUD imóvel", es = "Mantenga el HUD quieto"),
            tr("For games without a separate picture of the scene: finds the HUD in the frames so it does not slide with the camera.",
                "Для игр, где нет отдельной картинки без HUD: находит его в кадрах, чтобы он не ездил за камерой.",
                "Для ігор, де немає окремої картинки без HUD: знаходить його в кадрах, щоб він не їздив за камерою.", pt = "Para jogos sem imagem separada da cena: encontra o HUD nos frames para que não deslize com a câmera.", es = "Para juegos sin una imagen separada de la escena: busca el HUD en los marcos para que no se deslice con la cámara."),
            live.fsrHudMask) { on ->
            live.fsrHudMask = on
            apply()
        }.first
        paint()
        h.ticks += {
            val c = choice()
            val st = when {
                c == FrameGenChoice.OFF -> tr("Frames between the game's own: smoother motion, one game frame more latency.",
                    "Кадры между кадрами игры: плавнее, но отклик позже на один кадр.",
                    "Кадри між кадрами гри: плавніше, але відгук пізніше на один кадр.", pt = "Quadros entre os do próprio jogo: movimento mais suave, um quadro de jogo a mais latência.", es = "Cuadros entre los propios del juego: movimiento más suave, un cuadro del juego más latencia.")
                c == FrameGenChoice.FSR -> FsrFgHint.text(MachlatorJni.nativeGetFsrFgHint())?.let { "! $it" }
                    ?: MachlatorJni.nativeGetFrameGenStatus()
                else -> MachlatorJni.nativeGetFrameGenStatus()
            }
            main.sub(st.removePrefix("! "), if (st.startsWith("!")) Ui.DANGER else Ui.MUTED)
        }
    }

    /** The game's own frame generation (its "Frame Generation: MetalFX" setting): what makes the generated frame. */
    @Suppress("UNUSED_PARAMETER")
    private fun gameFg(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        lateinit var row: OverlayRow
        fun refresh() {
            val st = MachlatorJni.nativeGetGameFgStatus()
            // ". <engine>: <why>" = the chosen engine made no frame (game_fg_status_text, metal_runtime_mtlfx.inl).
            row.sub(st.ifEmpty { tr("Turned on in the game: Graphics → Frame Generation → MetalFX. Not active now.",
                "Включается в игре: Графика → Генерация кадров → MetalFX. Сейчас не работает.",
                "Вмикається в грі: Графіка → Генерація кадрів → MetalFX. Зараз не працює.", pt = "Ativado no jogo: Gráficos → Geração de quadros → MetalFX. Não está ativo agora.", es = "Activado en el juego: Gráficos → Generación de fotogramas → MetalFX. No activo ahora.") },
                if (st.contains(". LSFG:") || st.contains(". FSR 3.1:")) Ui.WARN else Ui.MUTED)
        }
        row = h.selectRow(tr("Game frame generation", "Генерация кадров игры", "Генерація кадрів гри", pt = "Geração de frames de jogo", es = "Generación de fotogramas de juego"), "", LiveSettings.GAME_FG_LABELS,
            LiveSettings.gameFgIndex(live.gameFgEngine),
            enabled = { i -> LiveSettings.GAME_FG_CHOICES[i] != LiveSettings.GAME_FG_LSFG || h.facts.frameGenLaunched },
            onDisabled = {
                h.toast(tr("LSFG needs a Lossless.dll chosen in the launcher before the game starts",
                    "Для LSFG нужен Lossless.dll, выбранный в лаунчере до запуска игры",
                    "Для LSFG потрібен Lossless.dll, вибраний у лаунчері до запуску гри", pt = "LSFG precisa de um Lossless.dll escolhido no inicializador antes do jogo começar", es = "LSFG necesita un Lossless.dll elegido en el iniciador antes de que comience el juego"), long = true)
            }) { i ->
            live.gameFgEngine = LiveSettings.GAME_FG_CHOICES[i]
            MachlatorJni.nativeSetGameFg(live.gameFgEngine)
            h.save()
            refresh()
        }.row
        h.ticks += { refresh() }
    }

    /** The frame limit: one slider, off or 10 to 120 in steps of 5 (user, 2026-12-10; the first page's copy is gone). */
    @Suppress("UNUSED_PARAMETER")
    private fun fpsLimit(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.sliderRow(tr("Frame limit", "Лимит кадров", "Ліміт кадрів", pt = "Limite de quadros", es = "Límite de fotograma"),
            tr("An even pace: less heat and stutter. With frame generation, a little below what the game holds steadily.",
                "Ровный темп: меньше нагрев и рывки. С генерацией кадров ставьте чуть ниже того, что игра держит стабильно.",
                "Рівний темп: менше нагріву й ривків. З генерацією кадрів ставте трохи нижче того, що гра тримає стабільно.", pt = "Um ritmo uniforme: menos calor e gagueira. Com a geração de frames, um pouco abaixo do que o jogo mantém de forma constante.", es = "Un ritmo uniforme: menos calor y tartamudeo. Con generación de fotogramas, un poco por debajo de lo que el juego aguanta de forma constante."),
            LiveSettings.FPS_SLIDER_OFF, LiveSettings.FPS_LIMIT_MAX, LiveSettings.fpsToSlider(live.fpsLimit), LiveSettings.FPS_STEP,
            { LiveSettings.fpsSliderText(it) },
            onChange = { pos ->
                live.fpsLimit = LiveSettings.fpsFromSlider(pos)
                MachlatorJni.nativeSetFpsLimit(live.fpsLimit)
            },
            onDone = { h.save() })
    }

    /** The screen rate the game is told, next to the limit (user, 2026-12-13: not found in the launcher alone). */
    private fun screenRate(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.selectRow(tr("Screen rate for the game", "Частота экрана для игры", "Частота екрана для гри", pt = "Taxa da tela para o jogo", es = "Tasa de pantalla para el juego."),
            tr("What the game takes for its screen's refresh rate. 60 Hz: less heat. With frame generation it is always 60 Hz.",
                "Какую частоту экрана видит игра. 60 Гц: меньше нагрев. С генерацией кадров всегда 60 Гц.",
                "Яку частоту екрана бачить гра. 60 Гц: менше нагріву. З генерацією кадрів завжди 60 Гц.", pt = "O que o jogo usa como taxa de atualização da tela. 60 Hz gera menos calor. Com geração de quadros, são sempre 60 Hz.", es = "Lo que toma el juego como frecuencia de actualización de su pantalla. 60 Hz: menos calor. En la generación de cuadros siempre es 60 Hz."),
            LiveSettings.SCREEN_RATE_LABELS, live.screenRate, tag = h.tagOf(item)) { i ->
            live.screenRate = i
            h.save()
        }
    }

    /** The whole screen or the launcher's ratio (user, 2026-12-19: the ratios themselves are the launcher's only). */
    @Suppress("UNUSED_PARAMETER")
    private fun widescreen(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.switchRow(tr("Full screen", "На весь экран", "На весь екран", pt = "Tela inteira", es = "Pantalla completa"),
            tr("No black bars. A game that follows its screen's size shows more of the picture; another one is enlarged until it covers the screen.",
                "Без чёрных полос. Игра, которая подстраивается под размер экрана, покажет больше; остальные увеличатся, пока не закроют экран.",
                "Без чорних смуг. Гра, яка підлаштовується під розмір екрана, покаже більше; інші збільшаться, доки не закриють екран.", pt = "Sem barras pretas. Um jogo que segue o tamanho da tela mostra mais imagem; outro é ampliado até cobrir a tela.", es = "Sin barras negras. Un juego que sigue el tamaño de su pantalla muestra más imagen; otro se amplía hasta cubrir la pantalla."),
            live.widescreen) { on ->
            live.aspectMode = ScreenShape.forFullScreen(on, h.facts.launchedAspect)
            h.onAspect(live.aspectMode)
            h.save()
            h.rebuild()  // the choice below, and the spatial upscaler's sizes, which follow the new shape
        }
        if (!live.widescreen) return
        h.selectRow(tr("If the game keeps its shape", "Если игра не подстроилась", "Якщо гра не підлаштувалася", pt = "Se o jogo mantiver sua forma", es = "Si el juego mantiene su forma"),
            tr("Cut edges: right proportions, but the top and bottom of the picture, with what the game shows there, are lost. Stretch: everything is seen, but wider than it should be.",
                "«Обрезать края»: пропорции верные, но верх и низ картинки вместе с тем, что там показывает игра, не видны. «Растянуть»: видно всё, но картинка шире, чем должна быть.",
                "«Обрізати краї»: пропорції правильні, але верх і низ картинки разом із тим, що там показує гра, не видно. «Розтягнути»: видно все, але картинка ширша, ніж має бути.", pt = "Bordas cortadas: proporções corretas, mas a parte superior e inferior da imagem, com o que o jogo ali mostra, se perdem. Alongamento: tudo é visto, mas mais largo do que deveria.", es = "Bordes cortados: proporciones correctas, pero se pierden la parte superior e inferior de la imagen, con lo que muestra el juego allí. Estiramiento: se ve todo, pero más ancho de lo que debería ser."),
            listOf(tr("Cut edges", "Обрезать края", "Обрізати краї", pt = "Cortar bordas", es = "Cortar bordes"), tr("Stretch", "Растянуть", "Розтягнути", pt = "Esticar", es = "Estirar")),
            if (live.fullScreenStretch) 1 else 0) { i ->
            live.fullScreenStretch = i == 1
            MachlatorJni.nativeSetScreenFill(ScreenShape.fill(live.aspectMode, live.fullScreenStretch))
            h.save()
        }
    }
}

/** Speed and heat: the GPU's clock, Android's hints, latency, the thermal guard, the cores. */
internal object PerformancePage {
    val builders: Map<String, OverlayBuilder> = mapOf(
        "gpu_turbo" to ::gpuTurbo, "adpf" to ::adpf, "latency" to ::latency, "thermal" to ::thermal, "cpu_cores" to ::cpuCores)

    @Suppress("UNUSED_PARAMETER")
    private fun gpuTurbo(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        lateinit var sel: OverlaySelect
        sel = h.selectRow("GPU Turbo", tr("Max clock: the highest clock heat allows. Awake: the GPU never powers down. Both heat more.",
            "«Макс. частота»: самая высокая частота, какую позволяет нагрев. «Не спать»: GPU не выключается. Оба греют сильнее.",
            "«Макс. частота»: найвища частота, яку дозволяє нагрів. «Не спати»: GPU не вимикається. Обидва гріють сильніше.", pt = "Relógio máximo: o maior calor do relógio permite. Acordado: a GPU nunca desliga. Ambos aquecem mais.", es = "Reloj máximo: el calor de reloj más alto que permite. Despierto: la GPU nunca se apaga. Ambos calientan más."),
            LiveSettings.TURBO_LABELS, live.gpuTurbo) { i ->
            if (MachlatorJni.nativeSetGpuTurbo(i)) {
                live.gpuTurbo = i
                h.save()
            } else {
                h.toast(tr("The kernel refused the GPU Turbo request (see the log)", "Ядро отклонило запрос GPU Turbo (см. лог)",
                    "Ядро відхилило запит GPU Turbo (див. лог)", pt = "O kernel recusou a solicitação de GPU Turbo (consulte o registro)", es = "El kernel rechazó la solicitud GPU Turbo (ver el registro)"))
                // What is in effect after a refusal (gpu_turbo.cpp): a refused "awake" leaves the previous mode, a
                // refused "max clock" leaves the GPU without a request.
                if (i == LiveSettings.TURBO_MAX_CLOCK) {
                    live.gpuTurbo = LiveSettings.TURBO_OFF
                    h.save()
                }
                sel.set(live.gpuTurbo)
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun adpf(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.selectRow(tr("Android performance hints", "Подсказки Android (ADPF)", "Підказки Android (ADPF)", pt = "Dicas de desempenho do Android", es = "Consejos de rendimiento de Android"),
            tr("Android lowers CPU clocks while the CPU keeps up with the GPU. Eco also asks it to save power.",
                "Android снижает частоты CPU, пока он успевает за GPU. «Эконом» ещё и просит беречь энергию.",
                "Android знижує частоти CPU, поки він встигає за GPU. «Економ» ще й просить берегти енергію.", pt = "O Android reduz os clocks da CPU enquanto a CPU acompanha a GPU. Eco também pede para economizar energia.", es = "Android reduce la frecuencia de la CPU mientras la CPU sigue el ritmo de la GPU. Eco también le pide que ahorre energía."),
            LiveSettings.ADPF_LABELS, live.adpf) { i ->
            live.adpf = i
            MachlatorJni.nativeSetAdpf(i)
            h.save()
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun latency(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.switchRow(tr("Low latency", "Низкая задержка", "Низька затримка", pt = "Baixa latência", es = "Baja latencia"),
            tr("A faster response without frame generation; costs about 6 fps when the GPU is the limit.",
                "Отклик быстрее без генерации кадров; стоит около 6 fps, когда упор в GPU.",
                "Відгук швидший без генерації кадрів; коштує близько 6 fps, коли все впирається в GPU.", pt = "Uma resposta mais rápida sem geração de frames; custa cerca de 6 fps quando a GPU é o limite.", es = "Una respuesta más rápida sin generación de fotogramas; Cuesta alrededor de 6 fps cuando la GPU es el límite."),
            live.lowLatency) { on ->
            live.lowLatency = on
            MachlatorJni.nativeSetLowLatency(on)
            h.save()
        }
        h.switchRow(tr("Unlock the refresh-rate cap", "Снять лок частоты экрана", "Зняти лок частоти екрана", pt = "Desbloquear limite da taxa de atualização", es = "Desbloquea el límite de frecuencia de actualización"),
            tr("Frames go to the screen without waiting for its refresh (no vsync, no tearing).",
                "Кадры уходят на экран, не дожидаясь его обновления (без vsync, без разрывов).",
                "Кадри йдуть на екран, не чекаючи його оновлення (без vsync, без розривів).", pt = "Os quadros vão para a tela sem esperar pela atualização (sem vsync, sem tearing).", es = "Los fotogramas van a la pantalla sin esperar a que se actualice (sin vsync, sin cortes)."),
            live.unlockRefresh) { on ->
            live.unlockRefresh = on
            MachlatorJni.nativeSetPresentUnlocked(on)
            h.save()
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun thermal(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.switchRow(tr("Thermal guard", "Тепловая защита", "Тепловий захист", pt = "Proteção térmica", es = "guardia termica"),
            tr("When the phone is about to overheat, the game is held to 30 fps until it cools down a little.",
                "Когда телефон близок к перегреву, игра держится на 30 fps, пока он немного не остынет.",
                "Коли телефон близький до перегріву, гра тримається на 30 fps, доки він трохи не охолоне.", pt = "Quando o telefone está prestes a superaquecer, o jogo fica limitado a 30 fps até esfriar um pouco.", es = "Cuando el teléfono está a punto de sobrecalentarse, el juego se mantiene a 30 fps hasta que se enfríe un poco."),
            live.thermalGuard) { on ->
            live.thermalGuard = on
            // The warm-up run never has the guard (GameActivity starts it the same way).
            MachlatorJni.nativeSetThermalGuard(on && !h.facts.warmupRun)
            h.save()
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun cpuCores(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        lateinit var row: OverlayRow
        fun say(refused: Int) {
            if (refused > 0) row.sub(tr("${live.cpuSummary()}: the system refused some requests ($refused threads, see the log)",
                "${live.cpuSummary()}: система отклонила часть запросов ($refused потоков, см. лог)",
                "${live.cpuSummary()}: система відхилила частину запитів ($refused потоків, див. лог)", pt = "${live.cpuSummary()}: o sistema recusou algumas solicitações (threads ${refused}, consulte o log)", es = "${live.cpuSummary()}: el sistema rechazó algunas solicitudes (hilos $refused, consulte el registro)"), Ui.WARN)
            else row.sub(tr("Available to the game: ${live.cpuSummary()}. Applies at once; the game sizes its thread pools to it at the next start.",
                "Игре доступны: ${live.cpuSummary()}. Действует сразу; число рабочих потоков игра подстроит при следующем запуске.",
                "Грі доступні: ${live.cpuSummary()}. Діє одразу; кількість робочих потоків гра підлаштує під час " +
                "наступного запуску.", pt = "Disponível para o jogo: ${live.cpuSummary()}. Aplica-se imediatamente; o jogo dimensiona seus pools de threads na próxima inicialização.", es = "Disponible para el juego: ${live.cpuSummary()}. Se aplica de inmediato; el juego dimensiona sus grupos de subprocesos en el próximo inicio."))
        }
        lateinit var repaint: () -> Unit
        fun apply() {
            val refused = MachlatorJni.nativeSetCpuAffinity(live.effectiveCpuMask())
            h.save()
            say(refused)
        }
        val all = h.ui.ghost(tr("All", "Все", "Усі", pt = "Todos", es = "Todos"), Ui.ACCENT) {
            live.cpuMask = 0L
            apply()
            repaint()
        }
        row = h.row(tr("CPU cores for the game", "Ядра CPU для игры", "Ядра CPU для гри", pt = "Núcleos de CPU para o jogo", es = "Núcleos de CPU para el juego."), "", all)
        say(0)
        val (grid, rp) = h.ui.chips(LiveSettings.coreLabels(), 4, isOn = { live.coreEnabled(it) }) { i ->
            if (live.toggleCore(i)) apply()
            else h.toast(tr("At least one core must stay on", "Должно остаться хотя бы одно ядро", "Має залишитися хоча б одне ядро", pt = "Pelo menos um núcleo deve permanecer ligado", es = "Al menos un núcleo debe permanecer encendido"))
        }
        repaint = rp
        h.block(grid)
    }
}

/**
 * The game engine's own switches, grouped into presets (GameGraphics): they change on the fly and are remembered.
 * Shown only for the game they were measured in (OverlayModel).
 */
internal object GameGraphicsPage {
    val builders: Map<String, OverlayBuilder> = mapOf("own_gamepad" to ::ownGamepad, "gfx_groups" to ::groups, "population" to ::population)

    /**
     * Path of Exile's own controller support (user, 2026-12-14: in its profile, off by default, switched while the game
     * runs). A version of the game that keeps it elsewhere does not allow it: the switch goes back and says so.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun ownGamepad(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        lateinit var row: OverlayRow
        lateinit var switch: android.widget.Switch
        fun refused() = row.sub(LiveSettings.OWN_GAMEPAD_REFUSED, Ui.WARN)
        val made = h.switchRow(LiveSettings.OWN_GAMEPAD_TITLE, LiveSettings.OWN_GAMEPAD_TEXT, live.ownGamepad) { on ->
            val done = MachlatorJni.nativeSetGameGamepad(on)
            live.ownGamepad = on && done
            h.save()
            h.onPadChanged()
            if (on && !done) {
                switch.isChecked = false
                refused()
            } else if (on) {
                row.sub(LiveSettings.OWN_GAMEPAD_TEXT)
                h.toast(tr("Press any button on the gamepad in the game", "Нажмите в игре любую кнопку геймпада",
                    "Натисніть у грі будь-яку кнопку геймпада", pt = "Pressione qualquer botão no gamepad do jogo", es = "Presiona cualquier botón del gamepad en el juego."))
            }
        }
        row = made.first
        switch = made.second
        // Saved as on, and this copy of the game did not allow it at its start (an update of the game).
        if (live.ownGamepad && !MachlatorJni.nativeGameReadsControllers()) refused()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun groups(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        for (g in GameGraphics.groupsFor(h.facts.profileId)) {
            lateinit var row: OverlayRow
            row = h.selectRow(g.title, g.levels[live.gfxLevel(g)].hint,
                // The presets are stored by their names in capitals ("OFF", "ULTRA"); on screen they read like every other label.
                g.levels.map { OverlayModel.sentenceCase(it.label) }, live.gfxLevel(g)) { i ->
                live.setGfxLevel(g, i)
                h.save()
                val level = live.gfxLevel(g)
                val missing = GameGraphics.apply(g, level)
                val lv = g.levels[level]
                when {
                    missing < 0 -> row.sub(tr("${lv.hint}. Applies once the game has loaded.", "${lv.hint}. Применится, когда игра загрузится.",
                        "${lv.hint}. Застосується, коли гра завантажиться.", pt = "${lv.hint}. Aplica-se assim que o jogo é carregado.", es = "${lv.hint}. Aplica una vez cargado el juego."))
                    missing > 0 -> row.sub(tr("${lv.hint}. The game did not let $missing variable(s) change (see the log).",
                        "${lv.hint}. $missing перем. игра не дала изменить (см. лог).",
                        "${lv.hint}. $missing змін. гра не дала змінити (див. лог).", pt = "${lv.hint}. O jogo não permitiu que as variáveis ${missing} mudassem (veja o log).", es = "${lv.hint}. El juego no permitía cambiar las variables $missing (ver el registro)."), Ui.DANGER)
                    else -> row.sub(lv.hint)
                }
            }.row
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun population(h: OverlayHost, item: OverlayItem) {
        val live = h.live
        h.sliderRow(tr("Crowds and traffic", "Толпа и транспорт", "Натовп і транспорт", pt = "Multidões e trânsito", es = "Multitudes y tráfico"),
            tr("Affects people and cars that spawn anew. 100 %: as the game set it.",
                "Действует на тех, кто появляется заново. 100 % — как задала игра.",
                "Діє на тих, хто з'являється заново. 100 % — як задала гра.", pt = "Afeta pessoas e carros que aparecem novamente. 100%: conforme o jogo definiu.", es = "Afecta a personas y automóviles que se reproducen de nuevo. 100 %: como lo plantea el juego."),
            0, 100, live.population, 5, { if (it == 0) tr("off", "выкл", "вимк", pt = "desligado", es = "apagado") else "$it %" },
            onChange = { v -> live.population = v },
            onDone = {
                h.save()
                GameGraphics.applyPopulation(live.population)
            })
    }
}
