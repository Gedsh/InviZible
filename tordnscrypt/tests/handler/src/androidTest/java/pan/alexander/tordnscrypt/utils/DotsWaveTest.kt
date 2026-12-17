package pan.alexander.tordnscrypt.utils

import android.text.style.SuperscriptSpan
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DotsWaveTest {
    @Test fun framesReuseTheExistingWaveWithOneRaisedDot() {
        for (index in 0 until DotsWave.DOT_COUNT) {
            val frame = DotsWave.frame(index)
            assertEquals(".".repeat(DotsWave.DOT_COUNT), frame.toString())
            val spans = frame.getSpans(0, frame.length, SuperscriptSpan::class.java)
            assertEquals(1, spans.size)
            assertEquals(index, frame.getSpanStart(spans.single()))
            assertEquals(index + 1, frame.getSpanEnd(spans.single()))
            assertSame(frame, DotsWave.frame(index + DotsWave.DOT_COUNT))
        }
    }
}
