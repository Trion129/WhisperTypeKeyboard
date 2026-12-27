package me.trion.whispertype.ime

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import me.trion.whispertype.R
import me.trion.whispertype.settings.SetupActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import kotlin.math.hypot

/**
 * Replays finger movements, one or two at a time, on the real keyboard and
 * checks the text they type: fast taps that slide or overlap, and swipes.
 */
@RunWith(AndroidJUnit4::class)
class TypingTouchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @get:Rule
    val activityRule = ActivityScenarioRule(SetupActivity::class.java)

    @Before
    fun showKeyboard() {
        val ime = "${instrumentation.targetContext.packageName}/${WhisperKeyboardService::class.java.name}"
        // Mid-sentence, so no automatic capitals.
        activityRule.scenario.onActivity { activity ->
            val field = activity.findViewById<EditText>(R.id.test_input)
            field.setText("x ")
            assertTrue("The test field could not receive focus", field.requestFocus())
            field.setSelection(field.text.length)
        }
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (!device.hasObject(By.desc("key-o"))) {
            assertTrue("The keyboard did not appear", SystemClock.uptimeMillis() < deadline)
            device.executeShellCommand("ime enable $ime")
            device.executeShellCommand("ime set $ime")
            activityRule.scenario.onActivity { activity ->
                val field = activity.findViewById<EditText>(R.id.test_input)
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.restartInput(field)
                field.post { imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
            }
            device.wait(Until.hasObject(By.desc("key-o")), 5_000)
        }
        device.waitForIdle()
        assertEquals("x ", fieldText())
    }

    @Test
    fun tapThatSlidesStaysALetter() {
        play(Finger(0, 60, key("o"), key("o", dy = 0.55f)))
        assertTyped("x o")
    }

    @Test
    fun slideOntoTheNextKeyStaysALetter() {
        play(Finger(0, 180, key("o"), key("k")))
        assertTyped("x o")
    }

    @Test
    fun overlappingThumbsTypeBothLettersInOrder() {
        // K, then O before K lifts, both sliding.
        play(
            Finger(0, 90, key("k"), key("k", dy = -0.7f)),
            Finger(50, 150, key("o"), key("o", dy = 0.7f)),
        )
        assertTyped("x ko")
    }

    @Test
    fun aWordTypedFastWithSlidingOverlappingTaps() {
        play(
            Finger(0, 90, key("l"), key("l", dx = -0.6f)),
            Finger(70, 160, key("o"), key("o", dy = 0.7f)),
            Finger(180, 260, key("o"), key("o", dy = 0.6f)),
            Finger(240, 330, key("k"), key("k", dy = -0.8f)),
        )
        assertTyped("x look")
    }

    @Test
    fun aLongSlideWhileAnotherKeyIsPressedStaysALetter() {
        play(
            Finger(0, 300, key("k"), key("g")),
            Finger(40, 100, key("o")),
        )
        assertTyped("x ko")
    }

    @Test
    fun aLetterPressedBeforeTheSpaceLiftsComesAfterTheSpace() {
        play(
            Finger(0, 60, key("o")),
            Finger(100, 190, key("space")),
            Finger(150, 230, key("k")),
        )
        assertTyped("x o k")
    }

    @Test
    fun spaceIsTypedBeforeTheFingerLifts() {
        play(Finger(0, 60, key("o")))
        var whileHeld = ""
        play(Finger(0, 300, key("space")), onTime = { if (it == 200L) whileHeld = fieldText() })
        assertEquals("x o ", whileHeld)
        assertTyped("x o ")
    }

    @Test
    fun holdingTheSpaceBarTakesTheSpaceBack() {
        play(Finger(0, 60, key("o")))
        play(Finger(0, 700, key("space")))
        assertTyped("x o")
        play(Finger(0, 700, key("space"))) // hides the cursor bar again
        assertTyped("x o")
    }

    @Test
    fun holdingTheSpaceBarRestoresALoneI() {
        play(Finger(0, 60, key("i")))
        play(Finger(0, 700, key("space")))
        assertTyped("x i")
        play(Finger(0, 700, key("space")))
    }

    @Test
    fun aLetterPressedBeforeASpaceOverSelectedTextLiftsComesAfterTheSpace() {
        setText("x foo")
        activityRule.scenario.onActivity { it.findViewById<EditText>(R.id.test_input).setSelection(2, 5) }
        device.waitForIdle()
        SystemClock.sleep(300)
        play(Finger(0, 120, key("space")), Finger(70, 180, key("k")))
        assertTyped("x  k")
    }

    @Test
    fun holdingTheSpaceBarKeepsSelectedText() {
        setText("x foo")
        activityRule.scenario.onActivity { it.findViewById<EditText>(R.id.test_input).setSelection(2, 5) }
        device.waitForIdle()
        SystemClock.sleep(300)
        play(Finger(0, 700, key("space")))
        assertTyped("x foo")
        play(Finger(0, 700, key("space")))
        assertTyped("x foo")
    }

    @Test
    fun aLetterAfterASwipeAndAHeldSpaceBarStartsANewWord() {
        play(Finger(0, 480, key("h"), key("e"), key("l"), key("o")))
        assertTyped("x hello")
        play(Finger(0, 700, key("space")))
        play(Finger(0, 700, key("space")))
        play(Finger(0, 60, key("k")))
        assertTyped("x hello k")
    }

    @Test
    fun holdingTheSpaceBarKeepsTheAutomaticCapitalOff() {
        setText("")
        SystemClock.sleep(500)
        val shift = Point(key("q").x, key("z").y)
        play(Finger(0, 60, shift))
        play(Finger(0, 700, key("space")))
        play(Finger(0, 700, key("space")))
        play(Finger(0, 60, key("k")))
        assertTyped("k")
    }

    @Test
    fun holdingTheSpaceBarKeepsAnEarlierSpaceWhenTheAppRefusesTheNewOne() {
        activityRule.scenario.onActivity { activity ->
            activity.findViewById<EditText>(R.id.test_input).filters = arrayOf(
                InputFilter { source, start, end, dest, at, _ ->
                    val second = source.substring(start, end) == " " && at > 0 && dest[at - 1] == ' '
                    if (second) "" else null
                },
            )
        }
        play(Finger(0, 700, key("space")))
        assertTyped("x ")
        play(Finger(0, 700, key("space")))
        assertTyped("x ")
    }

    @Test
    fun holdingTheSpaceBarSendsNothingToAFieldThatTakesKeyPresses() {
        val pressed = Collections.synchronizedList(ArrayList<Int>())
        activityRule.scenario.onActivity { activity ->
            val field = object : View(activity) {
                override fun onCheckIsTextEditor() = true
                override fun onCreateInputConnection(info: EditorInfo): InputConnection {
                    info.inputType = InputType.TYPE_NULL
                    return BaseInputConnection(this, false)
                }
                override fun onKeyDown(code: Int, event: KeyEvent): Boolean = pressed.add(code)
            }
            field.isFocusableInTouchMode = true
            activity.addContentView(field, ViewGroup.LayoutParams(50, 50))
            assertTrue(field.requestFocus())
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            field.post { imm.showSoftInput(field, 0) }
        }
        SystemClock.sleep(1500)
        play(Finger(0, 60, key("o")))
        play(Finger(0, 700, key("space")))
        play(Finger(0, 700, key("space")))
        play(Finger(0, 60, key("space")))
        SystemClock.sleep(500)
        assertEquals(listOf(KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_SPACE), pressed.toList())
    }

    @Test
    fun quickDoubleTapsTypeTheLetterTwice() {
        // The second tap comes 60 ms after the first lifts, lands off centre and slides.
        val slides = listOf(0f to 0.8f, 0f to -0.8f, -0.7f to 0.3f, 0f to 0f)
        val wrong = ArrayList<String>()
        for (letter in "oletsprfmcngd") {
            for ((dx, dy) in slides) {
                setText("x ")
                val name = letter.toString()
                play(
                    Finger(0, 60, key(name)),
                    Finger(120, 190, key(name, 0.2f, 0.1f), key(name, 0.2f + dx, 0.1f + dy)),
                )
                val typed = settledText()
                if (typed != "x $letter$letter") wrong.add("$letter$letter slid ($dx, $dy): '$typed'")
            }
        }
        assertTrue("${wrong.size} of 52 double taps went wrong: $wrong", wrong.isEmpty())
    }

    @Test
    fun aSecondTapBeforeTheFirstLiftsTypesTheLetterTwice() {
        for (name in listOf("o", "l", "t", "s")) {
            setText("x ")
            play(
                Finger(0, 100, key(name, -0.2f), key(name, -0.2f, 0.6f)),
                Finger(60, 170, key(name, 0.2f), key(name, 0.2f, 0.7f)),
            )
            assertEquals("x $name$name", settledText())
        }
    }

    @Test
    fun wordsWithDoubleLettersTypedFast() {
        val wrong = ArrayList<String>()
        for (word in listOf("letter", "book", "hello", "keep", "off", "apple", "tomorrow", "class")) {
            setText("x ")
            // A key every 110 ms, each tap sliding: down on repeated letters, up or sideways on others.
            val fingers = word.mapIndexed { i, c ->
                val from = i * 110L
                val repeated = i > 0 && word[i - 1] == c
                val slide = if (repeated) key("$c", dy = 0.7f) else key("$c", dx = 0.3f, dy = -0.2f)
                Finger(from, from + if (i % 3 == 0) 125 else 80, key("$c"), slide)
            }
            play(*fingers.toTypedArray())
            val typed = settledText()
            if (typed != "x $word") wrong.add("$word: '$typed'")
        }
        assertTrue("Typed wrong: $wrong", wrong.isEmpty())
    }

    @Test
    fun aSwipeTypesItsWord() {
        play(Finger(0, 480, key("h"), key("e"), key("l"), key("o")))
        assertTyped("x hello")
    }

    @Test
    fun aSwipeSurvivesATapByTheOtherThumb() {
        play(
            Finger(0, 480, key("h"), key("e"), key("l"), key("o")),
            Finger(300, 360, key("a")),
        )
        assertTyped("x hello")
    }

    @Test
    fun lettersTypeNormallyAfterASwipe() {
        play(Finger(0, 480, key("h"), key("e"), key("l"), key("o")))
        assertTyped("x hello")
        play(Finger(0, 60, key("o")), Finger(120, 180, key("k")))
        assertTyped("x hello ok")
    }

    private class Point(val x: Float, val y: Float)

    /** One finger: down at [from] ms, along [path], up at [to] ms. */
    private class Finger(val from: Long, val to: Long, vararg val path: Point) {
        fun at(time: Long): Point {
            val lengths = path.toList().zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }
            var left = lengths.sum() * (time - from).coerceIn(0, to - from) / (to - from)
            for ((i, length) in lengths.withIndex()) {
                if (left <= length && length > 0f) {
                    val part = left / length
                    return Point(
                        path[i].x + (path[i + 1].x - path[i].x) * part,
                        path[i].y + (path[i + 1].y - path[i].y) * part,
                    )
                }
                left -= length
            }
            return path.last()
        }
    }

    /** A point on a key: its centre, plus an offset in letter key widths. */
    private fun key(name: String, dx: Float = 0f, dy: Float = 0f): Point {
        val width = bounds("q").width()
        val bounds = bounds(name)
        return Point(bounds.exactCenterX() + dx * width, bounds.exactCenterY() + dy * width)
    }

    private val keyBounds = HashMap<String, Rect>()

    private fun bounds(name: String): Rect = keyBounds.getOrPut(name) {
        checkNotNull(device.findObject(By.desc("key-$name"))) { "No key $name" }.visibleBounds
    }

    /** Sends the fingers' touches, reported every 8 ms, in real time. */
    private fun play(vararg fingers: Finger, onTime: (Long) -> Unit = {}) {
        val start = SystemClock.uptimeMillis() + 20
        val down = ArrayList<Int>()
        var downTime = 0L

        fun send(action: Int, time: Long) {
            SystemClock.sleep((start + time - SystemClock.uptimeMillis()).coerceAtLeast(0))
            val properties = down.map { id ->
                MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }
            val coords = down.map { id ->
                val p = fingers[id].at(time)
                MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = 1f; size = 1f }
            }
            val event = MotionEvent.obtain(
                downTime, start + time, action, down.size, properties.toTypedArray(), coords.toTypedArray(),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            assertTrue("A touch was not delivered", instrumentation.uiAutomation.injectInputEvent(event, false))
            event.recycle()
        }

        fun pointer(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

        val end = fingers.maxOf { it.to }
        for (time in 0..end) {
            fingers.forEachIndexed { id, finger ->
                if (time == finger.to) {
                    val index = down.indexOf(id)
                    send(if (down.size == 1) MotionEvent.ACTION_UP else pointer(MotionEvent.ACTION_POINTER_UP, index), time)
                    down.removeAt(index)
                }
            }
            fingers.forEachIndexed { id, finger ->
                if (time == finger.from) {
                    if (down.isEmpty()) downTime = start + time
                    down.add(id)
                    val index = down.lastIndex
                    send(if (index == 0) MotionEvent.ACTION_DOWN else pointer(MotionEvent.ACTION_POINTER_DOWN, index), time)
                }
            }
            if (time % 8 == 0L && down.isNotEmpty()) send(MotionEvent.ACTION_MOVE, time)
            onTime(time)
        }
    }

    /** Waits for the text, then checks that nothing more is typed after it. */
    private fun assertTyped(expected: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (fieldText() != expected && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        SystemClock.sleep(400)
        assertEquals(expected, fieldText())
    }

    /** The text once it has stopped changing. */
    private fun settledText(): String {
        SystemClock.sleep(200)
        device.waitForIdle()
        var last = fieldText()
        while (true) {
            SystemClock.sleep(150)
            val now = fieldText()
            if (now == last) return now
            last = now
        }
    }

    private fun setText(text: String) = activityRule.scenario.onActivity { activity ->
        val field = activity.findViewById<EditText>(R.id.test_input)
        field.setText(text)
        field.setSelection(text.length)
    }

    private fun fieldText(): String {
        var text = ""
        activityRule.scenario.onActivity { activity ->
            text = activity.findViewById<EditText>(R.id.test_input).text.toString()
        }
        return text
    }
}
