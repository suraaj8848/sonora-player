package app.sonora.player

import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import kotlin.system.exitProcess

/** Runs test classes, or single tests written as Class#name. For tests/pc.sh, which starts several of these at once. */
object Run {
    @JvmStatic fun main(a: Array<String>) {
        var bad = 0
        var ran = 0
        val core = JUnitCore()
        core.addListener(object : RunListener() {
            private var from = 0L
            private var failed = false
            override fun testStarted(d: Description) { from = System.nanoTime(); failed = false }
            override fun testFailure(f: Failure) { failed = true; bad++; println("FAIL ${f.description.displayName}: ${f.trace.take(1500)}") }
            override fun testAssumptionFailure(f: Failure) { failed = true; bad++; println("NOT RUN ${f.description.displayName}: ${f.message}") }
            override fun testFinished(d: Description) { ran++; if (!failed) println("ok   ${d.testClass.simpleName}.${d.methodName} ${(System.nanoTime() - from) / 1_000_000_000} s") }
        })
        for (t in a) { val (c, m) = (t + "#").split('#'); val k = Class.forName("app.sonora.player.$c"); core.run(if (m.isEmpty()) Request.aClass(k) else Request.method(k, m)) }
        println("ran $ran, bad $bad")
        exitProcess(if (bad == 0 && ran > 0) 0 else 1)
    }
}
