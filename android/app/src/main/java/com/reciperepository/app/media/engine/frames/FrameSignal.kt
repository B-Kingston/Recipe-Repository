package com.reciperepository.app.media.engine.frames

/**
 * Per-sample luma-change evidence from the frame sampling pass, the on-device
 * equivalent of ffmpeg signalstats' YDIF. The OCR planner reads [ydif] to spot
 * shot changes between the steady samples.
 */
data class FrameSignal(val seconds: Double, val ydif: Double)
