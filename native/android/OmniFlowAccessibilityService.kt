package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/** v0.2.1: registration-only service. No screen inspection or automation. */
class OmniFlowAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No UI content is accessed or stored.
    }

    override fun onInterrupt() {
        // No background actions exist.
    }
}
