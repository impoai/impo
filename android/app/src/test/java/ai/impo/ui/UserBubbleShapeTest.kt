package ai.impo.ui

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/** contracts/family.md, Others' messages on the left: the two bubbles are mirrors of each other. */
class UserBubbleShapeTest {
    private fun corners(shape: RoundedCornerShape) = listOf(shape.topStart, shape.topEnd, shape.bottomEnd, shape.bottomStart)

    @Test fun ownBubblePointsBottomTrailing() {
        assertEquals(listOf(21.dp, 21.dp, 5.dp, 21.dp).map(::CornerSize), corners(userBubbleShape(leading = false)))
    }

    @Test fun someoneElsesBubblePointsTopLeadingAtTheirPicture() {
        assertEquals(listOf(5.dp, 21.dp, 21.dp, 21.dp).map(::CornerSize), corners(userBubbleShape(leading = true)))
    }
}
