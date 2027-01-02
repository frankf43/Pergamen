package cz.pergamen.reader.data

enum class GestureInput(
    val prefKey: String,
    val label: String,
    val imperativePrompt: String,
    val shortPhrase: String,
    val isTouchGesture: Boolean
) {
    TAP_RIGHT(
        prefKey = "gesture_tap_right",
        label = "Ťuknutí vpravo",
        imperativePrompt = "Ťukni na pravý okraj obrazovky",
        shortPhrase = "ťuknutí vpravo",
        isTouchGesture = true
    ),
    TAP_LEFT(
        prefKey = "gesture_tap_left",
        label = "Ťuknutí vlevo",
        imperativePrompt = "Ťukni na levý okraj obrazovky",
        shortPhrase = "ťuknutí vlevo",
        isTouchGesture = true
    ),
    TAP_CENTER(
        prefKey = "gesture_tap_center",
        label = "Ťuknutí doprostřed",
        imperativePrompt = "Ťukni doprostřed obrazovky",
        shortPhrase = "ťuknutí doprostřed",
        isTouchGesture = true
    ),
    SWIPE_UP(
        prefKey = "gesture_swipe_up",
        label = "Potažení nahoru",
        imperativePrompt = "Potáhni prstem odspodu nahoru",
        shortPhrase = "potažení nahoru",
        isTouchGesture = true
    ),
    SWIPE_DOWN(
        prefKey = "gesture_swipe_down",
        label = "Potažení dolů",
        imperativePrompt = "Potáhni prstem shora dolů",
        shortPhrase = "potažení dolů",
        isTouchGesture = true
    ),
    SWIPE_LEFT(
        prefKey = "gesture_swipe_left",
        label = "Potažení doleva",
        imperativePrompt = "Přejeď prstem zprava doleva",
        shortPhrase = "potažení doleva",
        isTouchGesture = true
    ),
    SWIPE_RIGHT(
        prefKey = "gesture_swipe_right",
        label = "Potažení doprava",
        imperativePrompt = "Přejeď prstem zleva doprava",
        shortPhrase = "potažení doprava",
        isTouchGesture = true
    ),
    PINCH(
        prefKey = "gesture_pinch",
        label = "Pinch zoom (dva prsty)",
        imperativePrompt = "Roztáhni nebo stáhni dva prsty na textu",
        shortPhrase = "pinch zoom",
        isTouchGesture = true
    ),
    SHAKE(
        prefKey = "gesture_shake",
        label = "Zatřesení telefonem",
        imperativePrompt = "Zatřes telefonem",
        shortPhrase = "zatřesení telefonem",
        isTouchGesture = false
    ),
    VOLUME_DOWN(
        prefKey = "gesture_volume_down",
        label = "Hlasitost dolů (−)",
        imperativePrompt = "Stiskni tlačítko hlasitosti dolů (−)",
        shortPhrase = "tlačítko hlasitosti −",
        isTouchGesture = false
    ),
    VOLUME_UP(
        prefKey = "gesture_volume_up",
        label = "Hlasitost nahoru (+)",
        imperativePrompt = "Stiskni tlačítko hlasitosti nahoru (+)",
        shortPhrase = "tlačítko hlasitosti +",
        isTouchGesture = false
    )
}

enum class ReaderAction(
    val id: String,
    val label: String,
    val tutorialTitle: String,
    val tutorialSuccessMessage: String
) {
    NONE(
        id = "none",
        label = "Nic (vypnuto)",
        tutorialTitle = "",
        tutorialSuccessMessage = ""
    ),
    NEXT_PAGE(
        id = "next_page",
        label = "Další strana",
        tutorialTitle = "Obracení na další stranu",
        tutorialSuccessMessage = "Výborně, takhle se obrací stránka!"
    ),
    PREV_PAGE(
        id = "prev_page",
        label = "Předchozí strana",
        tutorialTitle = "Návrat o stranu zpět",
        tutorialSuccessMessage = "Skvěle, takhle se vrátíš na předchozí stranu!"
    ),
    FONT_PANEL(
        id = "font_panel",
        label = "Velikost písma",
        tutorialTitle = "Velikost písma bez utíkání řádků",
        tutorialSuccessMessage = "Výborně! Vyzkoušej − a + (první řádek zůstane na místě), podržením ✓ vrátíš výchozí velikost."
    ),
    TOC(
        id = "toc",
        label = "Rejstřík kapitol",
        tutorialTitle = "Rejstřík kapitol",
        tutorialSuccessMessage = "Paráda, takhle vyvoláš rejstřík kapitol!"
    ),
    JUMP_DIALOG(
        id = "jump_dialog",
        label = "Skok na stránku a kapitolu",
        tutorialTitle = "Rychlý skok na stránku",
        tutorialSuccessMessage = "Výborně, takhle přeskočíš rovnou na zvolenou stránku nebo kapitolu!"
    ),
    TOGGLE_DARK_MODE(
        id = "toggle_dark_mode",
        label = "Přepnout tmavý / světlý režim",
        tutorialTitle = "Tmavý pergamen",
        tutorialSuccessMessage = "Skvěle! Aplikace si zvolený režim zapamatuje i pro příští spuštění."
    ),
    NEXT_CHAPTER(
        id = "next_chapter",
        label = "Další kapitola",
        tutorialTitle = "Skok na další kapitolu",
        tutorialSuccessMessage = "Výborně, takhle přeskočíš rovnou na další kapitolu!"
    ),
    PREV_CHAPTER(
        id = "prev_chapter",
        label = "Předchozí kapitola",
        tutorialTitle = "Skok na předchozí kapitolu",
        tutorialSuccessMessage = "Skvěle, takhle se vrátíš na předchozí kapitolu!"
    );

    companion object {
        fun fromId(id: String?): ReaderAction? = entries.firstOrNull { it.id == id }
    }
}

object GestureDefaults {
    val MAP: Map<GestureInput, ReaderAction> = linkedMapOf(
        GestureInput.TAP_RIGHT to ReaderAction.NEXT_PAGE,
        GestureInput.TAP_LEFT to ReaderAction.PREV_PAGE,
        GestureInput.TAP_CENTER to ReaderAction.JUMP_DIALOG,
        GestureInput.SWIPE_UP to ReaderAction.TOC,
        GestureInput.SWIPE_DOWN to ReaderAction.NONE,
        GestureInput.SWIPE_LEFT to ReaderAction.NONE,
        GestureInput.SWIPE_RIGHT to ReaderAction.NONE,
        GestureInput.PINCH to ReaderAction.FONT_PANEL,
        GestureInput.SHAKE to ReaderAction.TOGGLE_DARK_MODE,
        GestureInput.VOLUME_DOWN to ReaderAction.NEXT_PAGE,
        GestureInput.VOLUME_UP to ReaderAction.PREV_PAGE
    )

    val TUTORIAL_ACTION_ORDER: List<ReaderAction> = listOf(
        ReaderAction.NEXT_PAGE,
        ReaderAction.PREV_PAGE,
        ReaderAction.FONT_PANEL,
        ReaderAction.TOC,
        ReaderAction.JUMP_DIALOG,
        ReaderAction.TOGGLE_DARK_MODE,
        ReaderAction.NEXT_CHAPTER,
        ReaderAction.PREV_CHAPTER
    )

    fun defaultFor(input: GestureInput): ReaderAction = MAP[input] ?: ReaderAction.NONE
}
