package com.vuegram.presentation.phone

import com.vuegram.app.DeviceForm
import org.junit.Assert.assertEquals
import org.junit.Test

/** The phone's shape, from its smallest width and the hinge's state. */
class PhoneLayoutModeTest {

    @Test
    fun `folded phone is one column`() {
        assertEquals(PhoneLayoutMode.SINGLE, phoneLayoutMode(399, HingeState.FLAT))
        assertEquals(PhoneLayoutMode.SINGLE, phoneLayoutMode(404, HingeState.FLAT))
    }

    @Test
    fun `unfolded phone is two panes`() {
        assertEquals(PhoneLayoutMode.TWO_PANE, phoneLayoutMode(600, HingeState.FLAT))
        assertEquals(PhoneLayoutMode.TWO_PANE, phoneLayoutMode(821, HingeState.FLAT))
    }

    @Test
    fun `half-opened horizontal hinge stacks the panes whatever the width`() {
        assertEquals(PhoneLayoutMode.FLEX, phoneLayoutMode(404, HingeState.HALF_OPENED_HORIZONTAL))
        assertEquals(PhoneLayoutMode.FLEX, phoneLayoutMode(821, HingeState.HALF_OPENED_HORIZONTAL))
    }

    @Test
    fun `half-opened vertical hinge changes nothing`() {
        assertEquals(PhoneLayoutMode.SINGLE, phoneLayoutMode(404, HingeState.HALF_OPENED_VERTICAL))
        assertEquals(PhoneLayoutMode.TWO_PANE, phoneLayoutMode(821, HingeState.HALF_OPENED_VERTICAL))
    }

    @Test
    fun `the two-pane threshold is DeviceForm wide`() {
        val wide = DeviceForm.WIDE_SMALLEST_DP
        assertEquals(PhoneLayoutMode.SINGLE, phoneLayoutMode(wide - 1, HingeState.FLAT))
        assertEquals(PhoneLayoutMode.TWO_PANE, phoneLayoutMode(wide, HingeState.FLAT))
    }
}
