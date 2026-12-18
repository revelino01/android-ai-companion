package ai.openclaw.companion.agent

import ai.openclaw.companion.agent.store.LastState
import ai.openclaw.companion.agent.store.RunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AgentCoreTest {

    private fun ok(raw: String) = (ActionParser.parse(raw) as ActionParser.Result.Ok).step.action

    @Test fun parsesEveryAction() {
        assertEquals(AgentAction.Tap(12), ok("""{"why":"x","action":"tap","id":12}"""))
        assertEquals(AgentAction.Type(3, "hi"), ok("""{"why":"x","action":"type","id":3,"text":"hi"}"""))
        assertEquals(AgentAction.Scroll("down"), ok("""{"why":"x","action":"scroll","direction":"down"}"""))
        assertEquals(AgentAction.Back, ok("""{"why":"x","action":"back"}"""))
        assertEquals(AgentAction.Open("Settings"), ok("""{"why":"x","action":"open","app":"Settings"}"""))
        assertEquals(AgentAction.Done("Settings", "Display"), ok("""{"why":"x","action":"done","app":"Settings","label":"Display"}"""))
        assertEquals(AgentAction.Ask("which?"), ok("""noise {"why":"x","action":"ask","question":"which?"} tail"""))
    }

    @Test fun rejectsBadReplies() {
        assertTrue(ActionParser.parse("hello") is ActionParser.Result.Error)
        assertTrue(ActionParser.parse("""{"action":"tap"}""") is ActionParser.Result.Error)
        assertTrue(ActionParser.parse("""{"action":"scroll","direction":"sideways"}""") is ActionParser.Result.Error)
        assertTrue(ActionParser.parse("""{"action":"fly"}""") is ActionParser.Result.Error)
        assertTrue(ActionParser.parse("""{"action":"tap","id":-1}""") is ActionParser.Result.Error)
    }

    @Test fun screenTextLines() {
        val tree = mapOf(
            "id" to 0, "className" to "android.widget.FrameLayout", "children" to listOf(
                mapOf("id" to 4, "className" to "android.widget.Button", "text" to "Display", "clickable" to true),
                mapOf("id" to 5, "className" to "android.widget.Switch", "text" to "Wi-Fi", "clickable" to true, "checked" to true),
                mapOf("id" to 6, "className" to "android.widget.EditText", "text" to "", "editable" to true,
                    "contentDescription" to "Search \"settings\"", "clickable" to true)
            )
        )
        val lines = ScreenText.elements(tree).map { it.line }
        assertEquals(listOf("[4] button \"Display\"", "[5] switch \"Wi-Fi\" on", "[6] field \"Search 'settings'\""), lines)
    }

    @Test fun unlabeledSwitchBorrowsTheRowLabel() {
        val tree = mapOf(
            "id" to 0, "className" to "android.widget.FrameLayout", "children" to listOf(
                mapOf("id" to 20, "className" to "android.widget.LinearLayout", "label" to "Use Dark theme", "clickable" to true),
                mapOf("id" to 24, "className" to "android.widget.Switch", "viewId" to "android:id/switch_widget", "checked" to true)
            )
        )
        val lines = ScreenText.elements(tree).map { it.line }
        assertEquals(listOf("[20] item \"Use Dark theme\"", "[24] switch \"Use Dark theme\" on"), lines)
    }

    @Test fun taskHint() {
        fun el(line: String, kind: String, label: String) = ScreenText.Element(1, kind, label, line)
        val sw = listOf(el("[24] switch \"Use Dark theme\" on", "switch", "Use Dark theme"))
        val hint = TaskHint.note("Turn on dark theme", "Dark theme", "Settings", sw)
        assertNotNull(hint)
        assertTrue(hint!!.contains("switch \"Use Dark theme\" is on"))
        assertNotNull(TaskHint.note("Open Display settings", "Display", "Settings", emptyList()))
        assertNotNull(TaskHint.note("Go to the home screen", "Home", "Pixel Launcher", emptyList()))
        assertNull(TaskHint.note("Open Display settings", "Settings", "Settings", emptyList()))
        assertNull(TaskHint.note("Open the Clock app and show the alarms", "Clock", "Clock", emptyList()))
        val tab = listOf(el("[24] tab \"Alarm\" selected", "tab", "Alarm"))
        assertNotNull(TaskHint.note("Open the Clock app and show the alarms", "Clock", "Clock", tab))
        // The app name counts: title "Alarm" inside the Clock app.
        assertNotNull(TaskHint.note("Open the Clock app and show the alarms", "Alarm", "Clock", emptyList()))
        // A switch in the wrong state doesn't count.
        assertNull(TaskHint.note("Turn off dark theme", "Display", "Settings", sw))
        assertNotNull(TaskHint.note("Turn on dark theme", "Display", "Settings", sw))
        // Odd hyphens still match: "Wi‑Fi" with a non-breaking hyphen.
        assertNotNull(TaskHint.note("Open Wi-Fi settings", "Wi\u2011Fi", "Settings", emptyList()))
    }

    @Test fun navigationTasksEndWhenTheScreenIsReached() {
        assertTrue(TaskHint.reached("Open Display settings", "Display", "Settings", emptyList()))
        assertTrue(TaskHint.reached("Open the battery settings", "Battery", "Settings", emptyList()))
        assertTrue(TaskHint.reached("Go to the home screen", "Home", "Pixel Launcher", emptyList()))
        assertTrue(TaskHint.reached("Open the Clock app and show the alarms", "Alarm", "Clock", emptyList()))
        assertFalse(TaskHint.reached("Open Display settings", "Settings", "Settings", emptyList()))
        assertFalse(TaskHint.reached("Turn on dark theme", "Dark theme", "Settings", emptyList()))
        assertFalse(TaskHint.reached("Open WhatsApp and send hi to Eko", "WhatsApp", "WhatsApp", emptyList()))
        assertFalse(TaskHint.reached("Open Settings", "Settings", "Settings", emptyList()))
    }

    @Test fun aTappedTabStandsInForAMissingTitle() {
        // YouTube's top bar is a logo, so there is no title; the tapped tab names the screen.
        assertTrue(TaskHint.reached("Open YouTube and show Subscriptions", null, "YouTube", emptyList(), tapped = "Subscriptions"))
        assertFalse(TaskHint.reached("Open YouTube and show Subscriptions", null, "YouTube", emptyList()))
        assertFalse(TaskHint.reached("Open YouTube and show Subscriptions", null, "YouTube", emptyList(), tapped = "Home"))
        // Changing something still needs the model's done.
        assertFalse(TaskHint.reached("Turn on dark theme", null, "Settings", emptyList(), tapped = "Dark theme"))
        assertNotNull(TaskHint.note("Open YouTube and show Subscriptions", null, "YouTube", emptyList(), tapped = "Subscriptions"))
    }

    @Test fun openingAnAppTheTaskDoesNotName() {
        assertTrue(TaskHint.openedOtherApp("Open Play Store and search for Termux", "Google"))
        assertFalse(TaskHint.openedOtherApp("Open Play Store and search for Termux", "Play Store"))
        assertFalse(TaskHint.openedOtherApp("Open Play Store and search for Termux", "Google Play Store"))
        assertFalse(TaskHint.openedOtherApp("Open Display settings", "Settings"))
        assertFalse(TaskHint.openedOtherApp("Open the Clock app and show the alarms", "Clock"))
        // Not a navigation task: opening another app may be the way there.
        assertFalse(TaskHint.openedOtherApp("Turn on dark theme", "Google"))
        // The search term isn't the app to open.
        assertTrue(TaskHint.openedOtherApp("Open Play Store and search for Termux", "Termux"))
    }

    @Test fun riskyTapsAsk() {
        assertNotNull(RiskCheck.confirmQuestion(AgentAction.Tap(1), "Send", "WhatsApp"))
        assertNotNull(RiskCheck.confirmQuestion(AgentAction.Tap(1), "Hapus chat", null))
        assertNotNull(RiskCheck.confirmQuestion(AgentAction.Tap(1), "Pay now", null))
        assertNull(RiskCheck.confirmQuestion(AgentAction.Tap(1), "Display", null))
        assertNull(RiskCheck.confirmQuestion(AgentAction.Tap(1), "Sender settings", null))
        assertNull(RiskCheck.confirmQuestion(AgentAction.Type(1, "send"), "Message", null))
    }

    @Test fun doneCheck() {
        val texts = listOf("Display", "Brightness level")
        assertNull(DoneCheck.check(AgentAction.Done("Settings", "Display"), "com.android.settings", "Settings", texts))
        // The model may name the screen instead of the app.
        assertNull(DoneCheck.check(AgentAction.Done("Display", "Display"), "com.android.settings", "Settings", texts))
        assertNull(DoneCheck.check(AgentAction.Done("com.android.settings", "brightness"), "com.android.settings", "Settings", texts))
        assertNotNull(DoneCheck.check(AgentAction.Done("Chrome", "Display"), "com.android.settings", "Settings", texts))
        assertNotNull(DoneCheck.check(AgentAction.Done("Settings", "Wi-Fi"), "com.android.settings", "Settings", texts))
    }

    @Test fun appMatch() {
        val apps = listOf(AppMatch.App("Settings", "com.android.settings"), AppMatch.App("Settings Suggestions", "x.y"),
            AppMatch.App("WhatsApp", "com.whatsapp"), AppMatch.App("Chrome", "com.android.chrome"))
        assertEquals("com.android.settings", AppMatch.pick("settings", apps)?.packageName)
        assertEquals("com.whatsapp", AppMatch.pick("whats", apps)?.packageName)
        assertEquals("com.android.chrome", AppMatch.pick("com.android.chrome", apps)?.packageName)
        assertNull(AppMatch.pick("telegram", apps))

        // Names that differ only by filler words find the right app, and "Google" doesn't steal them.
        val store = listOf(AppMatch.App("Google", "com.google.android.googlequicksearchbox"),
            AppMatch.App("Play Store", "com.android.vending"), AppMatch.App("Play Games", "com.google.android.play.games"))
        assertEquals("com.android.vending", AppMatch.pick("Google Play Store", store)?.packageName)
        assertEquals("com.android.vending", AppMatch.pick("open play store", store)?.packageName)
        assertEquals("com.google.android.googlequicksearchbox", AppMatch.pick("Google", store)?.packageName)
        val labelled = listOf(AppMatch.App("Google Play Store", "com.android.vending"), AppMatch.App("Google", "g"))
        assertEquals("com.android.vending", AppMatch.pick("Play Store", labelled)?.packageName)
    }

    @Test fun appSuggestions() {
        val apps = listOf(AppMatch.App("Clock", "com.google.android.deskclock"), AppMatch.App("Calendar", "com.google.android.calendar"),
            AppMatch.App("Settings", "com.android.settings"))
        assertEquals(listOf("Clock"), AppMatch.suggest("com.android.clock", apps).map { it.label })
        assertEquals(emptyList<String>(), AppMatch.suggest("com.android", apps).map { it.label })
    }

    @Test fun splitsTheAppFromTheRestOfTheTask() {
        assertEquals(TaskHint.OpenPart("YouTube", "show Subscriptions"), TaskHint.openPart("Open YouTube and show Subscriptions"))
        assertEquals(TaskHint.OpenPart("Play Store", "search for Termux"), TaskHint.openPart("Open Play Store and search for Termux"))
        assertEquals(TaskHint.OpenPart("the Clock app", "show the alarms"), TaskHint.openPart("Open the Clock app and show the alarms"))
        assertEquals(TaskHint.OpenPart("Settings", "turn on dark theme"), TaskHint.openPart("open Settings, then turn on dark theme"))
        assertEquals(TaskHint.OpenPart("YouTube", "cari lagu"), TaskHint.openPart("Buka YouTube lalu cari lagu"))
        assertEquals(TaskHint.OpenPart("YouTube", ""), TaskHint.openPart("Open YouTube."))
        assertEquals(TaskHint.OpenPart("Display settings", ""), TaskHint.openPart("Open Display settings"))
        assertNull(TaskHint.openPart("Turn on dark theme"))
        assertNull(TaskHint.openPart("Go to the home screen"))
        assertNull(TaskHint.openPart("Open"))
        assertTrue(TaskHint.opensAnotherApp("open Termux"))
        assertFalse(TaskHint.opensAnotherApp("search for Termux"))
    }

    @Test fun exactPickNeverGuesses() {
        val apps = listOf(AppMatch.App("Google Play Store", "com.android.vending"), AppMatch.App("Google", "g"),
            AppMatch.App("Clock", "com.android.deskclock"), AppMatch.App("Settings", "com.android.settings"),
            AppMatch.App("YouTube", "com.google.android.youtube"), AppMatch.App("Termux", "com.termux"))
        assertEquals("com.android.vending", AppMatch.pickExact("Play Store", apps)?.packageName)
        assertEquals("com.android.deskclock", AppMatch.pickExact("the Clock app", apps)?.packageName)
        assertEquals("com.google.android.youtube", AppMatch.pickExact("youtube", apps)?.packageName)
        assertEquals("com.termux", AppMatch.pickExact("com.termux", apps)?.packageName)
        // Not an app: a page inside one.
        assertNull(AppMatch.pickExact("Display settings", apps))
        assertNull(AppMatch.pickExact("the battery settings", apps))
        assertNull(AppMatch.pickExact("You", apps))
    }

    @Test fun promptShowsTitleAndAsksForDone() {
        val p = PromptBuilder().build(PromptBuilder.Input(
            task = "Open display settings", generalNote = null, appNote = null,
            appPackage = "com.android.settings", appLabel = "Settings", lastState = null,
            history = emptyList(), screen = listOf("[4] switch \"Dark theme\" off"),
            blocked = null, step = 3, maxSteps = 15, feedback = null, screenName = "Display"))
        assertTrue(p.suffix.contains("Title: Display\n"))
        assertTrue(p.suffix.contains("reply done"))
        assertTrue(p.prefix.contains("\"action\":\"home\""))
    }

    @Test fun promptSplitsPrefixAndSuffix() {
        val p = PromptBuilder().build(PromptBuilder.Input(
            task = "Open display settings", generalNote = "general", appNote = "app note",
            appPackage = "com.android.settings", appLabel = "Settings",
            lastState = LastState("old", RunStatus.DONE, "fine", at = Instant.EPOCH),
            history = listOf("tap [4] \"Display\" -> ok"), screen = listOf("[4] button \"Display\""),
            blocked = null, step = 2, maxSteps = 15, feedback = null))
        assertTrue(p.prefix.startsWith("<|im_start|>system\n"))
        assertTrue(p.prefix.contains("app note"))
        assertFalse(p.prefix.contains("Open display settings"))
        assertTrue(p.suffix.contains("Step 2 of 15"))
        assertTrue(p.suffix.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
    }
}

/** A phone with apps: the launcher, YouTube and Play Store. Open launches by package. */
private class AppScreen(var current: String = "home") : AgentScreen {
    val apps = listOf(AppMatch.App("YouTube", "com.google.android.youtube"), AppMatch.App("Google Play Store", "com.android.vending"),
        AppMatch.App("Termux", "com.termux"))
    val screens = mapOf(
        "home" to Triple("launcher", "Launcher", listOf("[1] icon \"YouTube\"", "[2] icon \"Play Store\"")),
        "yt" to Triple("com.google.android.youtube", "YouTube", listOf("[3] tab \"Home\"", "[4] tab \"Subscriptions\"")),
        "yt-subs" to Triple("com.google.android.youtube", "YouTube", listOf("[3] tab \"Home\"", "[4] tab \"Subscriptions\"", "[5] button \"All\"")),
        "store" to Triple("com.android.vending", "Google Play Store", listOf("[6] button \"Search apps & games\"")),
        "termux" to Triple("com.termux", "Termux", listOf("[7] button \"KEYBOARD\""))
    )
    val performed = mutableListOf<AgentAction>()
    override fun snapshot(): AgentScreen.Snapshot {
        val (pkg, label, lines) = screens.getValue(current)
        val els = lines.map {
            ScreenText.Element(it.substringAfter('[').substringBefore(']').toInt(), "button", it.substringAfter('"').substringBefore('"'), it)
        }
        // No titles, like YouTube's logo bar.
        return AgentScreen.Snapshot(pkg, label, els, els.map { it.label }, null, null, current)
    }
    override fun perform(action: AgentAction, before: AgentScreen.Snapshot): AgentScreen.Result {
        performed += action
        when {
            action is AgentAction.Open -> current = when (AppMatch.pick(action.app, apps)?.packageName) {
                "com.google.android.youtube" -> "yt"
                "com.android.vending" -> "store"
                "com.termux" -> "termux"
                else -> current
            }
            action == AgentAction.Tap(4) -> current = "yt-subs"
        }
        return AgentScreen.Result(true, "ok", signatureAfter = current)
    }
    override fun screenshotJpeg(): ByteArray? = null
    override fun findApp(name: String, exact: Boolean): AppMatch.App? =
        if (exact) AppMatch.pickExact(name, apps) else AppMatch.pick(name, apps)
}

/** A scripted phone: screens by name, taps move between them. */
private class FakeScreen(var current: String) : AgentScreen {
    val screens = mapOf(
        "home" to listOf("[1] icon \"Settings\""),
        "settings" to listOf("[4] button \"Display\"", "[7] button \"Delete all\""),
        "display" to listOf("[9] switch \"Dark theme\" off")
    )
    val performed = mutableListOf<AgentAction>()
    override fun snapshot(): AgentScreen.Snapshot {
        val els = screens.getValue(current).map {
            val id = it.substringAfter('[').substringBefore(']').toInt()
            ScreenText.Element(id, "button", it.substringAfter('"').substringBefore('"'), it)
        }
        val texts = els.map { it.label } + listOf(current.replaceFirstChar { it.uppercase() })
        val pkg = if (current == "home") "launcher" else "com.android.settings"
        return AgentScreen.Snapshot(pkg, if (current == "home") "Launcher" else "Settings", els, texts, current, null, current)
    }
    override fun perform(action: AgentAction, before: AgentScreen.Snapshot): AgentScreen.Result {
        performed += action
        when {
            action is AgentAction.Open -> current = "settings"
            action == AgentAction.Tap(4) -> current = "display"
            action == AgentAction.Back -> current = "settings"
        }
        return AgentScreen.Result(true, "ok", signatureAfter = current)
    }
    override fun screenshotJpeg(): ByteArray? = byteArrayOf(1)
}

private class FakeModel(vararg replies: String) : AgentModel {
    val queue = ArrayDeque(replies.toList())
    val prompts = mutableListOf<String>()
    override val name = "fake"
    override fun generate(prefix: String, suffix: String): AgentModel.Reply {
        prompts += prefix + suffix
        return AgentModel.Reply(queue.removeFirstOrNull() ?: """{"why":"","action":"wait"}""", 1)
    }
    override fun stop() {}
}

private class FakeUi(val answer: Boolean?) : AgentUi {
    val statuses = mutableListOf<String>()
    val questions = mutableListOf<String>()
    override fun status(text: String) { statuses += text }
    override fun confirm(question: String): Boolean? { questions += question; return answer }
}

class AgentLoopTest {

    private fun loop(screen: AgentScreen, model: AgentModel, ui: AgentUi = FakeUi(true), steps: Int = 15) =
        AgentLoop(screen, model, ui, null, null, null, AgentLoop.Config(maxSteps = steps))

    @Test fun opensDisplayAndIsVerified() {
        val screen = FakeScreen("home")
        val ui = FakeUi(true)
        val state = loop(screen, FakeModel(
            """{"why":"open it","action":"open","app":"Settings"}""",
            """{"why":"go","action":"tap","id":4}""",
            """{"why":"there","action":"done","app":"Settings","label":"Dark theme"}"""
        ), ui).run("Open display settings")
        // The harness sees the Display screen and ends the run before asking the model again.
        assertEquals(RunStatus.DONE, state.status)
        assertEquals(2, state.steps)
        assertEquals("The screen shows \"display\"", state.reason)
        assertEquals("com.android.settings", state.appPackage)
        assertTrue(ui.statuses.contains("tapping Display, step 2"))
    }

    @Test fun falseDoneIsRejectedThenFails() {
        val state = loop(FakeScreen("home"), FakeModel(
            """{"why":"","action":"done","app":"Settings","label":"Display"}""",
            """{"why":"","action":"done","app":"Settings","label":"Display"}""",
            """{"why":"","action":"done","app":"Settings","label":"Display"}"""
        )).run("Open display settings")
        assertEquals(RunStatus.FAILED, state.status)
    }

    @Test fun skillTheTaskMentionsIsInThePrompt() {
        val dir = java.nio.file.Files.createTempDirectory("skills").toFile()
        java.io.File(dir, "skill-dark-mode.md").writeText("---\nskill: Dark mode\nuse_when: dark theme\n---\n## How to\n- Display, then Dark theme switch\n")
        java.io.File(dir, "skill-alarm.md").writeText("---\nskill: Alarm\nuse_when: alarm\n---\n## How to\n- Clock app\n")
        val model = FakeModel("""{"why":"","action":"ask","question":"Which?"}""")
        AgentLoop(FakeScreen("settings"), model, FakeUi(true), ai.openclaw.companion.agent.store.FileAppNotes(dir), null, null)
            .run("Turn on dark theme")
        assertTrue(model.prompts[0].contains("# Skills for this task\n[Skill: Dark mode]"))
        assertTrue(model.prompts[0].contains("Display, then Dark theme switch"))
        assertFalse(model.prompts[0].contains("Clock app"))
    }

    @Test fun badIdGetsFeedback() {
        val model = FakeModel(
            """{"why":"","action":"tap","id":99}""",
            """{"why":"","action":"ask","question":"Which one?"}"""
        )
        val state = loop(FakeScreen("settings"), model).run("x")
        assertEquals(RunStatus.NEEDS_INPUT, state.status)
        assertEquals("Which one?", state.reason)
        assertTrue(model.prompts[1].contains("There is no [99] on this screen."))
    }

    @Test fun riskyTapNeedsYes() {
        val screen = FakeScreen("settings")
        val ui = FakeUi(false)
        val state = loop(screen, FakeModel("""{"why":"","action":"tap","id":7}"""), ui).run("clean up")
        assertEquals(RunStatus.NEEDS_INPUT, state.status)
        assertEquals(1, ui.questions.size)
        assertTrue(screen.performed.isEmpty())
    }

    @Test fun stuckEndsTheRun() {
        val screen = FakeScreen("display")
        val state = loop(screen, FakeModel(*Array(10) { """{"why":"","action":"scroll","direction":"down"}""" })).run("x")
        assertEquals(RunStatus.FAILED, state.status)
        assertTrue(state.reason.startsWith("Stuck"))
        // After the first scroll changed nothing, the same scroll isn't done again.
        assertEquals(1, screen.performed.size)
    }

    @Test fun goingInCirclesEnds() {
        val screen = FakeScreen("settings")
        val replies = Array(12) { i -> if (i % 2 == 0) """{"why":"","action":"tap","id":4}""" else """{"why":"","action":"back"}""" }
        val state = loop(screen, FakeModel(*replies)).run("x")
        assertEquals(RunStatus.FAILED, state.status)
        assertTrue(state.reason, state.reason.startsWith("Going in circles"))
    }

    @Test fun capsSteps() {
        val screen = FakeScreen("settings")
        val replies = Array(10) { i -> if (i % 2 == 0) """{"why":"","action":"tap","id":4}""" else """{"why":"","action":"back"}""" }
        val state = loop(screen, FakeModel(*replies), steps = 5).run("x")
        assertEquals(RunStatus.FAILED, state.status)
        assertEquals(5, state.steps)
    }

    @Test fun harnessOpensTheAppAndRefusesOpeningItAgain() {
        val screen = AppScreen()
        val model = FakeModel(
            """{"why":"","action":"open","app":"YouTube"}""",
            """{"why":"","action":"tap","id":4}"""
        )
        val state = loop(screen, model).run("Open YouTube and show Subscriptions")
        assertEquals(RunStatus.DONE, state.status)
        assertEquals(listOf(AgentAction.Open("com.google.android.youtube"), AgentAction.Tap(4)), screen.performed)
        assertTrue(model.prompts[0].contains("What's left of the task: show Subscriptions."))
        assertTrue(model.prompts[1].contains("YouTube is already open. Don't open it again"))
    }

    @Test fun searchTermIsNotTheAppToOpen() {
        val screen = AppScreen()
        val model = FakeModel(
            """{"why":"","action":"open","app":"Termux"}""",
            """{"why":"","action":"fail","reason":"gave up"}"""
        )
        val state = loop(screen, model).run("Open Play Store and search for Termux")
        assertEquals(RunStatus.FAILED, state.status)
        assertEquals(listOf<AgentAction>(AgentAction.Open("com.android.vending")), screen.performed)
        assertTrue(model.prompts[1].contains("This task is done in Google Play Store, not Termux."))
    }

    @Test fun openingOnlyAnAppNeedsNoModel() {
        val screen = AppScreen()
        val model = FakeModel()
        val state = loop(screen, model).run("Open YouTube")
        assertEquals(RunStatus.DONE, state.status)
        assertEquals("YouTube is open", state.reason)
        assertTrue(model.prompts.isEmpty())
    }

    @Test fun aPageIsLeftToTheModel() {
        // "Display settings" is a page, not an app: the harness opens nothing.
        val screen = AppScreen()
        loop(screen, FakeModel("""{"why":"","action":"fail","reason":"x"}""")).run("Open Display settings")
        assertTrue(screen.performed.isEmpty())
    }

    @Test fun stopEndsStopped() {
        val screen = FakeScreen("settings")
        lateinit var l: AgentLoop
        val model = object : AgentModel {
            override val name = "m"
            override fun generate(prefix: String, suffix: String): AgentModel.Reply { l.stop(); return AgentModel.Reply("{}", 1) }
            override fun stop() {}
        }
        l = loop(screen, model)
        assertEquals(RunStatus.STOPPED, l.run("x").status)
    }
}
