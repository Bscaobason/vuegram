package com.vuegram.presentation.phone

import com.vuegram.app.DeviceForm

/**
 * How the phone screens arrange themselves. One app changes shape with the device: folded it is a
 * single column, unfolded it is two panes, and half-opened (Flex Mode) it stacks the panes top over
 * bottom on the hinge. The TV never uses this: it keeps its own screens.
 */
enum class PhoneLayoutMode {
    /** One column: the library, or one chat full screen. */
    SINGLE,
    /** Two panes side by side: the chat list, and the open chat next to it. */
    TWO_PANE,
    /** Two panes stacked: the open chat on top, the chat list below, on the hinge. */
    FLEX
}

/** What the foldable's hinge is doing, as the layout decision sees it. */
enum class HingeState {
    FLAT,
    HALF_OPENED_HORIZONTAL,
    HALF_OPENED_VERTICAL
}

/**
 * The layout for a phone [smallestWidthDp] wide with the hinge in [hinge] state. A half-opened
 * horizontal hinge wins over width: the panes stack top over bottom on the hinge, whatever the
 * width. A half-opened vertical hinge changes nothing (the phone is still one screen wide), so
 * width decides. The width threshold is [DeviceForm.WIDE_SMALLEST_DP] — the same number the
 * two-pane layout resource (layout-sw600dp) keys on, so the mode and the layout can never disagree:
 * a folded phone turned sideways stays one column, as approved. The threshold lives in one place.
 */
fun phoneLayoutMode(smallestWidthDp: Int, hinge: HingeState): PhoneLayoutMode = when {
    hinge == HingeState.HALF_OPENED_HORIZONTAL -> PhoneLayoutMode.FLEX
    smallestWidthDp >= DeviceForm.WIDE_SMALLEST_DP -> PhoneLayoutMode.TWO_PANE
    else -> PhoneLayoutMode.SINGLE
}
