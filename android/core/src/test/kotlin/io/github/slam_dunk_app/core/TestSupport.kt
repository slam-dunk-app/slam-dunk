package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.tokens.Tokens
import java.io.File
import java.time.ZoneId

/** Shared by the core tests: the design's scenario fixtures and a context to run events in. */
object TestSupport {
    val design = File(System.getProperty("slamdunk.design") ?: "../../design")
    val scenarios = Scenarios(design.resolve("scenarios.json").readText())
    val zone: ZoneId = ZoneId.of(scenarios.timeZone)

    fun state(spec: Scenarios.StateSpec = Scenarios.StateSpec(), now: Double = 0.0): AppState = scenarios.initialState(spec, now)

    fun context(now: Double) = Context(
        now = now,
        wall = scenarios.nowMs + now.toLong(),
        thumbnail = "scene:bright:0.5:0.5:2.4",
        timing = Timing(Tokens.motion.page.closeDuration, Tokens.motion.card.autoDismiss, Tokens.motion.recordings.undoWindow, Tokens.motion.pairing.reofferAfter, Tokens.motion.pairing.confirmWithin, Tokens.motion.pairing.allowWithin, Tokens.motion.pairing.openedOfferFor),
        newRecordingId = "r${now.toLong()}",
        simulateStorage = true,
        simulateCamera = true,
    )

    /** Runs events at the given times (ms), each followed by a tick. */
    fun run(s: AppState, vararg events: Pair<Number, Event>): AppState = events.fold(s) { acc, (at, e) ->
        val ctx = context(at.toDouble())
        update(update(acc, e, ctx), Event.Tick, ctx)
    }
}
