package com.dsh.mobile

import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks the current workbench conversation generation across UI and worker threads.
 * Advancing the generation invalidates callbacks from earlier work.
 */
internal class WorkbenchGeneration {
    private val value = AtomicInteger(0)

    fun current(): Int = value.get()

    fun advance(): Int = value.incrementAndGet()

    fun isCurrent(generation: Int): Boolean = value.get() == generation
}
