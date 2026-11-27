package com.imzz.galaxyassistant.autopilot

import android.content.Context
import com.imzz.galaxyassistant.screen.ScreenCaptureService

class AutopilotPlanner(private val context: Context) {
    fun next(
        goal: String,
        ocrText: String,
        layout: String,
        tree: String,
        history: String,
        appPackage: String,
        useFrame: Boolean
    ): PlannedAction {
        val frame = if (useFrame) ScreenCaptureService.latestFrame(context) else null
        return AiVisionApiClient.plan(frame, ocrText, layout, goal, history, tree, appPackage)
    }
}
